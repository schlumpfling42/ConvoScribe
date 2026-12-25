package com.example.convoscribe

import com.example.convoscribe.transcribe.Compressor
import com.example.convoscribe.transcribe.HighPass
import com.example.convoscribe.transcribe.Limiter
import com.example.convoscribe.transcribe.OnDeviceEngine
import com.example.convoscribe.transcribe.SpeechChain
import com.example.convoscribe.transcribe.rmsDbfs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

class SpeechChainTest {
    private val sr = 16_000

    private fun tone(hz: Float, db: Float, sec: Float = 1f): FloatArray {
        val amp = 10f.pow(db / 20f) * 1.4142f // RMS -> peak for a sine
        return FloatArray((sr * sec).toInt()) { i -> amp * sin(2 * PI * hz * i / sr).toFloat() }
    }

    /** Level of the last half, after filters have settled. */
    private fun tail(x: FloatArray) = rmsDbfs(x.copyOfRange(x.size / 2, x.size))

    @Test fun lowCutRemovesRumbleKeepsVoice() {
        val rumble = HighPass(sr, 150f).let { a -> HighPass(sr, 150f).process(a.process(tone(50f, -30f))) }
        val voice = HighPass(sr, 150f).let { a -> HighPass(sr, 150f).process(a.process(tone(1000f, -30f))) }
        assertTrue("rumble ${tail(rumble)}", tail(rumble) < -30f - 35f)
        assertEquals(-30f, tail(voice), 0.5f)
    }

    @Test fun lowCutKeepsStateAcrossCalls() {
        val whole = HighPass(sr, 150f).process(tone(300f, -20f))
        val split = HighPass(sr, 150f).let { f ->
            val t = tone(300f, -20f); f.process(t.copyOfRange(0, 7000)) + f.process(t.copyOfRange(7000, t.size))
        }
        for (i in whole.indices) assertEquals(whole[i], split[i], 1e-5f)
    }

    @Test fun compressorNarrowsLoudAndQuiet() {
        val loud = tail(Compressor(sr).process(tone(500f, -20f)))
        val quiet = tail(Compressor(sr).process(tone(500f, -45f)))
        // 25 dB apart going in; 4:1 above -40 dBFS leaves well under half of that.
        assertTrue("gap ${loud - quiet}", loud - quiet < 12f)
        assertEquals(-20f, loud, 2.5f) // makeup gain brings the loud one back (peak-tracking: ~1.7 dB under)
    }

    @Test fun limiterNeverExceedsCeiling() {
        val out = Limiter(sr).process(tone(500f, 0f)) // peaks at +3 dBFS, would clip
        val ceiling = 10f.pow(-1f / 20f)
        assertTrue(out.all { abs(it) <= ceiling + 1e-6f })
    }

    @Test fun chainLiftsFarVoiceOverRumble() {
        val n = sr * 4
        val rumble = tone(60f, -40f, 4f)
        val voice = tone(800f, -62f, 4f)
        val out = SpeechChain(sr, maxGain = 1000f).process(FloatArray(n) { rumble[it] + voice[it] })
        val voiceOnly = HighPass(sr, 1000f).let { a -> HighPass(sr, 1000f).process(a.process(HighPass(sr, 400f).process(out))) }
        // The far voice comes out near speaking level instead of staying buried at -62.
        assertTrue("voice ${tail(voiceOnly)}", tail(voiceOnly) > -35f)
    }

    @Test fun symbolOnlyLinesAreDropped() {
        assertEquals("", OnDeviceEngine.cleanup("( ( ( ("))
        assertEquals("", OnDeviceEngine.cleanup("..."))
        assertEquals("Next item.", OnDeviceEngine.cleanup("Next item."))
    }
}
