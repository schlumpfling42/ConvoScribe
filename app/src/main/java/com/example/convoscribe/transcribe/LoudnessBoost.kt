package com.example.convoscribe.transcribe

import kotlin.math.roundToInt

/**
 * Turns quiet sound all the way up for listening: lifted up to [MAX_GAIN] (+60 dB) toward
 * speaking level, with a limiter so nearby voices don't distort. Used on playback only, so
 * you can hear everything the mic caught; the saved recording stays exactly as recorded
 * (boosting the saved file made transcription worse in the benchmark).
 */
class LoudnessBoost(sampleRate: Int) {
    private val agc = Agc(sampleRate, maxGain = MAX_GAIN)
    private val limiter = Limiter(sampleRate)

    /** Boosts [samples] and writes them as 16-bit little-endian PCM into [out]; returns the byte count. */
    fun process(samples: FloatArray, out: ByteArray): Int = pcm16(limiter.process(agc.process(samples)), out)

    companion object {
        const val MAX_GAIN = 1000f
    }
}

/** Writes [samples] (-1..1) as 16-bit little-endian PCM into [out], rounded and clamped; returns the byte count. */
fun pcm16(samples: FloatArray, out: ByteArray): Int {
    for (i in samples.indices) {
        val v = (samples[i] * 32767f).roundToInt().coerceIn(-32768, 32767)
        out[2 * i] = (v and 0xFF).toByte()
        out[2 * i + 1] = (v shr 8).toByte()
    }
    return samples.size * 2
}
