package com.example.convoscribe.ui.detail

import com.example.convoscribe.data.Conversation
import com.example.convoscribe.data.summaryDataFromJson

data class TranscriptLine(val ms: Long, val text: String)

private val STAMP = Regex("""^\s*\[(\d+):(\d{2})(?::(\d{2}))?]\s*(.*)$""")

/**
 * Parses "[m:ss] text" and "[h:mm:ss] text" lines. A line without a stamp (or with an
 * unreadable one) belongs to the previous time (0 at the start). Blank lines are skipped.
 */
fun parseTranscript(t: String): List<TranscriptLine> {
    val out = ArrayList<TranscriptLine>()
    var last = 0L
    for (raw in t.lineSequence()) {
        if (raw.isBlank()) continue
        val m = STAMP.matchEntire(raw)
        if (m == null) {
            out += TranscriptLine(last, raw.trim())
            continue
        }
        val (a, b, c, text) = m.destructured
        last = if (c.isEmpty()) {
            (a.toLong() * 60 + b.toLong()) * 1000
        } else {
            (a.toLong() * 3600 + b.toLong() * 60 + c.toLong()) * 1000
        }
        out += TranscriptLine(last, text.trim())
    }
    return out
}

/** A row of the transcript list: a spoken line, or a bookmark marker. */
sealed interface TranscriptItem {
    data class Line(val line: TranscriptLine) : TranscriptItem
    data class Bookmark(val ms: Long) : TranscriptItem
}

/** Lines in order with each bookmark placed before the first line that starts after it. */
fun transcriptItems(lines: List<TranscriptLine>, bookmarksMs: List<Long>): List<TranscriptItem> {
    val marks = bookmarksMs.sorted()
    val out = ArrayList<TranscriptItem>(lines.size + marks.size)
    var next = 0
    for (line in lines) {
        while (next < marks.size && marks[next] < line.ms) out += TranscriptItem.Bookmark(marks[next++])
        out += TranscriptItem.Line(line)
    }
    while (next < marks.size) out += TranscriptItem.Bookmark(marks[next++])
    return out
}

fun formatMs(ms: Long): String {
    val total = ms.coerceAtLeast(0L) / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** The plain-text version of a conversation for the share sheet; empty sections are left out. */
fun shareText(c: Conversation): String = buildString {
    append(c.title)
    val data = c.summaryJson?.let(::summaryDataFromJson)
    if (data != null) {
        if (data.summary.isNotBlank()) append("\n\n").append(data.summary.trim())
        if (data.actionItems.isNotEmpty()) {
            append("\n\nAction items:")
            data.actionItems.forEach { append("\n- [").append(if (it.done) "x" else " ").append("] ").append(it.text) }
        }
        if (data.keyPoints.isNotEmpty()) {
            append("\n\nKey points:")
            data.keyPoints.forEach { append("\n- ").append(it) }
        }
    }
    val transcript = c.transcript?.trim().orEmpty()
    if (transcript.isNotEmpty()) append("\n\nTranscript:\n").append(transcript)
}

/** Share text is cut to this many characters; the system share sheet fails on very large extras. */
const val MAX_SHARE_CHARS = 100_000

private const val SHORTENED_NOTE = "… (transcript shortened)"

/** [text] unchanged when short enough, else its first [MAX_SHARE_CHARS] characters and a final note. */
fun limitShareText(text: String): String =
    if (text.length <= MAX_SHARE_CHARS) text else text.take(MAX_SHARE_CHARS) + "\n" + SHORTENED_NOTE
