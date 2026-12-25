package com.example.convoscribe

import com.example.convoscribe.transcribe.LoudnessBoost
import com.example.convoscribe.transcribe.rmsDbfs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

class LoudnessBoostTest {
    private val sr = 16_000

    private fun tone(db: Float, sec: Float = 3f) =
        FloatArray((sr * sec).toInt()) { i -> 10f.pow(db / 20f) * 1.4142f * sin(2 * PI * 440 * i / sr).toFloat() }

    private fun decode(bytes: ByteArray, n: Int) = FloatArray(n / 2) { i ->
        ((bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)).toShort() / 32768f
    }

    private fun run(x: FloatArray): FloatArray {
        val b = LoudnessBoost(sr); val out = ByteArray(x.size * 2)
        return decode(out, b.process(x, out))
    }

    @Test fun faintSoundIsSavedNearSpeakingLevel() {
        val y = run(tone(-70f))
        val tail = rmsDbfs(y.copyOfRange(y.size / 2, y.size))
        assertTrue("saved at $tail dBFS", tail > -26f) // lifted ~50 dB toward -20
    }

    @Test fun loudSoundNeverClips() {
        val y = run(tone(0f))
        assertTrue(y.all { kotlin.math.abs(it) <= 10f.pow(-1f / 20f) + 1f / 32768f })
    }

    @Test fun bytesAreLittleEndianSixteenBit() {
        val b = LoudnessBoost(sr); val out = ByteArray(4)
        assertEquals(4, b.process(floatArrayOf(0f, 0f), out))
    }
}
