package com.example.convoscribe.summary

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

class HttpStatusException(val code: Int, message: String) : IOException(message)

/**
 * Summarizes via any OpenAI-compatible server: OpenAI, Ollama, LM Studio,
 * llama.cpp server, vLLM, OpenRouter, … (anything with POST {baseUrl}/chat/completions).
 */
class OpenAiCompatEngine(
    baseUrl: String,            // e.g. https://api.openai.com/v1 or http://192.168.1.20:11434/v1
    private val apiKey: String?,
    private val model: String,
    private val client: OkHttpClient = defaultClient,
) : SummaryEngine {

    private val baseUrl = baseUrl.trim().trimEnd('/')

    override suspend fun summarize(transcript: String, onProgress: (String) -> Unit): Summary =
        withContext(Dispatchers.IO) {
            val chunks = TextChunker.chunk(transcript, MAX_CHARS_PER_REQUEST)
            val result = if (chunks.size == 1) {
                onProgress("Summarizing with $model…")
                ask(SYSTEM_FULL, chunks[0])
            } else {
                // Map-reduce: summarize each part, then merge the part summaries.
                val parts = chunks.mapIndexed { i, chunk ->
                    onProgress("Summarizing part ${i + 1} of ${chunks.size} with $model…")
                    ask(SYSTEM_PART, chunk)
                }
                onProgress("Merging ${parts.size} part summaries…")
                ask(SYSTEM_MERGE, parts.mapIndexed { i, p -> describe(i + 1, p) }.joinToString("\n\n"))
            }
            result.copy(source = "AI: $model")
        }

    /** GET {baseUrl}/models — returns a human-readable result. */
    suspend fun testConnection(): String = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("$baseUrl/models").get().auth().build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when {
                    resp.code == 401 || resp.code == 403 -> "✗ The server refused the API key (HTTP ${resp.code})."
                    resp.code == 404 -> "✗ Nothing at $baseUrl/models (HTTP 404). Does the URL need to end in /v1?"
                    !resp.isSuccessful -> "✗ HTTP ${resp.code}: ${body.take(200)}"
                    else -> {
                        val ids = OpenAiProtocol.parseModelIds(body)
                        when {
                            ids.isEmpty() -> "✓ Connected (the server didn't list its models)."
                            model in ids -> "✓ Connected, and model \"$model\" is available."
                            else -> "⚠ Connected, but \"$model\" isn't listed. Available: " +
                                ids.take(10).joinToString(", ")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            "✗ Couldn't reach the server: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private suspend fun ask(system: String, user: String): Summary {
        val content = try {
            post(OpenAiProtocol.chatRequest(model, system, user, jsonMode = true))
        } catch (e: HttpStatusException) {
            // Some servers reject response_format; retry once without it.
            if (e.code == 400 || e.code == 422) post(OpenAiProtocol.chatRequest(model, system, user, jsonMode = false))
            else throw e
        }
        return OpenAiProtocol.parseSummary(content)
            ?: Summary(summary = content.trim(), actionItems = emptyList(), keyPoints = emptyList())
    }

    /** Cancelling the coroutine cancels the HTTP call at once (no waiting for a slow server). */
    private suspend fun post(body: String): String {
        val req = Request.Builder()
            .url("$baseUrl/chat/completions")
            .post(body.toRequestBody("application/json".toMediaType()))
            .auth()
            .build()
        val call = client.newCall(req)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use { resp ->
                            val text = resp.body?.string().orEmpty()
                            if (!resp.isSuccessful) throw HttpStatusException(resp.code, "HTTP ${resp.code}: ${text.take(300)}")
                            OpenAiProtocol.parseContent(text)
                        }
                    }
                    cont.resumeWith(result) // ignored if already cancelled
                }
            })
        }
    }

    private fun Request.Builder.auth(): Request.Builder = apply {
        if (!apiKey.isNullOrBlank()) header("Authorization", "Bearer $apiKey")
    }

    private fun describe(n: Int, p: Summary) = buildString {
        appendLine("Part $n summary: ${p.summary}")
        if (p.actionItems.isNotEmpty()) appendLine("Part $n action items:\n" + p.actionItems.joinToString("\n") { "- $it" })
        if (p.keyPoints.isNotEmpty()) appendLine("Part $n key points:\n" + p.keyPoints.joinToString("\n") { "- $it" })
    }

    companion object {
        /** ~2,500 tokens: fits local models running with a 4k context window. */
        const val MAX_CHARS_PER_REQUEST = 10_000

        private const val FORMAT =
            "Reply with only a JSON object of the form " +
                "{\"title\": string, \"summary\": string, \"action_items\": [string], \"key_points\": [string]}. " +
                "The title names the topic of the conversation in at most 6 words. " +
                "Use empty arrays when there are none. Write in the language of the transcript."

        private const val SYSTEM_FULL =
            "You summarize conversation transcripts produced by automatic speech recognition, " +
                "so expect some misheard words. Lines start with [m:ss] timestamps. " +
                "Write a concise summary (one short paragraph), the concrete action items " +
                "(who does what, if stated), and the key points. $FORMAT"

        private const val SYSTEM_PART =
            "You summarize one part of a longer conversation transcript produced by automatic " +
                "speech recognition. Lines start with [m:ss] timestamps. Capture what was said, " +
                "decided and assigned in this part. $FORMAT"

        private const val SYSTEM_MERGE =
            "You are given summaries of consecutive parts of one conversation. Merge them into a " +
                "single coherent summary. Combine and de-duplicate action items and key points. $FORMAT"

        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.MINUTES)   // local models can be slow to answer
                .writeTimeout(60, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.MINUTES)
                .build()
        }
    }
}
