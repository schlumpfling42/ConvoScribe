package com.example.convoscribe.data

import com.example.convoscribe.summary.Summary
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ActionItem(val text: String, val done: Boolean = false)

@Serializable
data class SummaryData(
    val summary: String,
    val actionItems: List<ActionItem>,
    val keyPoints: List<String>,
)

private val json = Json { ignoreUnknownKeys = true }

fun SummaryData.toJson(): String = json.encodeToString(this)

fun summaryDataFromJson(s: String): SummaryData? =
    runCatching { json.decodeFromString<SummaryData>(s) }.getOrNull()

fun Summary.toData(): SummaryData =
    SummaryData(summary, actionItems.map { ActionItem(it) }, keyPoints)
