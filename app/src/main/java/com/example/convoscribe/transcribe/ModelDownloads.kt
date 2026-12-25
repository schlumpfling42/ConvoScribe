package com.example.convoscribe.transcribe

import android.content.Context
import android.util.Log
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException

/** What the download of one speech model is doing right now. */
sealed interface DownloadState {
    data object Idle : DownloadState

    /** [label] is ready to show, e.g. "Downloading speech model 37%". */
    data class Running(val percent: Int, val label: String) : DownloadState

    data class Failed(val message: String) : DownloadState
}

/**
 * The one place that downloads speech models, for the whole process. Settings and the processing
 * queue both go through it, so a model is never fetched twice at the same time, and a download
 * keeps going when the screen that asked for it is left.
 *
 * Downloads run one after another (they share the voice-activity file), each re-checking
 * [ModelManager.isReady] once it has its turn.
 */
object ModelDownloads {
    private const val TAG = "ConvoScribe"
    private const val WAITING = "Waiting for another download…"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fileLock = Mutex()
    private val jobs = HashMap<WhisperModel, Deferred<Unit>>() // guarded by itself

    private val _state = MutableStateFlow<Map<WhisperModel, DownloadState>>(emptyMap())
    val state: StateFlow<Map<WhisperModel, DownloadState>> = _state.asStateFlow()

    private fun set(m: WhisperModel, s: DownloadState) = _state.update { it + (m to s) }

    private fun launchFor(context: Context, m: WhisperModel): Deferred<Unit> = synchronized(jobs) {
        jobs[m]?.takeIf { it.isActive }?.let { return@synchronized it }
        val app = context.applicationContext
        set(m, DownloadState.Running(0, WAITING))
        scope.async {
            try {
                fileLock.withLock {
                    if (!ModelManager.isReady(app, m)) {
                        set(m, DownloadState.Running(0, downloadLabel(0)))
                        ModelManager.ensure(app, m) { pct -> set(m, DownloadState.Running(pct, downloadLabel(pct))) }
                    }
                }
                set(m, DownloadState.Idle)
            } catch (e: CancellationException) {
                set(m, DownloadState.Idle)
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Download of ${m.id} failed", e)
                val message = downloadErrorMessage(e)
                set(m, DownloadState.Failed(message))
                throw if (e is IOException) IOException(message, e) else e
            }
        }.also { jobs[m] = it }
    }

    /** Starts downloading [model] unless it is already downloading. Returns at once. */
    fun start(context: Context, model: WhisperModel) {
        launchFor(context, model)
    }

    /**
     * Returns when [model] is ready: joins a download that is already running or starts one.
     * Throws when the download fails. Cancelling the caller does not stop the download.
     */
    suspend fun await(context: Context, model: WhisperModel, onProgress: (DownloadState.Running) -> Unit) {
        if (ModelManager.isReady(context.applicationContext, model)) return // the usual case: nothing to wait for
        val download = launchFor(context, model)
        coroutineScope {
            val watcher = launch {
                state.collect { (it[model] as? DownloadState.Running)?.let(onProgress) }
            }
            try {
                download.await()
            } finally {
                watcher.cancel()
            }
        }
    }
}
