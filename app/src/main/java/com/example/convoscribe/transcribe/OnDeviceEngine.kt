package com.example.convoscribe.transcribe

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Fully offline transcription with sherpa-onnx (API as of v2.0.4).
 *
 * Raw audio → GTCRN noise filter (streamed) → room chain → Silero voice-activity
 * detector, which cuts speech segments (capped at 20 s) → each segment leveled and
 * decoded by the chosen model (Parakeet or Whisper). Skipping silence saves a lot of
 * time on real conversations.
 */
class OnDeviceEngine(
    private val context: Context,
    private val model: SpeechModel,
    private val sensitivity: DetectorSensitivity = DetectorSensitivity.DEFAULT,
) : TranscriptionEngine {

    /** Recorded with each transcript so results can say which model made them. */
    val modelUsed: String get() = model.id

    override suspend fun transcribe(pcmFile: File, onProgress: (String) -> Unit): String {
        // Shared with Settings: joins a download that is already running instead of starting a second one.
        ModelDownloads.await(context, model) { onProgress(it.label) }
        val dir = ModelManager.dir(context, model)

        return withContext(Dispatchers.Default) {
            onProgress("Loading speech model…")
            val modelConfig = when (model.kind) {
                SpeechModel.Kind.WHISPER -> OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = File(dir, model.encoderName).path,
                        decoder = File(dir, model.decoderName).path,
                        language = "en",
                        task = "transcribe",
                    ),
                    tokens = File(dir, model.tokensName).path,
                    modelType = "whisper",
                    numThreads = THREADS,
                )
                SpeechModel.Kind.TRANSDUCER -> OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = File(dir, model.encoderName).path,
                        decoder = File(dir, model.decoderName).path,
                        joiner = File(dir, model.joinerName).path,
                    ),
                    tokens = File(dir, model.tokensName).path,
                    modelType = "nemo_transducer",
                    numThreads = THREADS,
                )
            }
            val recognizer = OfflineRecognizer(
                config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = modelConfig,
                    decodingMethod = "greedy_search",
                )
            )
            val vad = Vad(
                config = VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = ModelManager.vadFile(context).path,
                        threshold = sensitivity.threshold,
                        minSilenceDuration = 0.5f,
                        minSpeechDuration = 0.2f,
                        windowSize = VAD_WINDOW,
                        maxSpeechDuration = 20f, // stay well under Whisper's 30 s limit
                    ),
                    sampleRate = SAMPLE_RATE,
                    numThreads = 1,
                )
            )

            val filter = NoiseFilter.create(context, SAMPLE_RATE) // null if it can't load: transcribe unfiltered
            try {
                val chain = SpeechChain(SAMPLE_RATE, maxGain = MAX_GAIN) // one per run; the stored file is never modified
                val lines = mutableListOf<String>()
                val total = Pcm.sampleCount(pcmFile).coerceAtLeast(1)
                var fed = 0L
                var lastPct = -1

                fun drain() {
                    while (!vad.empty()) {
                        val segment = vad.front()
                        vad.pop()
                        val text = decode(recognizer, segment.samples)
                        if (text.isNotEmpty()) {
                            lines += "[${Pcm.formatTime(segment.start, SAMPLE_RATE)}] $text"
                        }
                    }
                }

                // The filter returns audio in its own block sizes; the VAD wants exact windows.
                val windows = Rechunker(VAD_WINDOW)
                fun feed(samples: FloatArray) = windows.push(samples) { w ->
                    vad.acceptWaveform(chain.process(w))
                    drain()
                }

                onProgress("Transcribing… 0%")
                Pcm.forEachWindow(pcmFile, VAD_WINDOW) { window ->
                    ensureActive()
                    feed(filter?.process(window) ?: window)
                    fed += window.size
                    val pct = (fed * 100 / total).toInt().coerceAtMost(100)
                    if (pct != lastPct) {
                        lastPct = pct
                        onProgress("Transcribing… $pct%")
                    }
                }
                filter?.flush()?.let(::feed)
                vad.flush()
                drain()
                lines.joinToString("\n")
            } finally {
                filter?.release()
                vad.release()
                recognizer.release()
            }
        }
    }

    private fun decode(recognizer: OfflineRecognizer, samples: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            // Whisper's default cap of 6 tokens a second cuts fast speech off mid-sentence.
            if (model.kind == SpeechModel.Kind.WHISPER) stream.setOption("max_tokens_per_second", "30")
            stream.acceptWaveform(normalizeSegment(samples), SAMPLE_RATE)
            recognizer.decode(stream)
            return cleanup(recognizer.getResult(stream).text)
        } finally {
            stream.release()
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val VAD_WINDOW = 512 // samples; required by Silero VAD at 16 kHz
        private val THREADS = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

        private val NON_SPEECH = Regex("""^[\[(*].*[\])*]$""")
        /** A word said 4+ times in a row ("and and and and"): a Whisper loop on faint audio. */
        private val WORD_LOOP = Regex("""\b(\w+)(?:[\s,]+\1\b){3,}""", RegexOption.IGNORE_CASE)
        /** A phrase of 8+ characters repeated 3+ times in a row: the same kind of loop. */
        private val PHRASE_LOOP = Regex("""(.{8,}?)(?:\s*\1){2,}""")

        private const val SEGMENT_TARGET_RMS = 0.1f // -20 dBFS
        private const val SEGMENT_MAX_GAIN = 1000f
        /** Up to +60 dB: far-away voices matter more than boosted hiss, which nobody listens to. */
        private const val MAX_GAIN = 1000f

        /**
         * Brings one speech segment to a steady loudness before Whisper hears it, so a
         * far-away voice reaches the model as loud as a near one. Never more than
         * [SEGMENT_MAX_GAIN]; peaks are limited so loud segments are never clipped.
         */
        fun normalizeSegment(samples: FloatArray): FloatArray {
            if (samples.isEmpty()) return samples
            var sum = 0.0
            var peak = 0f
            for (s in samples) { sum += s.toDouble() * s; peak = maxOf(peak, kotlin.math.abs(s)) }
            val rms = kotlin.math.sqrt(sum / samples.size).toFloat()
            if (rms < 1e-6f) return samples
            var gain = (SEGMENT_TARGET_RMS / rms).coerceAtMost(SEGMENT_MAX_GAIN)
            if (peak * gain > 0.99f) gain = 0.99f / peak
            return FloatArray(samples.size) { samples[it] * gain }
        }

        /** Drops Whisper's non-speech tags like "[BLANK_AUDIO]" or "(music)". */
        fun cleanup(text: String): String {
            val t = text.trim()
            if (NON_SPEECH.matches(t) || t.none { it.isLetterOrDigit() }) return ""
            return t.replace(WORD_LOOP, "$1").replace(PHRASE_LOOP, "$1").trim()
        }
    }
}
