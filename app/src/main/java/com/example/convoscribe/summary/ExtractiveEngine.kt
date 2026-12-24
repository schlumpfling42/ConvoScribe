package com.example.convoscribe.summary

import kotlin.math.sqrt

/**
 * Offline fallback with no ML model: picks the sentences that share the most
 * frequent content words with the rest of the conversation. Rough, but it
 * always works, with zero network.
 */
class ExtractiveEngine(private val maxSentences: Int = 6) : SummaryEngine {

    override suspend fun summarize(transcript: String, onProgress: (String) -> Unit): Summary =
        summarizeText(transcript)

    fun summarizeText(transcript: String): Summary {
        val text = transcript.lines()
            .joinToString(" ") { it.replace(TIMESTAMP, "").trim() }
            .replace(Regex("\\s+"), " ")
            .trim()
        val sentences = SENTENCE_END.split(text)
            .map { it.trim() }
            .filter { it.split(' ').size >= 4 }

        if (sentences.isEmpty()) {
            return Summary(text, emptyList(), emptyList(), SOURCE)
        }

        val tokenized = sentences.map(::contentWords)
        val docFreq = HashMap<String, Int>()
        tokenized.forEach { words -> words.toSet().forEach { docFreq[it] = (docFreq[it] ?: 0) + 1 } }

        val scores = tokenized.map { words ->
            if (words.isEmpty()) 0.0
            else words.sumOf { (docFreq[it] ?: 0).toDouble() } / sqrt(words.size.toDouble())
        }

        val chosen = sentences.indices
            .sortedByDescending { scores[it] }
            .take(maxSentences)
            .sorted()                         // keep conversation order
            .map { sentences[it] }

        return Summary(
            summary = chosen.joinToString(" "),
            actionItems = sentences.filter { ACTION.containsMatchIn(it.lowercase()) }.distinct().take(8),
            keyPoints = chosen.take(4),
            source = SOURCE,
        )
    }

    private fun contentWords(sentence: String): List<String> =
        sentence.lowercase().split(Regex("[^\\p{L}\\p{N}']+"))
            .filter { it.length > 2 && it !in STOPWORDS }

    companion object {
        const val SOURCE = "Offline summary"

        private val TIMESTAMP = Regex("""^\[\d+(:\d{2}){1,2}]\s*""")
        private val SENTENCE_END = Regex("""(?<=[.!?])\s+""")
        private val ACTION = Regex(
            """\b(i'll|we'll|you'll|will|should|need to|needs to|have to|has to|must|let's|todo|to-do|""" +
                """action item|follow up|deadline|by (monday|tuesday|wednesday|thursday|friday|tomorrow|next week))\b"""
        )
        private val STOPWORDS = setOf(
            "the", "and", "for", "are", "but", "not", "you", "all", "any", "can", "had", "her", "was",
            "one", "our", "out", "has", "have", "him", "his", "how", "its", "may", "who", "did", "get",
            "got", "let", "say", "she", "too", "use", "that", "this", "with", "they", "them", "then",
            "than", "there", "their", "what", "when", "where", "which", "will", "would", "could",
            "should", "from", "into", "about", "just", "like", "know", "yeah", "okay", "really",
            "think", "going", "gonna", "want", "were", "been", "being", "some", "also", "very",
            "because", "only", "well", "right", "here", "does", "doesn't", "don't", "it's", "i'm",
            "that's", "we're", "you're", "they're", "mean", "kind", "sort", "thing", "things",
        )
    }
}
