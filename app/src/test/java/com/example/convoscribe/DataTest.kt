package com.example.convoscribe

import com.example.convoscribe.data.ActionItem
import com.example.convoscribe.data.Conversation
import com.example.convoscribe.data.ListRow
import com.example.convoscribe.data.Status
import com.example.convoscribe.data.SummaryData
import com.example.convoscribe.data.chooseTitle
import com.example.convoscribe.data.fallbackTitle
import com.example.convoscribe.data.groupByDay
import com.example.convoscribe.data.summaryDataFromJson
import com.example.convoscribe.data.toJson
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class DataTest {
    @Test fun `summary json round trip keeps done flags`() {
        val s = SummaryData("s", listOf(ActionItem("a", true)), listOf("k"))
        assertEquals(s, summaryDataFromJson(s.toJson()))
    }

    @Test fun `fallback title format`() {
        val t = java.time.LocalDateTime.of(2026, 12, 24, 10, 30).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals("Conversation, 24 Dec 10:30", fallbackTitle(t, ZoneOffset.UTC))
    }

    @Test fun `user title survives suggestions`() {
        assertEquals("My call", chooseTitle("My call", true, "Budget review"))
        assertEquals("Budget review", chooseTitle("Conversation, 24 Dec 10:30", false, "Budget review"))
        assertEquals("X", chooseTitle("X", false, null))
        assertEquals("X", chooseTitle("X", false, "   "))
    }

    private fun conv(at: Long) = Conversation(
        title = "t", createdAt = at, audioPath = "p", status = Status.DONE, wantSummary = false,
    )

    @Test fun `groups by day`() {
        val zone = ZoneId.of("UTC")
        val now = java.time.LocalDateTime.of(2026, 12, 24, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val day = 86_400_000L
        val items = listOf(conv(now), conv(now - day), conv(now - 3 * day))
        val rows = groupByDay(items, now, zone)
        val label = DateTimeFormatter.ofPattern("EEE, d MMM", Locale.getDefault())
            .format(Instant.ofEpochMilli(now - 3 * day).atZone(zone))
        assertEquals(
            listOf(
                ListRow.Header("Today"), ListRow.Item(items[0]),
                ListRow.Header("Yesterday"), ListRow.Item(items[1]),
                ListRow.Header(label), ListRow.Item(items[2]),
            ),
            rows,
        )
    }
}
