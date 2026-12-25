package com.example.convoscribe

import com.example.convoscribe.transcribe.Rechunker
import org.junit.Assert.assertEquals
import org.junit.Test

class RechunkerTest {
    @Test fun anyBlockSizesBecomeExactWindowsInOrder() {
        val r = Rechunker(512)
        val out = mutableListOf<FloatArray>()
        var next = 0f
        // Blocks like the noise filter returns: frame multiples, sometimes empty.
        for (size in listOf(256, 0, 256, 768, 100, 1000, 300, 0)) {
            r.push(FloatArray(size) { next++ }) { out += it }
        }
        assertEquals(5, out.size)                  // 2680 samples -> 5 full windows
        assertEquals(2680 - 5 * 512, r.pending)    // 120 wait for more
        out.forEach { assertEquals(512, it.size) }
        val flat = out.flatMap { it.toList() }
        flat.forEachIndexed { i, v -> assertEquals(i.toFloat(), v, 0f) } // nothing lost or reordered
    }

    @Test fun emittedWindowsAreCopies() {
        val r = Rechunker(4)
        val out = mutableListOf<FloatArray>()
        r.push(floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f)) { out += it }
        assertEquals(listOf(1f, 2f, 3f, 4f), out[0].toList())
        assertEquals(listOf(5f, 6f, 7f, 8f), out[1].toList())
    }
}
