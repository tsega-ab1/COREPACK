package com.corepack.pet.agent

/**
 * Keeps one in-memory agent history per local conversation ID. Persisted chat text is supplied only when
 * a session is first opened after process start; returning to an existing session keeps its richer tool history.
 */
class ConversationSessions(private val maxMessages: Int = 40) {
    private val sessions = LinkedHashMap<String, AgentSession>()

    @Synchronized
    fun getOrRestore(conversationId: String, earlier: List<AgentMessage>): AgentSession {
        return sessions[conversationId] ?: AgentSession(maxMessages).also { session ->
            session.restore(earlier)
            sessions[conversationId] = session
        }
    }

    @Synchronized
    fun existing(conversationId: String): AgentSession? = sessions[conversationId]

    @Synchronized
    fun forget(conversationId: String) {
        sessions.remove(conversationId)?.cancel()
    }

    @Synchronized
    fun forgetAll(conversationIds: List<String>) {
        for (id in conversationIds) sessions.remove(id)?.cancel()
    }

    @Synchronized
    fun size(): Int = sessions.size
}
