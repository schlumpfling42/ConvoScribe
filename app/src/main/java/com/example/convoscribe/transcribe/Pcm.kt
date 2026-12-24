package com.example.convoscribe.transcribe

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream

/** Helpers for raw 16-bit little-endian mono PCM, the format RecordingService writes. */
object Pcm {

    /** Converts [length] bytes of PCM into floats in [-1, 1), written into [out] from index 0. */
    fun toFloats(bytes: ByteArray, length: Int, out: FloatArray): Int {
        val samples = length / 2
        for (i in 0 until samples) {
            val lo = bytes[2 * i].toInt() and 0xFF
            val hi = bytes[2 * i + 1].toInt() // sign-extended
            out[i] = ((hi shl 8) or lo) / 32768f
        }
        return samples
    }

    /**
     * Streams [file] in windows of exactly [windowSamples] samples; the final
     * window is zero-padded. Never loads the whole recording into memory.
     */
    fun forEachWindow(file: File, windowSamples: Int, block: (FloatArray) -> Unit) {
        val bytes = ByteArray(windowSamples * 2)
        BufferedInputStream(FileInputStream(file), 1 shl 16).use { input ->
            while (true) {
                var filled = 0
                while (filled < bytes.size) {
                    val n = input.read(bytes, filled, bytes.size - filled)
                    if (n < 0) break
                    filled += n
                }
                if (filled < 2) break
                val window = FloatArray(windowSamples) // zero-filled
                toFloats(bytes, filled, window)
                block(window)
                if (filled < bytes.size) break
            }
        }
    }

    fun sampleCount(file: File): Long = file.length() / 2

    /** Formats a sample offset as m:ss or h:mm:ss. */
    fun formatTime(sampleOffset: Long, sampleRate: Int): String {
        val total = sampleOffset / sampleRate
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
