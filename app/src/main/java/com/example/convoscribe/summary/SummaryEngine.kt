package com.example.convoscribe.summary

data class Summary(
    val summary: String,
    val actionItems: List<String>,
    val keyPoints: List<String>,
    /** Where the summary came from, shown to the user, e.g. "AI: llama3.1" or "Offline summary". */
    val source: String = "",
)

interface SummaryEngine {
    suspend fun summarize(transcript: String, onProgress: (String) -> Unit = {}): Summary
}
