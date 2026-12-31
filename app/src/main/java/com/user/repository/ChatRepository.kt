package com.user.repository

import com.user.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * Single source of truth for all chat data.
 */
class ChatRepository(
    private val chatDao: ChatDao
) {
    // ── Chat Messages ─────────────────────────────────────────
    fun getMessages(sessionId: String): Flow<List<ChatMessage>> =
        chatDao.getMessagesBySession(sessionId)

    suspend fun insertMessage(message: ChatMessage): Long =
        withContext(Dispatchers.IO) {
            val insertedId = chatDao.insertMessage(message)
            chatDao.updateSessionTime(message.sessionId, message.timestamp)
            if (message.isUser) {
                buildSessionTitle(message.message)?.let { title ->
                    chatDao.updateSessionTitle(message.sessionId, title)
                }
            }
            insertedId
        }

    // ── Chat Sessions ────────────────────────────────────────
    fun getSessions(): Flow<List<ChatSession>> =
        chatDao.getAllSessions()

    suspend fun insertSession(session: ChatSession) =
        withContext(Dispatchers.IO) { chatDao.insertSession(session) }

    suspend fun deleteSession(sessionId: String) =
        withContext(Dispatchers.IO) {
            chatDao.deleteMessagesBySession(sessionId)
            chatDao.deleteSession(sessionId)
        }

    private fun buildSessionTitle(message: String): String? {
        val firstLine = message
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return null

        return firstLine
            .removePrefix("--- ")
            .take(48)
            .trim()
            .takeIf { it.isNotEmpty() }
    }

}
