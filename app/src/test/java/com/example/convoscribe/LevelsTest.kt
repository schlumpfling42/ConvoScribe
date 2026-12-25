package com.example.convoscribe

import com.example.convoscribe.record.freeSpaceOk
import com.example.convoscribe.record.isVoiceLike
import com.example.convoscribe.record.levelToBar
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LevelsTest {
    @Test fun barMapping() {
        assertEquals(0f, levelToBar(-60f), 1e-6f)
        assertEquals(1f, levelToBar(0f), 1e-6f)
        assertEquals(0.5f, levelToBar(-30f), 1e-6f)
        assertEquals(0f, levelToBar(-120f), 1e-6f)
        assertEquals(1f, levelToBar(6f), 1e-6f)
    }

    @Test fun voiceLike() {
        assertTrue(isVoiceLike(-20f))
        assertFalse(isVoiceLike(-50f))
    }

    @Test fun freeSpaceCheck() {
        val dir = object : File(".") {
            override fun getUsableSpace(): Long = 499L * 1024 * 1024
        }
        assertFalse(freeSpaceOk(dir))
        val big = object : File(".") {
            override fun getUsableSpace(): Long = 500L * 1024 * 1024
        }
        assertTrue(freeSpaceOk(big))
    }
}
