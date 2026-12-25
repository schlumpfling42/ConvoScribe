package com.example.convoscribe.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {
    @Query(
        "SELECT * FROM conversations WHERE title LIKE '%' || :query || '%' " +
            "OR IFNULL(summaryJson, '') LIKE '%' || :query || '%' " +
            "OR IFNULL(transcript, '') LIKE '%' || :query || '%' ORDER BY createdAt DESC"
    )
    fun observeAll(query: String): Flow<List<Conversation>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    fun observe(id: Long): Flow<Conversation?>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun get(id: Long): Conversation?

    @Query("SELECT * FROM conversations WHERE audioPath = :path LIMIT 1")
    suspend fun findByAudioPath(path: String): Conversation?

    @Insert suspend fun insert(c: Conversation): Long

    @Update suspend fun update(c: Conversation)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM conversations WHERE status = 'QUEUED' ORDER BY createdAt ASC LIMIT 1")
    suspend fun nextQueued(): Conversation?

    @Query("SELECT * FROM conversations WHERE status = :s")
    suspend fun byStatus(s: Status): List<Conversation>

    @Query("UPDATE conversations SET status = :status, progress = :progress, phaseLabel = NULL WHERE id = :id")
    suspend fun setProgress(id: Long, status: Status, progress: Int)

    /** Sets (or clears) the "Downloading…" text and progress of a row that is being transcribed; conditional on its status. */
    @Query("UPDATE conversations SET phaseLabel = :label, progress = :progress WHERE id = :id AND status = 'TRANSCRIBING'")
    suspend fun setPhase(id: Long, label: String?, progress: Int)

    /** Models that queued or running rows have asked for (re-transcription with a chosen model). */
    @Query(
        "SELECT DISTINCT requestedModel FROM conversations " +
            "WHERE requestedModel IS NOT NULL AND status IN ('QUEUED', 'TRANSCRIBING')"
    )
    fun observeRequestedModels(): Flow<List<String>>

    /**
     * Rows left mid-processing (app killed) become FAILED; conditional, so it can't overwrite a finished row.
     * A pending re-transcription and its model are kept, so "Try again" transcribes again.
     */
    @Query(
        "UPDATE conversations SET status = 'FAILED', progress = 0, phaseLabel = NULL, error = :error " +
            "WHERE status IN ('TRANSCRIBING', 'SUMMARIZING')"
    )
    suspend fun failInterrupted(error: String): Int
}
