package com.example.convoscribe.data

import android.content.Context
import androidx.room.Room

object AppGraph {
    @Volatile private var repo: ConversationRepository? = null

    fun repo(context: Context): ConversationRepository =
        repo ?: synchronized(this) {
            repo ?: run {
                val app = context.applicationContext
                val db = Room.databaseBuilder(app, AppDatabase::class.java, "convoscribe.db").build()
                ConversationRepository(db.conversationDao(), app.filesDir).also { repo = it }
            }
        }
}
