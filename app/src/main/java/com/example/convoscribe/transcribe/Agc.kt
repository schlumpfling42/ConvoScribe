package com.example.convoscribe.transcribe

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

/** RMS level in dBFS (full scale = 1.0); -120 for silent or empty input. */
fun rmsDbfs(samples: FloatArray): Float {
    if (samples.isEmpty()) return -120f
    var sum = 0.0
    for (s in samples) sum += s.toDouble() * s
    val rms = sqrt(sum / samples.size)
    return if (rms <= 1e-6) -120f else (20.0 * log10(rms)).toFloat()
}

/**
 * Streaming automatic gain control. Lifts quiet speech toward [targetDbfs]
 * (never attenuates, never more than [maxGain]). Keep one instance per
 * recording: level and gain carry across calls to [process].
 */
class Agc(
    private val sampleRate: Int = 16_000,
    targetDbfs: Float = -20f,
    private val windowSec: Float = 1.5f,
    private val maxGain: Float = 16f,
) {
    private val targetRms = Math.pow(10.0, targetDbfs / 20.0).toFloat()
    private val levelAlpha = 1f - exp(-1f / (windowSec * sampleRate))
    private val attackAlpha = 1f - exp(-1f / (ATTACK_SEC * sampleRate))
    private val releaseAlpha = 1f - exp(-1f / (RELEASE_SEC * sampleRate))

    private var meanSquare = 0f
    private var primed = false

    var currentGain: Float = 1f
        private set

    /** Returns a new array; the input is not modified. */
    fun process(samples: FloatArray): FloatArray {
        if (!primed && samples.isNotEmpty()) {
            // Start the level estimate from the first block instead of from zero,
            // so the gain does not overshoot while the estimate warms up.
            var sum = 0.0
            for (s in samples) sum += s.toDouble() * s
            meanSquare = (sum / samples.size).toFloat()
            primed = true
        }
        val out = FloatArray(samples.size)
        var gain = currentGain
        var ms = meanSquare
        for (i in samples.indices) {
            val x = samples[i]
            ms += (x * x - ms) * levelAlpha
            val rms = sqrt(ms)
            val desired = if (rms < 1e-6f) maxGain else (targetRms / rms).coerceIn(1f, maxGain)
            val alpha = if (desired < gain) attackAlpha else releaseAlpha
            gain += (desired - gain) * alpha
            out[i] = (x * gain).coerceIn(-1f, 1f)
        }
        meanSquare = ms
        currentGain = gain.coerceIn(1f, maxGain)
        return out
    }

    private companion object {
        const val ATTACK_SEC = 0.05f
        const val RELEASE_SEC = 1.0f
    }
}
