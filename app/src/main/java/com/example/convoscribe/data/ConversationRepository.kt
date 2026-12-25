package com.example.convoscribe.data

import java.io.File
import kotlinx.coroutines.flow.Flow

class ConversationRepository(private val dao: ConversationDao, private val filesDir: File) {
    fun observeAll(query: String = ""): Flow<List<Conversation>> = dao.observeAll(query)
    fun observe(id: Long): Flow<Conversation?> = dao.observe(id)
    suspend fun get(id: Long): Conversation? = dao.get(id)
    suspend fun findByAudioPath(path: String): Conversation? = dao.findByAudioPath(path)
    suspend fun insert(c: Conversation): Long = dao.insert(c)
    suspend fun update(c: Conversation) = dao.update(c)
    suspend fun nextQueued(): Conversation? = dao.nextQueued()
    suspend fun byStatus(s: Status): List<Conversation> = dao.byStatus(s)
    suspend fun setProgress(id: Long, status: Status, progress: Int) = dao.setProgress(id, status, progress)
    suspend fun setPhase(id: Long, label: String?, progress: Int) = dao.setPhase(id, label, progress)
    fun observeRequestedModels(): Flow<List<String>> = dao.observeRequestedModels()
    suspend fun failInterrupted(error: String): Int = dao.failInterrupted(error)

    /** Deletes the row and its audio file (a missing file is fine). */
    suspend fun delete(id: Long) {
        val c = dao.get(id)
        dao.delete(id)
        if (c != null) {
            val f = File(c.audioPath).let { if (it.isAbsolute) it else File(filesDir, c.audioPath) }
            runCatching { f.delete() }
        }
    }
}
