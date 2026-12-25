package com.example.convoscribe

import com.example.convoscribe.transcribe.Agc
import com.example.convoscribe.transcribe.OnDeviceEngine
import com.example.convoscribe.transcribe.rmsDbfs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class AgcTest {

    private val sr = 16_000

    /** Sine whose RMS (not peak) is [dbfs]. */
    private fun sine(dbfs: Float, seconds: Int): FloatArray {
        val rms = Math.pow(10.0, dbfs / 20.0)
        val peak = rms * sqrt(2.0)
        return FloatArray(sr * seconds) { i -> (peak * sin(2 * PI * 440.0 * i / sr)).toFloat() }
    }

    @Test
    fun `quiet speech is raised`() {
        val out = Agc().process(sine(-40f, 3))
        val last = out.copyOfRange(2 * sr, 3 * sr)
        assertEquals(-20f, rmsDbfs(last), 3f)
    }

    @Test
    fun `gain never exceeds cap`() {
        val agc = Agc()
        val out = agc.process(sine(-80f, 3))
        assertTrue(agc.currentGain <= 64f)
        assertTrue(rmsDbfs(out) <= -80f + 36.2f)
    }

    @Test
    fun `loud input is not boosted or clipped`() {
        val agc = Agc()
        val out = agc.process(sine(-6f, 3))
        assertEquals(1f, agc.currentGain, 0f)
        assertTrue(out.all { it in -1f..1f })
    }

    @Test
    fun `silence stays silent`() {
        val out = Agc().process(FloatArray(sr))
        assertTrue(out.all { it == 0f })
        assertEquals(-120f, rmsDbfs(out), 0f)
    }

    @Test
    fun `far-away speech segment is brought to a steady level`() {
        val out = OnDeviceEngine.normalizeSegment(sine(-50f, 1))
        assertEquals(-20f, rmsDbfs(out), 0.5f)
    }

    @Test
    fun `segment leveling never clips and caps its gain`() {
        val loud = OnDeviceEngine.normalizeSegment(sine(-3f, 1))
        assertTrue(loud.all { it in -0.99f..0.99f })
        val faint = OnDeviceEngine.normalizeSegment(sine(-90f, 1))
        assertTrue(rmsDbfs(faint) <= -90f + 60.1f) // at most 1000x
    }
}
