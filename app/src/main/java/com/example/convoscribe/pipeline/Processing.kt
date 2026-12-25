package com.example.convoscribe.pipeline

import com.example.convoscribe.data.Conversation
import com.example.convoscribe.data.Status
import com.example.convoscribe.data.chooseTitle
import com.example.convoscribe.data.summaryDataFromJson
import com.example.convoscribe.data.toData
import com.example.convoscribe.data.toJson
import com.example.convoscribe.summary.Summary
import com.example.convoscribe.transcribe.WhisperModel

/** What the user asked for on a conversation (see [forEnqueue]). */
enum class ProcessingJob { TRANSCRIBE, SUMMARIZE, RETRANSCRIBE }

/** What the queue does with a QUEUED row (see [nextPhase]). */
enum class Phase { TRANSCRIBE, SUMMARIZE, FINISH }

const val NO_SPEECH = "No speech detected"
const val NO_AUDIO = "No audio was recorded"
const val CANCELLED = "Cancelled"

/**
 * The queue rule: a QUEUED row is transcribed when it has no (or a blank) transcript, or
 * when a re-transcription is pending. Otherwise it is "summary only" when it wants a
 * summary, and is simply finished when it doesn't.
 */
fun nextPhase(c: Conversation): Phase = when {
    c.pendingRetranscribe || c.transcript.isNullOrBlank() -> Phase.TRANSCRIBE
    c.wantSummary -> Phase.SUMMARIZE
    else -> Phase.FINISH
}

/**
 * The row to write when the user asks for [job], or null when it can't be done now
 * (the row is being recorded or processed, or SUMMARIZE has no transcript to work on).
 *
 * - TRANSCRIBE ("Try again"): back in the queue with error/progress cleared. Any
 *   transcript already made is kept, so a retry resumes at the summary step. A pending
 *   re-transcription (and its requested model) is kept too, so a retry after a failed
 *   re-transcription transcribes again.
 * - SUMMARIZE: needs a transcript; queues the summary step only (and drops a pending
 *   re-transcription: the user asked for a summary, not a new transcript).
 * - RETRANSCRIBE: sets [Conversation.pendingRetranscribe]; transcript and summary stay
 *   untouched until the new transcript succeeds (see [afterTranscript]). A failure keeps
 *   them and the pending flag (so "Try again" re-transcribes); a cancel keeps them and
 *   clears the flag.
 */
fun forEnqueue(c: Conversation, job: ProcessingJob, model: WhisperModel? = null): Conversation? {
    if (c.status == Status.RECORDING || c.status == Status.TRANSCRIBING || c.status == Status.SUMMARIZING) return null
    val queued = c.copy(status = Status.QUEUED, progress = 0, error = null, phaseLabel = null)
    return when (job) {
        ProcessingJob.TRANSCRIBE -> queued
        ProcessingJob.SUMMARIZE ->
            if (c.transcript.isNullOrBlank()) null
            else queued.copy(wantSummary = true, pendingRetranscribe = false, requestedModel = null)
        ProcessingJob.RETRANSCRIBE -> queued.copy(pendingRetranscribe = true, requestedModel = model?.id)
    }
}

/** The model for a run: the one asked for on this conversation (if valid), else the Settings model. */
fun modelFor(c: Conversation, settingsModel: WhisperModel): WhisperModel =
    WhisperModel.entries.firstOrNull { it.id == c.requestedModel } ?: settingsModel

private fun uncheckAll(json: String): String {
    val data = summaryDataFromJson(json) ?: return json
    return data.copy(actionItems = data.actionItems.map { it.copy(done = false) }).toJson()
}

/**
 * The new transcript replaces the old one. After a re-transcription, a conversation that had a
 * summary is summarized again, and its checked action items are reset meanwhile.
 */
fun afterTranscript(c: Conversation, transcript: String, model: String): Conversation {
    val retranscribed = c.pendingRetranscribe
    val base = c.copy(pendingRetranscribe = false, requestedModel = null, progress = 0, phaseLabel = null, modelUsed = model, error = null)
    if (transcript.isBlank()) {
        return base.copy(status = Status.DONE, transcript = "", summaryJson = null, summarySource = NO_SPEECH)
    }
    val wantSummary = c.wantSummary || (retranscribed && c.summaryJson != null)
    return base.copy(
        status = if (wantSummary) Status.SUMMARIZING else Status.DONE,
        transcript = transcript,
        wantSummary = wantSummary,
        summaryJson = if (retranscribed) c.summaryJson?.let(::uncheckAll) else c.summaryJson,
        summarySource = c.summarySource.takeIf { it != NO_SPEECH },
    )
}

fun afterSummary(c: Conversation, s: Summary): Conversation =
    c.copy(
        status = Status.DONE, progress = 0, phaseLabel = null, error = null,
        summaryJson = s.toData().toJson(),
        summarySource = s.source,
        title = chooseTitle(c.title, c.titleEdited, s.title),
    )

/**
 * Keeps any transcript and summary (also the old ones of a failed re-transcription), and keeps
 * [Conversation.pendingRetranscribe] / [Conversation.requestedModel] so "Try again" re-transcribes.
 */
fun afterError(c: Conversation, e: Throwable): Conversation = failedWith(c, e.message ?: e.javaClass.simpleName)

/** Same as [afterError] with a ready-made message. */
fun failedWith(c: Conversation, message: String): Conversation =
    c.copy(status = Status.FAILED, progress = 0, phaseLabel = null, error = message)

fun afterCancel(c: Conversation): Conversation =
    if (!c.transcript.isNullOrBlank()) {
        c.copy(status = Status.DONE, progress = 0, phaseLabel = null, pendingRetranscribe = false, requestedModel = null, error = null)
    } else {
        c.copy(status = Status.FAILED, progress = 0, phaseLabel = null, pendingRetranscribe = false, requestedModel = null, error = CANCELLED)
    }

/** A QUEUED row whose audio file is missing or empty: never run through the engine. */
fun noAudio(c: Conversation): Conversation =
    c.copy(status = Status.FAILED, progress = 0, phaseLabel = null, pendingRetranscribe = false, requestedModel = null, error = NO_AUDIO)

private val DOWNLOAD_PCT = Regex("""^Downloading speech model\D*(\d{1,3})%""")

/** The percent in the model download's "Downloading speech model N%" messages; null for any other message. */
fun downloadPercent(message: String): Int? =
    DOWNLOAD_PCT.find(message)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)

private val TRANSCRIBE_PCT = Regex("""^Transcribing\D*(\d{1,3})%""")

/** The percent in OnDeviceEngine's "Transcribing… N%" messages; null for any other message. */
fun transcribePercent(message: String): Int? =
    TRANSCRIBE_PCT.find(message)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)
