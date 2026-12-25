package com.example.convoscribe

import com.example.convoscribe.data.durationMsFromPcmBytes
import com.example.convoscribe.data.parseLegacyName
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StartupTest {
    @Test fun parsesLegacyName() {
        val expected = LocalDateTime.of(2026, 12, 24, 10, 30, 5).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(expected, parseLegacyName("rec_2026-12-24_10-30-05.pcm", ZoneOffset.UTC))
    }

    @Test fun rejectsOtherNames() {
        assertNull(parseLegacyName("notes.txt", ZoneOffset.UTC))
        assertNull(parseLegacyName("rec_garbage.pcm", ZoneOffset.UTC))
    }

    @Test fun durationFromBytes() {
        assertEquals(60_000L, durationMsFromPcmBytes(32_000L * 60))
    }
}
