package com.example.convoscribe

import com.example.convoscribe.record.monoMix
import com.example.convoscribe.transcribe.ClarityBoost
import com.example.convoscribe.transcribe.EchoReducer
import com.example.convoscribe.transcribe.NoiseGate
import com.example.convoscribe.transcribe.SoundExtras
import com.example.convoscribe.transcribe.SoundOptions
import com.example.convoscribe.transcribe.rmsDbfs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class SoundExtrasTest {
    private val sr = 16_000
    private fun tone(hz: Float, sec: Float, amp: Float = 0.1f) =
        FloatArray((sr * sec).toInt()) { i -> amp * sin(2 * PI * hz * i / sr).toFloat() }
    private fun tail(x: FloatArray) = rmsDbfs(x.copyOfRange(x.size / 2, x.size))

    @Test fun everyStageKeepsTheLength() {
        val all = SoundExtras(sr, SoundOptions(clarity = true, echoRemoval = true, noiseGate = true))
        for (n in intArrayOf(1, 100, 512, 2000, 3333)) assertEquals(n, all.process(FloatArray(n)).size)
    }

    @Test fun clarityLiftsThreeKilohertzNotLowVoice() {
        assertTrue(tail(ClarityBoost(sr).process(tone(3000f, 1f))) - tail(tone(3000f, 1f)) > 5f)
        assertTrue(kotlin.math.abs(tail(ClarityBoost(sr).process(tone(200f, 1f))) - tail(tone(200f, 1f))) < 1f)
    }

    @Test fun gateQuietsSteadyNoiseButPassesABurst() {
        val r = Random(1)
        val noise = FloatArray(sr * 3) { (r.nextFloat() - 0.5f) * 0.002f }
        val g = NoiseGate(sr)
        val quiet = g.process(noise)
        assertTrue(tail(quiet) < tail(noise) - 10f)
        val burst = g.process(tone(500f, 0.5f, 0.1f))
        assertTrue(rmsDbfs(burst.copyOfRange(sr / 10, burst.size)) > rmsDbfs(tone(500f, 0.5f)) - 2f)
    }

    @Test fun echoFilterPassesAPureToneAfterItsDelay() {
        val x = tone(1000f, 2f)
        val y = EchoReducer(sr).process(x)
        // A steady tone is mostly "late echo" to the estimator, so some cut is expected, never more than the cap.
        assertTrue(tail(y) > tail(x) - 13f)
        assertTrue(tail(y) < tail(x) + 1f)
    }

    @Test fun fftRoundTrip() {
        val re = FloatArray(512) { Random(it).nextFloat() }; val orig = re.copyOf(); val im = FloatArray(512)
        EchoReducer.fft(re, im, false); EchoReducer.fft(re, im, true)
        assertArrayEquals(orig, re, 1e-4f)
    }

    @Test fun twoMicsAreAveraged() {
        assertArrayEquals(floatArrayOf(0.5f, 0f), monoMix(floatArrayOf(1f, 0f, 0.5f, -0.5f), 2), 1e-6f)
    }
}
