package com.example.convoscribe.transcribe

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** The optional sound filters chosen in Settings. */
data class SoundOptions(
    val clarity: Boolean = false,
    val echoRemoval: Boolean = false,
    val noiseGate: Boolean = false,
) {
    val any: Boolean get() = clarity || echoRemoval || noiseGate
}

/**
 * The optional filters, in order: echo removal → clarity boost → noise gate. Every stage
 * returns exactly as many samples as it gets, so this fits anywhere in the chain. One
 * instance per recording or playback position (the stages keep state).
 */
class SoundExtras(sampleRate: Int, options: SoundOptions) {
    private val echo = if (options.echoRemoval) EchoReducer(sampleRate) else null
    private val clarity = if (options.clarity) ClarityBoost(sampleRate) else null
    private val gate = if (options.noiseGate) NoiseGate(sampleRate) else null

    fun process(samples: FloatArray): FloatArray {
        var x = samples
        echo?.let { x = it.process(x) }
        clarity?.let { x = it.process(x) }
        gate?.let { x = it.process(x) }
        return x
    }
}

/**
 * "Sharpening": a +[gainDb] bell around [centerHz], where consonants (s, t, k) carry most
 * of what makes speech understandable. Makes voices crisper, especially distant ones.
 */
class ClarityBoost(sampleRate: Int, centerHz: Float = 3000f, gainDb: Float = 6f, q: Float = 0.9f) {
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
        val a = 10.0.pow(gainDb / 40.0)
        val w = 2 * PI * centerHz / sampleRate
        val alpha = sin(w) / (2 * q)
        val c = cos(w)
        val a0 = 1 + alpha / a
        b0 = (1 + alpha * a) / a0
        b1 = -2 * c / a0
        b2 = (1 - alpha * a) / a0
        a1 = -2 * c / a0
        a2 = (1 - alpha / a) / a0
    }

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
 * Downward noise gate: tracks the background level and turns sound down by [depthDb]
 * whenever nothing rises [openAboveDb] above it, so the gaps between words go quiet.
 * Works relative to the room's own noise, so it adapts to any mic level. Can also turn
 * down very faint voices, which is why it is off by default.
 */
class NoiseGate(
    sampleRate: Int,
    private val openAboveDb: Float = 8f,
    depthDb: Float = 20f,
) {
    private val envAttack = 1f - exp(-1f / (0.005f * sampleRate))
    private val envRelease = 1f - exp(-1f / (0.100f * sampleRate))
    private val floorRise = 10f.pow(3f / 20f / sampleRate) // the background estimate creeps up 3 dB a second
    private val gainOpen = 1f - exp(-1f / (0.005f * sampleRate))
    private val gainClose = 1f - exp(-1f / (0.150f * sampleRate))
    private val closed = 10f.pow(-depthDb / 20f)
    private val openRatio = 10f.pow(openAboveDb / 20f)
    private val warmup = sampleRate / 10 // the first 0.1 s only measures the room
    private var seen = 0
    private var env = 0f
    private var floor = 1f // drops to the room's level as soon as the warm-up ends
    private var gain = 1f

    fun process(samples: FloatArray): FloatArray {
        val out = FloatArray(samples.size)
        for (i in samples.indices) {
            val a = abs(samples[i])
            env += (a - env) * (if (a > env) envAttack else envRelease)
            if (seen < warmup) seen++ else floor = if (env < floor) max(env, 1e-7f) else floor * floorRise
            val target = if (env > floor * openRatio) 1f else closed
            gain += (target - gain) * (if (target > gain) gainOpen else gainClose)
            out[i] = samples[i] * gain
        }
        return out
    }
}

/**
 * Echo removal: estimates the room's late echo in each frequency band from what was heard
 * [delaySec] earlier, decaying as a room with a [t60Sec] echo time would, and subtracts it
 * (spectral subtraction, at most [maxCutDb]). Distant voices reach the mic mostly as echo,
 * which smears words together. Adds 32 ms of delay; output length always equals input.
 */
class EchoReducer(
    sampleRate: Int,
    t60Sec: Float = 0.5f,
    delaySec: Float = 0.05f,
    maxCutDb: Float = 12f,
) {
    private val n = FRAME
    private val hop = FRAME / 2
    private val window = FloatArray(n) { i -> sqrt(0.5f - 0.5f * cos(2 * PI.toFloat() * i / n)) } // sqrt-Hann, periodic
    private val delayFrames = max(1, (delaySec * sampleRate / hop).toInt())
    private val decay = exp(-2.0 * 3.0 * ln(10.0) / t60Sec * delayFrames * hop / sampleRate).toFloat()
    private val minGain = 10f.pow(-maxCutDb / 20f)
    private val bins = n / 2 + 1
    private val history = Array(delayFrames) { FloatArray(bins) }
    private var histPos = 0
    private val smooth = FloatArray(bins)

    private val inBuf = FloatArray(n) // the last n input samples (zeros at the start)
    private val ola = FloatArray(n)
    private val outQueue = ArrayDeque<Float>().apply { repeat(n) { addLast(0f) } } // fixed latency
    private val re = FloatArray(n)
    private val im = FloatArray(n)

    fun process(samples: FloatArray): FloatArray {
        for (s in samples) pushSample(s)
        val out = FloatArray(samples.size)
        for (i in out.indices) out[i] = outQueue.removeFirst()
        return out
    }

    private var pending = 0

    private fun pushSample(s: Float) {
        // Shift-in buffer: the newest hop samples go at the end of inBuf.
        inBuf[n - hop + pending] = s
        pending++
        if (pending == hop) {
            processFrame()
            System.arraycopy(inBuf, hop, inBuf, 0, n - hop)
            pending = 0
        }
    }

    private fun processFrame() {
        for (i in 0 until n) { re[i] = inBuf[i] * window[i]; im[i] = 0f }
        fft(re, im, false)
        val old = history[histPos]
        for (k in 0 until bins) {
            val p = re[k] * re[k] + im[k] * im[k]
            smooth[k] = 0.5f * smooth[k] + 0.5f * p
            val late = decay * old[k]
            val g = if (smooth[k] > 1e-12f) sqrt(max(1f - late / smooth[k], minGain * minGain)) else 1f
            re[k] *= g; im[k] *= g
            if (k in 1 until n / 2) { re[n - k] = re[k]; im[n - k] = -im[k] }
            old[k] = smooth[k]
        }
        histPos = (histPos + 1) % delayFrames
        fft(re, im, true)
        for (i in 0 until n) ola[i] += re[i] * window[i]
        for (i in 0 until hop) outQueue.addLast(ola[i])
        System.arraycopy(ola, hop, ola, 0, n - hop)
        java.util.Arrays.fill(ola, n - hop, n, 0f)
    }

    companion object {
        const val FRAME = 512

        /** In-place radix-2 FFT; [inverse] includes the 1/n scaling. */
        fun fft(re: FloatArray, im: FloatArray, inverse: Boolean) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) {
                    var t = re[i]; re[i] = re[j]; re[j] = t
                    t = im[i]; im[i] = im[j]; im[j] = t
                }
            }
            var len = 2
            while (len <= n) {
                val ang = 2 * PI / len * (if (inverse) 1 else -1)
                val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
                var i = 0
                while (i < n) {
                    var cr = 1f; var ci = 0f
                    for (k in 0 until len / 2) {
                        val a = i + k; val b = a + len / 2
                        val tr = re[b] * cr - im[b] * ci
                        val ti = re[b] * ci + im[b] * cr
                        re[b] = re[a] - tr; im[b] = im[a] - ti
                        re[a] += tr; im[a] += ti
                        val ncr = cr * wr - ci * wi
                        ci = cr * wi + ci * wr; cr = ncr
                    }
                    i += len
                }
                len = len shl 1
            }
            if (inverse) for (i in 0 until n) { re[i] /= n; im[i] /= n }
        }
    }
}
