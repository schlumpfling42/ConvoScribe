package com.example.convoscribe.transcribe

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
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
 * Whisper only looks at 30 seconds at a time, so the recording is first cut
 * into speech segments by the Silero voice-activity detector (segments are
 * capped at 20 s), and each segment is decoded separately. This also skips
 * silence, which saves a lot of time on real conversations.
 */
class OnDeviceEngine(private val context: Context) : TranscriptionEngine {

    override suspend fun transcribe(pcmFile: File, onProgress: (String) -> Unit): String {
        val dir = ModelManager.ensureModels(context, onProgress)

        return withContext(Dispatchers.Default) {
            onProgress("Loading speech model…")
            val recognizer = OfflineRecognizer(
                config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = OfflineModelConfig(
                        whisper = OfflineWhisperModelConfig(
                            encoder = File(dir, ModelManager.ENCODER).path,
                            decoder = File(dir, ModelManager.DECODER).path,
                            language = "en",
                            task = "transcribe",
                        ),
                        tokens = File(dir, ModelManager.TOKENS).path,
                        modelType = "whisper",
                        numThreads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4),
                    ),
                    decodingMethod = "greedy_search",
                )
            )
            val vad = Vad(
                config = VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = File(dir, ModelManager.VAD).path,
                        threshold = 0.5f,
                        minSilenceDuration = 0.5f,
                        minSpeechDuration = 0.25f,
                        windowSize = VAD_WINDOW,
                        maxSpeechDuration = 20f, // stay well under Whisper's 30 s limit
                    ),
                    sampleRate = SAMPLE_RATE,
                    numThreads = 1,
                )
            )

            try {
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

                onProgress("Transcribing… 0%")
                Pcm.forEachWindow(pcmFile, VAD_WINDOW) { window ->
                    ensureActive()
                    vad.acceptWaveform(window)
                    fed += window.size
                    drain()
                    val pct = (fed * 100 / total).toInt().coerceAtMost(100)
                    if (pct != lastPct) {
                        lastPct = pct
                        onProgress("Transcribing… $pct%")
                    }
                }
                vad.flush()
                drain()
                lines.joinToString("\n")
            } finally {
                vad.release()
                recognizer.release()
            }
        }
    }

    private fun decode(recognizer: OfflineRecognizer, samples: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            return cleanup(recognizer.getResult(stream).text)
        } finally {
            stream.release()
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val VAD_WINDOW = 512 // samples; required by Silero VAD at 16 kHz

        private val NON_SPEECH = Regex("""^[\[(].*[\])]$""")

        /** Drops Whisper's non-speech tags like "[BLANK_AUDIO]" or "(music)". */
        fun cleanup(text: String): String {
            val t = text.trim()
            return if (NON_SPEECH.matches(t)) "" else t
        }
    }
}
