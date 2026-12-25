package com.example.convoscribe

import com.example.convoscribe.data.ActionItem
import com.example.convoscribe.data.Conversation
import com.example.convoscribe.data.Status
import com.example.convoscribe.data.SummaryData
import com.example.convoscribe.data.summaryDataFromJson
import com.example.convoscribe.data.toJson
import com.example.convoscribe.pipeline.Phase
import com.example.convoscribe.pipeline.ProcessingJob
import com.example.convoscribe.pipeline.afterCancel
import com.example.convoscribe.pipeline.afterError
import com.example.convoscribe.pipeline.afterSummary
import com.example.convoscribe.pipeline.afterTranscript
import com.example.convoscribe.pipeline.downloadPercent
import com.example.convoscribe.pipeline.forEnqueue
import com.example.convoscribe.pipeline.nextPhase
import com.example.convoscribe.pipeline.noAudio
import com.example.convoscribe.pipeline.transcribePercent
import com.example.convoscribe.summary.Summary
import com.example.convoscribe.transcribe.WhisperModel
import com.example.convoscribe.transcribe.downloadErrorMessage
import com.example.convoscribe.transcribe.downloadLabel
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessingTest {
    private fun conv(
        wantSummary: Boolean = false,
        transcript: String? = null,
        status: Status = Status.TRANSCRIBING,
        title: String = "Conversation, 24 Dec 10:30",
        titleEdited: Boolean = false,
        summaryJson: String? = null,
    ) = Conversation(
        id = 7, title = title, titleEdited = titleEdited, createdAt = 0, audioPath = "/a.pcm",
        status = status, wantSummary = wantSummary, transcript = transcript, summaryJson = summaryJson,
    )

    @Test fun `blank transcript ends as done with no-speech note`() {
        val r = afterTranscript(conv(wantSummary = true), "  \n", "base.en")
        assertEquals(Status.DONE, r.status)
        assertEquals("", r.transcript)
        assertEquals("No speech detected", r.summarySource)
        assertEquals("base.en", r.modelUsed)
    }

    @Test fun `transcript-only goes straight to done`() {
        val r = afterTranscript(conv(wantSummary = false), "[0:00] hello", "small.en")
        assertEquals(Status.DONE, r.status)
        assertEquals("[0:00] hello", r.transcript)
        assertEquals("small.en", r.modelUsed)
    }

    @Test fun `with summary goes to summarizing`() {
        val r = afterTranscript(conv(wantSummary = true), "[0:00] hello", "base.en")
        assertEquals(Status.SUMMARIZING, r.status)
        assertEquals("[0:00] hello", r.transcript)
    }

    @Test fun `summary title replaces fallback but not user title`() {
        val s = Summary("We met.", listOf("Ann sends the deck"), listOf("k"), "AI: m", title = "Budget review")
        val auto = afterSummary(conv(transcript = "t", status = Status.SUMMARIZING), s)
        assertEquals("Budget review", auto.title)
        assertEquals(Status.DONE, auto.status)
        assertEquals("AI: m", auto.summarySource)
        assertEquals(listOf(ActionItem("Ann sends the deck")), summaryDataFromJson(auto.summaryJson!!)!!.actionItems)

        val user = afterSummary(conv(transcript = "t", title = "My title", titleEdited = true), s)
        assertEquals("My title", user.title)

        val noTitle = afterSummary(conv(transcript = "t"), s.copy(title = null))
        assertEquals("Conversation, 24 Dec 10:30", noTitle.title)
    }

    @Test fun `error message is kept`() {
        val r = afterError(conv(), IOException("Download of x failed: HTTP 404"))
        assertEquals("Download of x failed: HTTP 404", r.error)
        assertEquals(Status.FAILED, r.status)
        assertEquals("IllegalStateException", afterError(conv(), IllegalStateException()).error)
    }

    @Test fun `cancel keeps transcript`() {
        val kept = afterCancel(conv(transcript = "[0:00] hi", status = Status.SUMMARIZING))
        assertEquals(Status.DONE, kept.status)
        assertEquals("[0:00] hi", kept.transcript)
        assertNull(kept.error)

        val none = afterCancel(conv(transcript = null))
        assertEquals(Status.FAILED, none.status)
        assertEquals("Cancelled", none.error)
    }

    @Test fun `missing audio fails without running the engine`() {
        val r = noAudio(conv(status = Status.QUEUED))
        assertEquals(Status.FAILED, r.status)
        assertEquals("No audio was recorded", r.error)
    }

    @Test fun `queued row runs the right phase`() {
        assertEquals(Phase.TRANSCRIBE, nextPhase(conv(transcript = null, wantSummary = true)))
        assertEquals(Phase.TRANSCRIBE, nextPhase(conv(transcript = "")))
        assertEquals(Phase.SUMMARIZE, nextPhase(conv(transcript = "t", wantSummary = true)))
        assertEquals(Phase.FINISH, nextPhase(conv(transcript = "t", wantSummary = false)))
    }

    @Test fun `summarize needs a transcript`() {
        assertNull(forEnqueue(conv(status = Status.DONE, transcript = null), ProcessingJob.SUMMARIZE))
        assertNull(forEnqueue(conv(status = Status.DONE, transcript = " "), ProcessingJob.SUMMARIZE))
        val r = forEnqueue(conv(status = Status.DONE, transcript = "t"), ProcessingJob.SUMMARIZE)!!
        assertEquals(Status.QUEUED, r.status)
        assertTrue(r.wantSummary)
        assertEquals(Phase.SUMMARIZE, nextPhase(r))
    }

    private val checkedSummary = SummaryData("s", listOf(ActionItem("a", done = true)), listOf("k")).toJson()

    private fun queuedRetranscribe(wantSummary: Boolean = false, summaryJson: String? = checkedSummary) =
        forEnqueue(
            conv(status = Status.DONE, transcript = "[0:00] old", wantSummary = wantSummary, summaryJson = summaryJson),
            ProcessingJob.RETRANSCRIBE,
        )!!

    @Test fun `retranscribe keeps old transcript when queued`() {
        val r = queuedRetranscribe()
        assertEquals(Status.QUEUED, r.status)
        assertTrue(r.pendingRetranscribe)
        assertEquals("[0:00] old", r.transcript)
        assertEquals(checkedSummary, r.summaryJson)
        assertEquals(Phase.TRANSCRIBE, nextPhase(r))
    }

    @Test fun `retranscribe failure keeps old transcript and summary`() {
        val r = afterError(queuedRetranscribe().copy(status = Status.TRANSCRIBING), IOException("HTTP 404"))
        assertEquals(Status.FAILED, r.status)
        assertEquals("HTTP 404", r.error)
        assertEquals("[0:00] old", r.transcript)
        assertEquals(checkedSummary, r.summaryJson)
        assertTrue(r.pendingRetranscribe) // kept, so Try again transcribes again
    }

    @Test fun `try again after a failed retranscription transcribes again with the requested model`() {
        val queued = forEnqueue(
            conv(status = Status.DONE, transcript = "[0:00] old", wantSummary = true, summaryJson = checkedSummary),
            ProcessingJob.RETRANSCRIBE, WhisperModel.SMALL,
        )!!
        val failed = afterError(queued.copy(status = Status.TRANSCRIBING), IOException("boom"))
        assertEquals(Status.FAILED, failed.status)

        val again = forEnqueue(failed, ProcessingJob.TRANSCRIBE)!!
        assertEquals(Status.QUEUED, again.status)
        assertNull(again.error)
        assertTrue(again.pendingRetranscribe)
        assertEquals("small.en", again.requestedModel)
        assertEquals(Phase.TRANSCRIBE, nextPhase(again))
        assertEquals("[0:00] old", again.transcript) // old transcript stays until the new one succeeds
    }

    @Test fun `summarize on a failed retranscription row drops the pending retranscription`() {
        val failed = afterError(queuedRetranscribe().copy(status = Status.TRANSCRIBING), IOException("boom"))
        val r = forEnqueue(failed, ProcessingJob.SUMMARIZE)!!
        assertFalse(r.pendingRetranscribe)
        assertNull(r.requestedModel)
        assertEquals(Phase.SUMMARIZE, nextPhase(r))
    }

    @Test fun `ending a job clears the download label`() {
        val c = conv(transcript = "t").copy(phaseLabel = "Downloading speech model 37%")
        assertNull(afterError(c, IOException("x")).phaseLabel)
        assertNull(afterCancel(c).phaseLabel)
        assertNull(noAudio(c).phaseLabel)
        assertNull(afterTranscript(c, "[0:00] hi", "base.en").phaseLabel)
        assertNull(forEnqueue(c.copy(status = Status.FAILED), ProcessingJob.TRANSCRIBE)!!.phaseLabel)
    }

    @Test fun `download progress text maps to a percent and a label`() {
        assertEquals(37, downloadPercent(downloadLabel(37)))
        assertEquals(0, downloadPercent("Downloading speech model 0%"))
        assertNull(downloadPercent("Waiting for another download…"))
        assertNull(downloadPercent("Transcribing… 42%"))
        assertNull(transcribePercent(downloadLabel(37)))
        assertEquals("Downloading speech model 100%", downloadLabel(250))
    }

    @Test fun `download errors become one plain sentence`() {
        val expected = "Couldn't download the speech model. Check your connection, then tap Try again."
        assertEquals(expected, downloadErrorMessage(UnknownHostException("Unable to resolve host \"huggingface.co\"")))
        assertEquals(expected, downloadErrorMessage(IOException("Download of x failed: HTTP 404")))
        assertEquals(expected, downloadErrorMessage(SocketTimeoutException("timeout")))
        assertEquals("nope", downloadErrorMessage(IllegalStateException("nope")))
        assertEquals("IllegalStateException", downloadErrorMessage(IllegalStateException()))
    }

    @Test fun `retranscribe cancel keeps old transcript and ends done`() {
        val r = afterCancel(queuedRetranscribe().copy(status = Status.TRANSCRIBING))
        assertEquals(Status.DONE, r.status)
        assertEquals("[0:00] old", r.transcript)
        assertNull(r.error)
        assertFalse(r.pendingRetranscribe)
    }

    @Test fun `retranscribe success replaces transcript and summarizes again with items unchecked`() {
        val r = afterTranscript(queuedRetranscribe().copy(status = Status.TRANSCRIBING), "[0:00] new", "small.en")
        assertEquals("[0:00] new", r.transcript)
        assertEquals("small.en", r.modelUsed)
        assertFalse(r.pendingRetranscribe)
        assertEquals(Status.SUMMARIZING, r.status)
        assertTrue(r.wantSummary)
        assertFalse(summaryDataFromJson(r.summaryJson!!)!!.actionItems.single().done)

        val plain = afterTranscript(
            queuedRetranscribe(summaryJson = null).copy(status = Status.TRANSCRIBING), "[0:00] new", "base.en",
        )
        assertEquals(Status.DONE, plain.status)
        assertFalse(plain.wantSummary)
        assertEquals("[0:00] new", plain.transcript)
    }

    @Test fun `transcribe requeues a failed row and clears the error`() {
        val failed = conv(status = Status.FAILED).copy(error = "boom", progress = 40)
        val r = forEnqueue(failed, ProcessingJob.TRANSCRIBE)!!
        assertEquals(Status.QUEUED, r.status)
        assertNull(r.error)
        assertEquals(0, r.progress)
    }

    @Test fun `rows being recorded or processed are not requeued`() {
        for (s in listOf(Status.RECORDING, Status.TRANSCRIBING, Status.SUMMARIZING)) {
            assertNull(forEnqueue(conv(status = s, transcript = "t"), ProcessingJob.TRANSCRIBE))
        }
    }

    @Test fun `transcription percent is read from engine progress text`() {
        assertEquals(42, transcribePercent("Transcribing… 42%"))
        assertEquals(0, transcribePercent("Transcribing… 0%"))
        assertNull(transcribePercent("Downloading speech model (1/2)… 42%"))
        assertNull(transcribePercent("Loading speech model…"))
    }
}
