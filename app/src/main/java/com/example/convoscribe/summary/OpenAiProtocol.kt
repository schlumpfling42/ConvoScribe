package com.example.convoscribe.summary

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Pure request building / response parsing for OpenAI-compatible chat APIs (unit-tested). */
object OpenAiProtocol {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun chatRequest(model: String, system: String, user: String, jsonMode: Boolean): String =
        buildJsonObject {
            put("model", model)
            put("temperature", 0.2)
            putJsonArray("messages") {
                addJsonObject { put("role", "system"); put("content", system) }
                addJsonObject { put("role", "user"); put("content", user) }
            }
            if (jsonMode) putJsonObject("response_format") { put("type", "json_object") }
        }.toString()

    /** Extracts choices[0].message.content from a chat completion response. */
    fun parseContent(responseBody: String): String {
        val root = json.parseToJsonElement(responseBody).jsonObject
        root["error"]?.let { err ->
            val msg = (err as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: err.toString()
            throw IllegalStateException("Server error: $msg")
        }
        val choices = root["choices"]?.jsonArray
        if (choices.isNullOrEmpty()) throw IllegalStateException("Server returned no choices")
        return choices[0].jsonObject["message"]?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("Server returned an empty message")
    }

    /**
     * Parses the model's answer into a [Summary]. Tolerates ```json fences and
     * text around the JSON. Returns null if no JSON object can be found.
     */
    fun parseSummary(content: String): Summary? {
        val obj = extractJsonObject(content) ?: return null
        val summary = obj["summary"]?.let(::asText).orEmpty()
        val actions = asList(obj["action_items"] ?: obj["actionItems"])
        val points = asList(obj["key_points"] ?: obj["keyPoints"])
        if (summary.isBlank() && actions.isEmpty() && points.isEmpty()) return null
        val title = obj["title"]?.let(::asText)?.trim()?.trim('"')?.takeIf { it.isNotBlank() }
        return Summary(summary.trim(), actions, points, title = title)
    }

    fun extractJsonObject(content: String): JsonObject? {
        val start = content.indexOf('{')
        val end = content.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { json.parseToJsonElement(content.substring(start, end + 1)).jsonObject }.getOrNull()
    }

    /** Model ids from a GET /models response. */
    fun parseModelIds(responseBody: String): List<String> = runCatching {
        json.parseToJsonElement(responseBody).jsonObject["data"]?.jsonArray
            ?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }
    }.getOrNull().orEmpty()

    private fun asText(e: JsonElement): String = when (e) {
        is JsonPrimitive -> e.contentOrNull.orEmpty()
        is JsonArray -> e.joinToString(" ") { asText(it) }
        is JsonObject -> e.values.joinToString(" ") { asText(it) }
    }

    private fun asList(e: JsonElement?): List<String> = when (e) {
        null -> emptyList()
        is JsonArray -> e.map { asText(it).trim() }.filter { it.isNotEmpty() }
        else -> asText(e).lines().map { it.trim().removePrefix("-").trim() }.filter { it.isNotEmpty() }
    }
}
