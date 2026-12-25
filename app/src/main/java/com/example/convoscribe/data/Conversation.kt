package com.example.convoscribe.data

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class Status { RECORDING, QUEUED, TRANSCRIBING, SUMMARIZING, DONE, FAILED }

@Entity("conversations")
data class Conversation(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val titleEdited: Boolean = false,
    val createdAt: Long,
    val durationMs: Long = 0,
    val audioPath: String,
    val status: Status,
    val progress: Int = 0,
    val wantSummary: Boolean,
    val transcript: String? = null,
    val summaryJson: String? = null,
    val summarySource: String? = null,
    val modelUsed: String? = null,
    val bookmarksMs: List<Long> = emptyList(),
    val error: String? = null,
    /** Re-transcription asked for: the queue transcribes again; the old transcript stays until it succeeds. */
    val pendingRetranscribe: Boolean = false,
    /** [com.example.convoscribe.transcribe.WhisperModel] id for the next run only (cleared when it ends); null = Settings model. */
    val requestedModel: String? = null,
    /** Shown instead of the usual status text while the queue waits on something else (e.g. "Downloading speech model 37%"). */
    val phaseLabel: String? = null,
)
