package com.example.convoscribe.transcribe

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

enum class WhisperModel(val id: String, val label: String, val approxMb: Int) {
    BASE("base.en", "Base", 160),
    SMALL("small.en", "Small", 375);

    private val baseUrl get() = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-$id/resolve/main"

    val encoderName get() = "$id-encoder.int8.onnx"
    val decoderName get() = "$id-decoder.int8.onnx"
    val tokensName get() = "$id-tokens.txt"

    /** File name to download URL. */
    fun files(): List<Pair<String, String>> =
        listOf(encoderName, decoderName, tokensName).map { it to "$baseUrl/$it" }

    companion object {
        /** Unknown or missing ids fall back to [BASE]. */
        fun fromId(id: String?): WhisperModel = entries.firstOrNull { it.id == id } ?: BASE
    }
}

/** The text shown (row, notification, Settings) while a model downloads. */
fun downloadLabel(percent: Int): String = "Downloading speech model ${percent.coerceIn(0, 100)}%"

const val DOWNLOAD_FAILED_MESSAGE = "Couldn't download the speech model. Check your connection, then tap Try again."

/**
 * The message for a failed model download: any I/O problem (no network, unknown host, timeout, HTTP
 * error, full disk) becomes one plain sentence; anything else keeps its own message.
 */
fun downloadErrorMessage(e: Throwable): String =
    if (e is IOException) DOWNLOAD_FAILED_MESSAGE else e.message ?: e.javaClass.simpleName

/**
 * Downloads the speech models on demand (Base ~160 MB, Small ~375 MB) into the
 * app's own storage. Each file is written to "*.part" and renamed only when
 * complete, so an interrupted download is retried next time.
 */
object ModelManager {

    const val VAD = "silero_vad.onnx"
    private const val VAD_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$VAD"

    private fun root(context: Context) = File(context.filesDir, "models")

    fun dir(context: Context, m: WhisperModel): File = File(root(context), "whisper-${m.id}")

    fun vadFile(context: Context): File = File(File(root(context), "vad"), VAD)

    /** Every file of [m] (final names, not .part) plus the VAD file is present. */
    fun isReady(context: Context, m: WhisperModel): Boolean =
        m.files().all { (name, _) -> File(dir(context, m), name).isFile } && vadFile(context).isFile

    /** Removes only [m]'s folder; the VAD stays. */
    fun delete(context: Context, m: WhisperModel) {
        dir(context, m).deleteRecursively()
    }

    suspend fun ensure(context: Context, m: WhisperModel, onProgress: (percent: Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            val dir = dir(context, m).apply { mkdirs() }
            val vad = vadFile(context)
            vad.parentFile?.mkdirs()
            val missing = buildList {
                m.files().forEach { (name, url) -> if (!File(dir, name).isFile) add(Triple(dir, name, url)) }
                if (!vad.isFile) add(Triple(vad.parentFile!!, VAD, VAD_URL))
            }
            if (missing.isEmpty()) return@withContext dir
            val client = OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build()

            missing.forEachIndexed { index, (targetDir, name, url) ->
                // Overall percent over all missing files (never goes backwards).
                val before = index * 100 / missing.size
                onProgress(before)
                val part = File(targetDir, "$name.part")
                client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("Download of $name failed: HTTP ${resp.code}")
                    val body = resp.body ?: throw IOException("Download of $name returned no data")
                    val total = body.contentLength()
                    var done = 0L
                    var lastPct = -1
                    body.byteStream().use { input ->
                        FileOutputStream(part).use { out ->
                            val buf = ByteArray(1 shl 16)
                            while (true) {
                                ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                if (total > 0) {
                                    val pct = ((index * 100 + done * 100 / total) / missing.size).toInt()
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        onProgress(pct)
                                    }
                                }
                            }
                        }
                    }
                    if (total > 0 && done != total) throw IOException("Download of $name was incomplete")
                }
                val target = File(targetDir, name)
                target.delete()
                if (!part.renameTo(target)) throw IOException("Could not save $name")
            }
            dir
        }
}
