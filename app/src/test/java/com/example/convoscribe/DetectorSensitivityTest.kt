package com.example.convoscribe

import com.example.convoscribe.transcribe.DetectorSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectorSensitivityTest {
    @Test fun defaultIsVeryHigh() {
        assertEquals(DetectorSensitivity.VERY_HIGH, DetectorSensitivity.DEFAULT)
        assertEquals(DetectorSensitivity.DEFAULT, DetectorSensitivity.fromId(null))
        assertEquals(DetectorSensitivity.DEFAULT, DetectorSensitivity.fromId("nonsense"))
        assertEquals(DetectorSensitivity.EVERYTHING, DetectorSensitivity.fromId("everything"))
    }

    @Test fun eachLevelIsMoreSensitiveThanTheLast() {
        val t = DetectorSensitivity.entries.map { it.threshold }
        assertTrue(t.zipWithNext().all { (a, b) -> b < a })
        assertEquals(0.35f, DetectorSensitivity.STANDARD.threshold)
        assertEquals(0f, DetectorSensitivity.entries.last().threshold)
    }

    @Test fun detectorThresholdsAreOnesTheLibraryAccepts() {
        DetectorSensitivity.entries.filter { it.usesDetector }
            .forEach { assertTrue(it.label, it.threshold >= DetectorSensitivity.MIN_DETECTOR_THRESHOLD) }
        assertTrue(!DetectorSensitivity.EVERYTHING.usesDetector)
    }

    @Test fun idsAreUnique() {
        assertEquals(DetectorSensitivity.entries.size, DetectorSensitivity.entries.map { it.id }.toSet().size)
    }
}
