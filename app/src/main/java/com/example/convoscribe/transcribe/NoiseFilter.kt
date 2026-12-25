package com.example.convoscribe.transcribe

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiserConfig

/**
 * GTCRN noise filter (0.5 MB, bundled in the app): keeps voices, removes music, hum and
 * other background sound. Runs on the raw audio before the room chain, streamed in small
 * blocks so a recording of any length never has to fit in memory. Streaming gives the same
 * output as filtering the whole clip at once (checked against the benchmark).
 */
class NoiseFilter private constructor(private val denoiser: OnlineSpeechDenoiser) {

    /** Filtered audio for [samples]; the length can differ per call (the filter works in frames). */
    fun process(samples: FloatArray): FloatArray = denoiser.run(samples, SAMPLE_RATE).samples

    /** The audio still held inside the filter, at the end of the recording. */
    fun flush(): FloatArray = denoiser.flush().samples

    fun release() = denoiser.release()

    companion object {
        private const val TAG = "ConvoScribe"
        private const val SAMPLE_RATE = 16_000
        const val ASSET = "gtcrn_simple.onnx"

        /** Null when the filter can't load: transcription then runs without it instead of failing. */
        fun create(context: Context, sampleRate: Int): NoiseFilter? {
            if (sampleRate != SAMPLE_RATE) return null
            return try {
                val config = OnlineSpeechDenoiserConfig(
                    model = OfflineSpeechDenoiserModelConfig(
                        gtcrn = OfflineSpeechDenoiserGtcrnModelConfig(model = ASSET),
                        numThreads = 1,
                    ),
                )
                val d = OnlineSpeechDenoiser(context.assets, config)
                if (d.sampleRate != SAMPLE_RATE) {
                    d.release(); Log.w(TAG, "Noise filter runs at ${d.sampleRate} Hz, skipping it"); null
                } else NoiseFilter(d)
            } catch (e: Throwable) {
                Log.w(TAG, "Noise filter unavailable, transcribing without it", e)
                null
            }
        }
    }
}

/** Turns blocks of any size into windows of exactly [size] samples (the rest waits for more). */
class Rechunker(private val size: Int) {
    private val buf = FloatArray(size)
    private var filled = 0

    fun push(samples: FloatArray, emit: (FloatArray) -> Unit) {
        var i = 0
        while (i < samples.size) {
            val n = minOf(size - filled, samples.size - i)
            System.arraycopy(samples, i, buf, filled, n)
            filled += n
            i += n
            if (filled == size) {
                emit(buf.copyOf())
                filled = 0
            }
        }
    }

    /** Samples waiting for a full window. */
    val pending: Int get() = filled
}
