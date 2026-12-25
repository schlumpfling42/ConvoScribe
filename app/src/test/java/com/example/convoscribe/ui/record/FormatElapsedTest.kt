package com.example.convoscribe.ui.record

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatElapsedTest {
    @Test fun zero() = assertEquals("0:00", formatElapsed(0))
    @Test fun oneMinuteOneSecond() = assertEquals("1:01", formatElapsed(61_000))
    @Test fun justUnderHour() = assertEquals("59:59", formatElapsed(3_599_999))
    @Test fun oneHour() = assertEquals("1:00:00", formatElapsed(3_600_000))
    @Test fun hourMinSec() = assertEquals("1:02:05", formatElapsed(3_725_000))
    @Test fun negativeClamps() = assertEquals("0:00", formatElapsed(-5))
}
