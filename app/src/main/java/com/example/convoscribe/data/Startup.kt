package com.example.convoscribe.data

import android.content.Context
import android.util.Log
import kotlin.coroutines.cancellation.CancellationException
import com.example.convoscribe.pipeline.ProcessingService
import com.example.convoscribe.record.RecorderState
import com.example.convoscribe.record.RecordingService
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val LEGACY_NAME = Regex("""rec_(\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2})\.pcm""")
private val LEGACY_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ENGLISH)

/** Millis for `rec_yyyy-MM-dd_HH-mm-ss.pcm` in [zone], or null when the name doesn't match. */
fun parseLegacyName(name: String, zone: ZoneId): Long? {
    val stamp = LEGACY_NAME.matchEntire(name)?.groupValues?.get(1) ?: return null
    return try {
        LocalDateTime.parse(stamp, LEGACY_FORMAT).atZone(zone).toInstant().toEpochMilli()
    } catch (e: DateTimeParseException) {
        null
    }
}

/** 16 kHz x 2 bytes = 32 bytes per millisecond. */
fun durationMsFromPcmBytes(bytes: Long): Long = bytes / 32

/** One-time import of old recordings, recovery of interrupted ones, and cleanup of the old model. */
suspend fun runStartup(context: Context) {
    try {
        withContext(Dispatchers.IO) { runStartupSteps(context) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Startup failed", e)
    }
}

private suspend fun runStartupSteps(context: Context) {
    val repo = AppGraph.repo(context)
    val prefs = context.applicationContext.getSharedPreferences("startup", Context.MODE_PRIVATE)

    if (!prefs.getBoolean("imported_v1", false)) {
        val files = RecordingService.recordingsDir(context).listFiles { f ->
            f.isFile && f.name.endsWith(".pcm")
        }.orEmpty()
        var anyFailed = false
        for (pcm in files) {
            try {
                if (repo.findByAudioPath(pcm.absolutePath) != null) continue
                val createdAt = parseLegacyName(pcm.name, ZoneId.systemDefault()) ?: pcm.lastModified()
                val txt = File(pcm.parentFile, pcm.nameWithoutExtension + ".txt")
                val transcript = if (txt.isFile) txt.readText() else null
                repo.insert(
                    Conversation(
                        title = fallbackTitle(createdAt),
                        createdAt = createdAt,
                        durationMs = durationMsFromPcmBytes(pcm.length()),
                        audioPath = pcm.absolutePath,
                        status = if (transcript != null) Status.DONE else Status.QUEUED,
                        wantSummary = false,
                        transcript = transcript,
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                anyFailed = true
                Log.e(TAG, "Could not import ${pcm.name}", e)
            }
        }
        if (!anyFailed) prefs.edit().putBoolean("imported_v1", true).apply()
    }

    try {
        if (!RecordingService.isActive && RecordingService.state.value !is RecorderState.Recording) {
            for (c in repo.byStatus(Status.RECORDING)) {
                try {
                    repo.update(
                        c.copy(
                            durationMs = durationMsFromPcmBytes(File(c.audioPath).length()),
                            status = Status.QUEUED,
                        )
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Could not recover recording ${c.id}", e)
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Recovery of interrupted recordings failed", e)
    }

    runCatching {
        File(context.filesDir, "models/whisper-tiny.en").deleteRecursively()
        context.getExternalFilesDir(null)?.let { File(it, "models/whisper-tiny.en").deleteRecursively() }
    }

    // Processing that was interrupted (the app was killed, maybe by a crash in that very row) is
    // marked FAILED, not requeued, so one fatal recording can't crash every app start. Transcript
    // and summary are kept; "Try again" queues it again.
    if (!ProcessingService.isRunning) {
        try {
            repo.failInterrupted(INTERRUPTED)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Could not mark interrupted conversations", e)
        }
    }

    if (repo.byStatus(Status.QUEUED).isNotEmpty()) ProcessingService.start(context)
}

private const val TAG = "ConvoScribe"
const val INTERRUPTED = "Processing was interrupted"
