package com.example.convoscribe.ui.detail

import android.app.Application
import com.example.convoscribe.transcribe.SoundOptions
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.convoscribe.data.AppGraph
import com.example.convoscribe.data.Conversation
import com.example.convoscribe.data.Status
import com.example.convoscribe.data.summaryDataFromJson
import com.example.convoscribe.data.toJson
import com.example.convoscribe.pipeline.ProcessingJob
import com.example.convoscribe.pipeline.ProcessingService
import com.example.convoscribe.settings.SettingsRepository
import com.example.convoscribe.transcribe.SpeechModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DetailViewModel(app: Application, private val id: Long) : AndroidViewModel(app) {
    private val repo = AppGraph.repo(app)

    private val _conversation = MutableStateFlow<Conversation?>(null)
    val conversation: StateFlow<Conversation?> = _conversation

    /** True once the row has disappeared (deleted here or elsewhere): the screen should close. */
    private val _gone = MutableStateFlow(false)
    val gone: StateFlow<Boolean> = _gone

    private val _player = MutableStateFlow<PcmPlayer?>(null)
    /** Null until the recording is known to exist; also null when the audio file is missing. */
    val player: StateFlow<PcmPlayer?> = _player

    /** The model chosen in Settings (read off the main thread); null until loaded. */
    private val _settingsModel = MutableStateFlow<SpeechModel?>(null)
    val settingsModel: StateFlow<SpeechModel?> = _settingsModel

    private var playerChecked = false
    private var released = false

    init {
        viewModelScope.launch {
            _settingsModel.value = withContext(Dispatchers.IO) { SettingsRepository(app).speechModel }
        }
        viewModelScope.launch {
            repo.observe(id).collect { c ->
                if (c == null) {
                    _gone.value = true
                } else {
                    _conversation.value = c
                    ensurePlayer(c)
                }
            }
        }
    }

    private suspend fun ensurePlayer(c: Conversation) {
        if (playerChecked || c.status == Status.RECORDING) return
        playerChecked = true
        val file = File(c.audioPath).let { if (it.isAbsolute) it else File(getApplication<Application>().filesDir, c.audioPath) }
        val p = withContext(Dispatchers.IO) {
            val sound = runCatching { SettingsRepository(getApplication()).soundOptions }.getOrDefault(SoundOptions())
            PcmPlayer(file, sound).takeIf { it.available }
        }
        if (released) p?.release() else _player.value = p
    }

    /** Stops playback and frees the audio resources; safe to call more than once. */
    fun releasePlayer() {
        released = true
        _player.value?.release()
        _player.value = null
    }

    override fun onCleared() {
        releasePlayer()
    }

    /** Runs a read-modify-write on the latest stored row, off the main thread. */
    private fun edit(what: String, block: (Conversation) -> Conversation?) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val c = repo.get(id) ?: return@launch
                block(c)?.let { repo.update(it) }
            } catch (e: Exception) {
                Log.e(TAG, "Could not $what", e)
            }
        }
    }

    fun rename(title: String) {
        val t = title.trim()
        if (t.isEmpty()) return
        edit("rename conversation $id") { it.copy(title = t, titleEdited = true) }
    }

    fun toggleActionItem(index: Int) = edit("update action item of $id") { c ->
        val data = c.summaryJson?.let(::summaryDataFromJson) ?: return@edit null
        if (index !in data.actionItems.indices) return@edit null
        val items = data.actionItems.toMutableList()
        items[index] = items[index].copy(done = !items[index].done)
        c.copy(summaryJson = data.copy(actionItems = items).toJson())
    }

    fun enqueue(job: ProcessingJob, model: SpeechModel? = null) {
        ProcessingService.enqueue(getApplication(), id, job, model)
    }

    /** "Try again" after a failure (see the task rulings). */
    fun tryAgain() {
        val c = _conversation.value ?: return
        // A failed re-transcription keeps its pending flag: it must transcribe again, not just summarize.
        val job = if (!c.pendingRetranscribe && !c.transcript.isNullOrBlank() && c.wantSummary) {
            ProcessingJob.SUMMARIZE
        } else ProcessingJob.TRANSCRIBE
        enqueue(job)
    }

    fun cancelProcessing() = ProcessingService.cancel(getApplication(), id)

    /** Deletes the conversation, then calls [onDone] on the main thread (also when deleting failed). */
    fun delete(onDone: () -> Unit) {
        val c = _conversation.value
        releasePlayer()
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    if (c != null && c.status in PROCESSING) ProcessingService.cancel(ctx, id)
                    repo.delete(id)
                } catch (e: Exception) {
                    Log.e(TAG, "Could not delete conversation $id", e)
                }
            }
            onDone()
        }
    }

    companion object {
        private const val TAG = "ConvoScribe"
        val PROCESSING = setOf(Status.QUEUED, Status.TRANSCRIBING, Status.SUMMARIZING)
    }
}
