package com.example.convoscribe.summary

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Uses the AI server when one is set up, otherwise (or when it fails) the
 * offline summarizer, and always says which one produced the result and why.
 */
class SummaryRouter(
    private val remote: SummaryEngine?,          // null = no server configured
    private val offline: SummaryEngine = ExtractiveEngine(),
) : SummaryEngine {

    override suspend fun summarize(transcript: String, onProgress: (String) -> Unit): Summary {
        if (remote == null) {
            return offline.summarize(transcript, onProgress)
                .copy(source = "${ExtractiveEngine.SOURCE} (no AI server set up in Settings)")
        }
        return try {
            remote.summarize(transcript, onProgress)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive() // cancelled: don't fall back
            offline.summarize(transcript, onProgress).copy(
                source = "${ExtractiveEngine.SOURCE}: the AI server failed (${e.message ?: e.javaClass.simpleName})"
            )
        }
    }
}
