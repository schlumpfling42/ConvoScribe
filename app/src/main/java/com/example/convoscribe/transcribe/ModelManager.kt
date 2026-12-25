package com.example.convoscribe.transcribe

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The speech-to-text models the app can download. Parakeet is the default: in the room/TV
 * benchmark it made about 40% fewer word errors than Whisper Base at about the same speed.
 */
enum class SpeechModel(val id: String, val label: String, val approxMb: Int, val kind: Kind) {
    PARAKEET("parakeet-tdt-0.6b-v2", "Parakeet", 660, Kind.TRANSDUCER),
    BASE("base.en", "Whisper Base", 160, Kind.WHISPER),
    SMALL("small.en", "Whisper Small", 375, Kind.WHISPER);

    enum class Kind { WHISPER, TRANSDUCER }

    /** The folder under models/ (Whisper keeps its old name, so existing downloads stay valid). */
    val folder: String get() = if (kind == Kind.WHISPER) "whisper-$id" else id

    private val baseUrl
        get() = when (kind) {
            Kind.WHISPER -> "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-$id/resolve/main"
            Kind.TRANSDUCER -> "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-$id-int8/resolve/main"
        }

    val encoderName get() = if (kind == Kind.WHISPER) "$id-encoder.int8.onnx" else "encoder.int8.onnx"
    val decoderName get() = if (kind == Kind.WHISPER) "$id-decoder.int8.onnx" else "decoder.int8.onnx"
    val joinerName get() = "joiner.int8.onnx" // transducer only
    val tokensName get() = if (kind == Kind.WHISPER) "$id-tokens.txt" else "tokens.txt"

    /** File name to download URL. */
    fun files(): List<Pair<String, String>> {
        val names = if (kind == Kind.WHISPER) listOf(encoderName, decoderName, tokensName)
        else listOf(encoderName, decoderName, joinerName, tokensName)
        return names.map { it to "$baseUrl/$it" }
    }

    companion object {
        val DEFAULT = PARAKEET

        /** Unknown or missing ids fall back to [DEFAULT]. */
        fun fromId(id: String?): SpeechModel = entries.firstOrNull { it.id == id } ?: DEFAULT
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
 * Downloads the speech models on demand (Parakeet ~660 MB, Whisper Base ~160 MB, Small ~375 MB) into the
 * app's own storage. Each file is written to "*.part" and renamed only when
 * complete, so an interrupted download is retried next time.
 */
object ModelManager {

    const val VAD = "silero_vad.onnx"
    private const val VAD_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$VAD"

    private fun root(context: Context) = File(context.filesDir, "models")

    fun dir(context: Context, m: SpeechModel): File = File(root(context), m.folder)

    fun vadFile(context: Context): File = File(File(root(context), "vad"), VAD)

    /** Every file of [m] (final names, not .part) plus the VAD file is present. */
    fun isReady(context: Context, m: SpeechModel): Boolean =
        m.files().all { (name, _) -> File(dir(context, m), name).isFile } && vadFile(context).isFile

    /** Removes only [m]'s folder; the VAD stays. */
    fun delete(context: Context, m: SpeechModel) {
        dir(context, m).deleteRecursively()
    }

    suspend fun ensure(context: Context, m: SpeechModel, onProgress: (percent: Int) -> Unit): File =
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
                onProgress(index * 100 / missing.size)
                val part = File(targetDir, "$name.part")
                var attempt = 1
                while (true) {
                    try {
                        downloadResuming(client, url, part, name) { done, total ->
                            onProgress(((index * 100 + done * 100 / total) / missing.size).toInt())
                        }
                        break
                    } catch (e: IOException) {
                        // Connection drops are common on big files: keep the part file and resume.
                        if (attempt >= MAX_ATTEMPTS) throw e
                        delay(RETRY_DELAY_MS * attempt)
                        attempt++
                    }
                }
                val target = File(targetDir, name)
                target.delete()
                if (!part.renameTo(target)) throw IOException("Could not save $name")
            }
            dir
        }

    private const val MAX_ATTEMPTS = 5
    private const val RETRY_DELAY_MS = 3_000L

    /**
     * Downloads [url] into [part], continuing after the bytes already there (HTTP Range) when
     * the server allows it, starting over when it doesn't. Reports progress as (done, total) bytes.
     */
    internal suspend fun downloadResuming( // internal for tests
        client: OkHttpClient, url: String, part: File, name: String,
        onBytes: (done: Long, total: Long) -> Unit,
    ) = coroutineScope {
        val have = if (part.isFile) part.length() else 0L
        val req = Request.Builder().url(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 416) { // the part file is already complete or the server copy changed
                part.delete()
                throw IOException("Download of $name has to start over")
            }
            if (!resp.isSuccessful) throw IOException("Download of $name failed: HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Download of $name returned no data")
            val resuming = have > 0 && resp.code == 206
            val start = if (resuming) have else 0L
            val total = if (body.contentLength() > 0) start + body.contentLength() else -1L
            var done = start
            var lastPct = -1
            body.byteStream().use { input ->
                FileOutputStream(part, resuming).use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) { lastPct = pct; onBytes(done, total) }
                        }
                    }
                }
            }
            if (total > 0 && done != total) throw IOException("Download of $name was incomplete")
        }
    }
}
