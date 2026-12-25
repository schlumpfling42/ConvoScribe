package com.example.convoscribe.transcribe

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 2nd-order Butterworth low-cut (high-pass) filter. Removes rumble (air
 * conditioning, traffic, handling noise) that would otherwise fool the volume
 * boost into thinking the room is already loud. Keeps state across calls.
 */
class HighPass(sampleRate: Int, cutoffHz: Float) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    init {
        val w = 2 * PI * cutoffHz / sampleRate
        val alpha = sin(w) / (2 * sqrt(0.5)) // Q = 1/sqrt(2)
        val c = cos(w)
        val a0 = 1 + alpha
        b0 = (1 + c) / 2 / a0
        b1 = -(1 + c) / a0
        b2 = (1 + c) / 2 / a0
        a1 = -2 * c / a0
        a2 = (1 - alpha) / a0
    }

    /** Returns a new array; the input is not modified. */
    fun process(samples: FloatArray): FloatArray {
        val out = FloatArray(samples.size)
        for (i in samples.indices) {
            val x = samples[i].toDouble()
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            out[i] = y.toFloat()
        }
        return out
    }
}

/**
 * Feed-forward compressor: above [thresholdDb] the level rises only 1/[ratio]
 * as fast, then [makeupDb] lifts everything back up. Narrows the gap between a
 * nearby voice and one across the room, inside the same sentence.
 */
class Compressor(
    sampleRate: Int,
    private val thresholdDb: Float = -40f,
    private val ratio: Float = 4f,
    attackSec: Float = 0.010f,
    releaseSec: Float = 0.200f,
    private val makeupDb: Float = 15f,
) {
    private val attack = 1f - exp(-1f / (attackSec * sampleRate))
    private val release = 1f - exp(-1f / (releaseSec * sampleRate))
    private var env = 0f

    fun process(samples: FloatArray): FloatArray {
        val out = FloatArray(samples.size)
        for (i in samples.indices) {
            val x = samples[i]
            val a = abs(x)
            env += (a - env) * (if (a > env) attack else release)
            val levelDb = if (env < 1e-7f) -140f else 20f * log10(env)
            val reductionDb = if (levelDb > thresholdDb) (thresholdDb + (levelDb - thresholdDb) / ratio) - levelDb else 0f
            out[i] = x * 10f.pow((reductionDb + makeupDb) / 20f)
        }
        return out
    }
}

/** Peak limiter: instant attack, [releaseSec] release, never above [ceilingDb]. */
class Limiter(sampleRate: Int, ceilingDb: Float = -1f, releaseSec: Float = 0.050f) {
    private val ceiling = 10f.pow(ceilingDb / 20f)
    private val release = 1f - exp(-1f / (releaseSec * sampleRate))
    private var gain = 1f

    fun process(samples: FloatArray): FloatArray {
        val out = FloatArray(samples.size)
        for (i in samples.indices) {
            val x = samples[i]
            val a = abs(x)
            val needed = if (a * gain > ceiling) ceiling / a else 1f
            gain = if (needed < gain) needed else gain + (1f - gain) * release
            out[i] = (x * gain).coerceIn(-ceiling, ceiling)
        }
        return out
    }
}

/**
 * The room-pickup chain fed to speech detection and transcription:
 * low-cut 150 Hz (twice, 24 dB/octave) → volume boost → compressor → limiter.
 * One instance per recording; the stored audio file is never changed.
 */
class SpeechChain(sampleRate: Int, maxGain: Float) {
    private val hp1 = HighPass(sampleRate, LOW_CUT_HZ)
    private val hp2 = HighPass(sampleRate, LOW_CUT_HZ)
    val agc = Agc(sampleRate, maxGain = maxGain)
    private val comp = Compressor(sampleRate)
    private val limiter = Limiter(sampleRate)

    fun process(samples: FloatArray): FloatArray =
        limiter.process(comp.process(agc.process(hp2.process(hp1.process(samples)))))

    companion object {
        const val LOW_CUT_HZ = 150f
    }
}
