package com.example.convoscribe.data

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

sealed interface ListRow {
    data class Header(val label: String) : ListRow
    data class Item(val c: Conversation) : ListRow
}

fun groupByDay(items: List<Conversation>, now: Long, zone: ZoneId): List<ListRow> {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val rows = mutableListOf<ListRow>()
    var last: String? = null
    for (c in items) {
        val d = Instant.ofEpochMilli(c.createdAt).atZone(zone).toLocalDate()
        val label = when {
            d == today -> "Today"
            d == today.minusDays(1) -> "Yesterday"
            else -> {
                val pattern = if (d.year == today.year) "EEE, d MMM" else "EEE, d MMM, yyyy"
                DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(d)
            }
        }
        if (label != last) { rows += ListRow.Header(label); last = label }
        rows += ListRow.Item(c)
    }
    return rows
}
