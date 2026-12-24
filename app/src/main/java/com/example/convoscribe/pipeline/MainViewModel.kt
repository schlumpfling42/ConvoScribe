package com.example.convoscribe.pipeline

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.convoscribe.record.RecordingService
import com.example.convoscribe.settings.SettingsRepository
import com.example.convoscribe.summary.Summary
import com.example.convoscribe.summary.SummaryRouter
import com.example.convoscribe.transcribe.OnDeviceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

enum class PipelineMode { TRANSCRIBE_ONLY, TRANSCRIBE_AND_SUMMARY }

data class UiState(
    val busy: Boolean = false,
    val status: String = "",
    val result: String = "",
)

/**
 * Runs transcription and summarization. Lives in a ViewModel so the work keeps
 * going when the screen rotates.
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private var job: Job? = null

    /** Transcribes a finished recording, then optionally summarizes it. */
    fun process(pcm: File, mode: PipelineMode) = launchWork("Preparing…") {
        val transcript = OnDeviceEngine(getApplication()).transcribe(pcm, ::setStatus)
        val txt = transcriptFileFor(pcm)
        withContext(Dispatchers.IO) { txt.writeText(transcript) } // cache: re-summarize without re-transcribing

        when {
            transcript.isBlank() -> finish("No speech was detected in the recording.", "")
            mode == PipelineMode.TRANSCRIBE_ONLY -> finish("Done.", transcript)
            else -> summarizeAndShow(transcript)
        }
    }

    /** Summarizes the most recent cached transcript (e.g. after fixing the server settings). */
    fun resummarizeLatest() = launchWork("Loading transcript…") {
        val txt = latestTranscript()
        val transcript = txt?.let { withContext(Dispatchers.IO) { it.readText() } }
        if (transcript.isNullOrBlank()) finish("There's no transcript to summarize yet.", "")
        else summarizeAndShow(transcript)
    }

    fun cancel() {
        job?.cancel()
    }

    fun hasTranscript(): Boolean = latestTranscript() != null

    private suspend fun summarizeAndShow(transcript: String) {
        setStatus("Summarizing…")
        val router = SummaryRouter(SettingsRepository(getApplication()).remoteEngine())
        val summary = router.summarize(transcript, ::setStatus)
        finish("Done. ${summary.source}", format(summary, transcript))
    }

    private fun launchWork(initialStatus: String, block: suspend () -> Unit) {
        if (job?.isActive == true) return
        _ui.value = UiState(busy = true, status = initialStatus)
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                _ui.update { it.copy(status = "Cancelled.") }
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(status = "Failed: ${e.message ?: e.javaClass.simpleName}") }
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    private fun setStatus(s: String) = _ui.update { it.copy(status = s) }

    private fun finish(status: String, result: String) =
        _ui.update { it.copy(status = status, result = result) }

    private fun transcriptFileFor(pcm: File) = File(pcm.parentFile, pcm.nameWithoutExtension + ".txt")

    private fun latestTranscript(): File? =
        RecordingService.recordingsDir(getApplication()).listFiles { f -> f.extension == "txt" }
            ?.maxByOrNull { it.lastModified() }

    private fun format(s: Summary, transcript: String) = buildString {
        appendLine("SUMMARY")
        appendLine(s.summary.ifBlank { "—" })
        if (s.actionItems.isNotEmpty()) {
            appendLine()
            appendLine("ACTION ITEMS")
            s.actionItems.forEach { appendLine("• $it") }
        }
        if (s.keyPoints.isNotEmpty()) {
            appendLine()
            appendLine("KEY POINTS")
            s.keyPoints.forEach { appendLine("• $it") }
        }
        appendLine()
        appendLine("TRANSCRIPT")
        append(transcript)
    }
}
