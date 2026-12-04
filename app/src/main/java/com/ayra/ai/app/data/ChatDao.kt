package com.ayra.ai.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_messages ORDER BY timestamp ASC")
    fun getAllMessages(): Flow<List<ChatMessage>>

    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId ORDER BY timestamp ASC, id ASC")
    fun getMessagesForSession(sessionId: Long): Flow<List<ChatMessage>>

    @Query("SELECT * FROM (SELECT * FROM chat_messages ORDER BY timestamp DESC LIMIT :limit) ORDER BY timestamp ASC")
    suspend fun getRecentMessages(limit: Int = 20): List<ChatMessage>

    @Query("SELECT * FROM (SELECT * FROM chat_messages WHERE sessionId = :sessionId ORDER BY timestamp DESC, id DESC LIMIT :limit) ORDER BY timestamp ASC, id ASC")
    suspend fun getRecentMessagesForSession(sessionId: Long, limit: Int = 20): List<ChatMessage>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: ChatMessage): Long

    @Query("DELETE FROM chat_messages")
    suspend fun clearAllMessages()

    @Query("DELETE FROM chat_messages WHERE sessionId = :sessionId")
    suspend fun clearSessionMessages(sessionId: Long)

    @Query("DELETE FROM chat_messages WHERE id = :id")
    suspend fun deleteMessageById(id: Long)

    @Query("UPDATE chat_sessions SET title = :title, updatedAt = :updatedAt WHERE id = :sessionId")
    suspend fun renameSessionInChatDao(sessionId: Long, title: String, updatedAt: Long)

    @Query(
        "UPDATE chat_sessions SET updatedAt = :updatedAt, " +
            "lastMessagePreview = :preview, " +
            "messageCount = (SELECT COUNT(*) FROM chat_messages WHERE sessionId = :sessionId) " +
            "WHERE id = :sessionId"
    )
    suspend fun refreshSessionActivityInChatDao(sessionId: Long, preview: String, updatedAt: Long)

    @Transaction
    suspend fun insertMessageAndRefreshSession(
        message: ChatMessage,
        preview: String,
        autoTitle: String?,
        updatedAt: Long
    ): Long {
        val insertedId = insertMessage(message)
        if (!autoTitle.isNullOrBlank()) {
            renameSessionInChatDao(message.sessionId, autoTitle, updatedAt)
        }
        refreshSessionActivityInChatDao(message.sessionId, preview, updatedAt)
        return insertedId
    }

    @Transaction
    suspend fun deleteMessageAndRefreshSession(
        sessionId: Long,
        messageId: Long,
        updatedAt: Long
    ) {
        deleteMessageById(messageId)
        val latest = getRecentMessagesForSession(sessionId, limit = 1).lastOrNull()
        val preview = latest?.content
            ?.replace('\n', ' ')
            ?.trim()
            ?.take(110)
            .orEmpty()
        refreshSessionActivityInChatDao(sessionId, preview, updatedAt)
    }

    @Transaction
    suspend fun clearSessionMessagesAndRefresh(sessionId: Long, updatedAt: Long) {
        clearSessionMessages(sessionId)
        refreshSessionActivityInChatDao(sessionId, "", updatedAt)
    }

    @Query("SELECT * FROM chat_messages WHERE content LIKE '%' || :query || '%' ORDER BY timestamp DESC")
    suspend fun searchMessages(query: String): List<ChatMessage>

    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId AND content LIKE '%' || :query || '%' ORDER BY timestamp DESC")
    suspend fun searchMessagesInSession(sessionId: Long, query: String): List<ChatMessage>

    @Query("SELECT COUNT(*) FROM chat_messages WHERE sessionId = :sessionId")
    suspend fun countMessagesForSession(sessionId: Long): Int

    @Query("SELECT COUNT(*) FROM chat_messages")
    suspend fun getTotalMessageCount(): Int
}
