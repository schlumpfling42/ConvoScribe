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

/**
 * Downloads the speech models once, on first use (~104 MB total), into the
 * app's own storage. Each file is written to "*.part" and renamed only when
 * complete, so an interrupted download is retried next time.
 */
object ModelManager {

    private const val WHISPER =
        "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny.en/resolve/main"

    const val ENCODER = "tiny.en-encoder.int8.onnx"
    const val DECODER = "tiny.en-decoder.int8.onnx"
    const val TOKENS = "tiny.en-tokens.txt"
    const val VAD = "silero_vad.onnx"

    private val files = listOf(
        ENCODER to "$WHISPER/$ENCODER",
        DECODER to "$WHISPER/$DECODER",
        TOKENS to "$WHISPER/$TOKENS",
        VAD to "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$VAD",
    )

    fun modelDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "models/whisper-tiny.en")

    fun isReady(context: Context): Boolean =
        files.all { (name, _) -> File(modelDir(context), name).isFile }

    suspend fun ensureModels(context: Context, onProgress: (String) -> Unit): File =
        withContext(Dispatchers.IO) {
            val dir = modelDir(context).apply { mkdirs() }
            val missing = files.filter { (name, _) -> !File(dir, name).isFile }
            if (missing.isEmpty()) return@withContext dir

            val client = OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build()

            missing.forEachIndexed { index, (name, url) ->
                val label = "Downloading speech model (${index + 1}/${missing.size})"
                onProgress("$label…")
                val part = File(dir, "$name.part")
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
                                    val pct = (done * 100 / total).toInt()
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        onProgress("$label… $pct%")
                                    }
                                }
                            }
                        }
                    }
                    if (total > 0 && done != total) throw IOException("Download of $name was incomplete")
                }
                val target = File(dir, name)
                target.delete()
                if (!part.renameTo(target)) throw IOException("Could not save $name")
            }
            dir
        }
}
