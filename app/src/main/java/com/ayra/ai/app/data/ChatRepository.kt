package com.ayra.ai.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Single Source of Truth repository managing Room chat sessions and scoped message history.
 * Guarantees active session selection and metadata synchronization across app restarts.
 */
class ChatRepository(
    private val context: Context,
    private val chatDao: ChatDao,
    private val sessionDao: ChatSessionDao
) {
    private val sessionInitMutex = Mutex()
    private val writeMutex = Mutex()

    fun observeSessions(): Flow<List<ChatSession>> = sessionDao.getAllSessions()

    fun observeMessages(sessionId: Long): Flow<List<ChatMessage>> =
        chatDao.getMessagesForSession(sessionId)

    fun observeSession(sessionId: Long): Flow<ChatSession?> =
        sessionDao.observeSessionById(sessionId)

    suspend fun getRecentMessages(sessionId: Long, limit: Int = 15): List<ChatMessage> =
        chatDao.getRecentMessagesForSession(sessionId, limit)

    suspend fun ensureActiveSession(): ChatSession = withContext(Dispatchers.IO) {
        sessionInitMutex.withLock {
            val preferredId = AyraPreferences.getLastActiveSessionId(context)
            val existingPreferred = sessionDao.getSessionById(preferredId)
            if (existingPreferred != null) {
                return@withLock existingPreferred
            }
            val mostRecent = sessionDao.getMostRecentSession()
            if (mostRecent != null) {
                AyraPreferences.setLastActiveSessionId(context, mostRecent.id)
                return@withLock mostRecent
            }
            return@withLock createNewSession(
                title = "Ayra Main Chat",
                personaMode = AyraPreferences.getSavedPersona(context),
                modelTier = AyraPreferences.getSavedModelTier(context)
            )
        }
    }

    suspend fun createNewSession(
        title: String = "New Conversation",
        personaMode: String = AyraPreferences.getSavedPersona(context),
        modelTier: String = AyraPreferences.getSavedModelTier(context),
        projectId: Long? = null,
        assistantId: Long? = null
    ): ChatSession = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val insertedId = sessionDao.insertSession(
            ChatSession(
                title = title.ifBlank { "New Conversation" }.take(80),
                personaMode = personaMode,
                modelTier = modelTier,
                createdAt = now,
                updatedAt = now,
                messageCount = 0,
                lastMessagePreview = "",
                projectId = projectId,
                assistantId = assistantId
            )
        )
        AyraPreferences.setLastActiveSessionId(context, insertedId)
        sessionDao.getSessionById(insertedId) ?: ChatSession(
            id = insertedId,
            title = title,
            personaMode = personaMode,
            modelTier = modelTier,
            createdAt = now,
            updatedAt = now,
            projectId = projectId,
            assistantId = assistantId
        )
    }

    suspend fun switchSession(sessionId: Long): ChatSession? {
        val target = sessionDao.getSessionById(sessionId) ?: return null
        AyraPreferences.setLastActiveSessionId(context, target.id)
        return target
    }

    suspend fun appendMessage(sessionId: Long, message: ChatMessage): Long = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val existingSession = sessionDao.getSessionById(sessionId)
            val effectiveSessionId = existingSession?.id ?: ensureActiveSession().id
            val scopedMessage = message.copy(sessionId = effectiveSessionId)
            val preview = message.content
                .replace('\n', ' ')
                .trim()
                .take(110)

            val sessionBefore = existingSession ?: sessionDao.getSessionById(effectiveSessionId)
            val autoTitle = if (
                sessionBefore != null &&
                message.role == "user" &&
                sessionBefore.messageCount == 0 &&
                (sessionBefore.title == "New Conversation" ||
                    sessionBefore.title == "Ghost Main Chat" ||
                    sessionBefore.title == "Ayra Main Chat")
            ) {
                deriveSessionTitle(message.content)
            } else {
                null
            }

            chatDao.insertMessageAndRefreshSession(
                message = scopedMessage,
                preview = preview,
                autoTitle = autoTitle,
                updatedAt = message.timestamp
            )
        }
    }

    suspend fun clearSession(sessionId: Long) = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            chatDao.clearSessionMessagesAndRefresh(sessionId, System.currentTimeMillis())
        }
    }

    suspend fun deleteMessage(sessionId: Long, messageId: Long) = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            chatDao.deleteMessageAndRefreshSession(
                sessionId = sessionId,
                messageId = messageId,
                updatedAt = System.currentTimeMillis()
            )
        }
    }

    suspend fun deleteSession(sessionId: Long): ChatSession = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            sessionDao.deleteSessionById(sessionId)
            val fallback = sessionDao.getMostRecentSession()
                ?: createNewSession(
                    title = "Ayra Main Chat",
                    personaMode = AyraPreferences.getSavedPersona(context),
                    modelTier = AyraPreferences.getSavedModelTier(context)
                )
            AyraPreferences.setLastActiveSessionId(context, fallback.id)
            fallback
        }
    }

    suspend fun renameSession(sessionId: Long, newTitle: String) {
        val clean = newTitle.trim().take(80)
        if (clean.isNotEmpty()) {
            sessionDao.renameSession(sessionId, clean, System.currentTimeMillis())
        }
    }

    suspend fun togglePinSession(sessionId: Long) {
        val current = sessionDao.getSessionById(sessionId) ?: return
        sessionDao.setPinned(sessionId, !current.isPinned)
    }

    suspend fun searchSessions(query: String): List<ChatSession> {
        val trimmed = query.trim()
        return if (trimmed.isEmpty()) sessionDao.getAllSessionsOnce()
        else sessionDao.searchSessions(trimmed)
    }

    companion object {
        fun deriveSessionTitle(prompt: String): String {
            val cleaned = prompt
                .replace(Regex("📄 \\[[^\\]]+\\]\\s*"), "")
                .replace('\n', ' ')
                .trim()
            if (cleaned.isBlank()) return "New Conversation"
            return if (cleaned.length <= 44) cleaned else cleaned.take(41).trimEnd() + "..."
        }
    }
}
