package com.example.convoscribe.summary

/** Splits a transcript into pieces of at most [maxChars], preferring line and sentence breaks. */
object TextChunker {

    private val SENTENCE_END = Regex("""(?<=[.!?])\s+""")

    fun chunk(text: String, maxChars: Int): List<String> {
        require(maxChars > 0)
        if (text.length <= maxChars) return listOf(text)

        val units = text.lines()
            .filter { it.isNotBlank() }
            .flatMap { line -> if (line.length <= maxChars) listOf(line) else splitLong(line, maxChars) }

        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        for (unit in units) {
            if (current.isNotEmpty() && current.length + 1 + unit.length > maxChars) {
                chunks += current.toString()
                current.clear()
            }
            if (current.isNotEmpty()) current.append('\n')
            current.append(unit)
        }
        if (current.isNotEmpty()) chunks += current.toString()
        return chunks
    }

    private fun splitLong(line: String, maxChars: Int): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        for (sentence in line.split(SENTENCE_END)) {
            if (sentence.length > maxChars) {
                if (current.isNotEmpty()) { out += current.toString(); current.clear() }
                out += sentence.chunked(maxChars)
                continue
            }
            if (current.isNotEmpty() && current.length + 1 + sentence.length > maxChars) {
                out += current.toString()
                current.clear()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(sentence)
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }
}
