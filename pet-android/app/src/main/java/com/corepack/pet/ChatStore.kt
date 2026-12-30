package com.corepack.pet

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Local-first conversation store shared by the chat screen and the agent worker.
 *
 * Each conversation has its own message list and stable ID. The selected conversation is persisted,
 * so opening the chat after an app restart returns to the same thread. The on-disk JSON format is
 * versioned and the previous single-chat `chat.json` array is migrated automatically.
 */
object ChatStore {
    private const val VERSION = 2
    private const val KEEP_MESSAGES_PER_CHAT = 100
    private const val MAX_TITLE_LENGTH = 64
    private const val DEFAULT_TITLE = "New chat"

    class Msg(val role: String, text: String) {
        @Volatile
        var text: String = text
    }

    data class ConversationInfo(
        val id: String,
        val title: String,
        val preview: String,
        val createdAt: Long,
        val updatedAt: Long,
        val messageCount: Int,
        val isActive: Boolean,
    )

    private class Conversation(
        val id: String,
        var title: String,
        val createdAt: Long,
        var updatedAt: Long,
        var customTitle: Boolean = false,
        val messages: ArrayList<Msg> = ArrayList(),
    )

    private val lock = Any()
    private val conversations = LinkedHashMap<String, Conversation>()
    private var activeConversationId: String? = null
    private var file: File? = null

    /** Attach once to the app's private files directory. The old one-chat array is migrated in place. */
    fun attach(f: File) {
        synchronized(lock) {
            if (file != null) return
            file = f
            conversations.clear()
            activeConversationId = null

            if (f.isFile) {
                try {
                    val raw = f.readText()
                    val trimmed = raw.trim()
                    if (trimmed.startsWith("{")) {
                        val root = JSONObject(raw)
                        if (root.has("conversations")) loadVersioned(root)
                    } else {
                        // Older versions stored a bare JSON array of messages in chat.json.
                        val legacy = JSONArray(raw)
                        val migrated = newConversation()
                        for (i in 0 until legacy.length()) {
                            val item = legacy.optJSONObject(i) ?: continue
                            val role = item.optString("role")
                            val text = item.optString("text")
                            if (role in setOf("user", "assistant", "tool") && text.isNotEmpty()) {
                                migrated.messages.add(Msg(role, text))
                            }
                        }
                        if (migrated.messages.isNotEmpty()) {
                            migrated.title = titleFrom(migrated.messages.firstOrNull { it.role == "user" }?.text)
                            migrated.updatedAt = System.currentTimeMillis()
                        }
                        conversations[migrated.id] = migrated
                        activeConversationId = migrated.id
                    }
                } catch (_: Exception) {
                    // Preserve a damaged previous file for inspection rather than crashing startup.
                    runCatching {
                        val backup = File(f.parentFile, f.name + ".corrupt")
                        if (!backup.exists()) f.copyTo(backup, overwrite = false)
                    }
                    conversations.clear()
                    activeConversationId = null
                }
            }

            if (conversations.isEmpty()) {
                val first = newConversation()
                conversations[first.id] = first
                activeConversationId = first.id
            }
            val selectedId = activeConversationId
            if (selectedId == null || selectedId !in conversations.keys) {
                activeConversationId = conversations.values.maxByOrNull { it.updatedAt }?.id
            }
            persistLocked()
        }
    }

    private fun loadVersioned(root: JSONObject) {
        val rows = root.optJSONArray("conversations") ?: JSONArray()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val id = row.optString("id").takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
            val created = row.optLong("createdAt", System.currentTimeMillis())
            val c = Conversation(
                id = id,
                title = row.optString("title", DEFAULT_TITLE).ifBlank { DEFAULT_TITLE },
                createdAt = created,
                updatedAt = row.optLong("updatedAt", created),
                customTitle = row.optBoolean("customTitle", false),
            )
            val messages = row.optJSONArray("messages") ?: JSONArray()
            for (j in 0 until messages.length()) {
                val item = messages.optJSONObject(j) ?: continue
                val role = item.optString("role")
                val text = item.optString("text")
                if (role in setOf("user", "assistant", "tool") && text.isNotEmpty()) {
                    c.messages.add(Msg(role, text))
                }
            }
            while (c.messages.size > KEEP_MESSAGES_PER_CHAT) c.messages.removeAt(0)
            if (!c.customTitle && c.title == DEFAULT_TITLE) {
                c.title = titleFrom(c.messages.firstOrNull { it.role == "user" }?.text)
            }
            conversations[id] = c
        }
        activeConversationId = root.optString("activeConversationId").takeIf { it.isNotBlank() }
    }

    private fun newConversation(): Conversation {
        val now = System.currentTimeMillis()
        return Conversation(UUID.randomUUID().toString(), DEFAULT_TITLE, now, now)
    }

    private fun activeLocked(): Conversation {
        val id = activeConversationId
        return conversations[id] ?: newConversation().also {
            conversations[it.id] = it
            activeConversationId = it.id
        }
    }

    private fun conversationLocked(id: String): Conversation? = conversations[id]

    private fun titleFrom(text: String?): String {
        val clean = text.orEmpty().replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return DEFAULT_TITLE
        return if (clean.length <= MAX_TITLE_LENGTH) clean else clean.take(MAX_TITLE_LENGTH - 1).trimEnd() + "…"
    }

    private fun info(c: Conversation, active: Boolean): ConversationInfo {
        val latest = c.messages.lastOrNull { it.role == "user" || it.role == "assistant" }
        val preview = latest?.text.orEmpty().replace(Regex("\\s+"), " ").trim().take(100)
        return ConversationInfo(c.id, c.title, preview, c.createdAt, c.updatedAt, c.messages.size, active)
    }

    /** The currently selected conversation ID. Capture it before starting an asynchronous turn. */
    fun activeId(): String = synchronized(lock) { activeLocked().id }

    fun activeInfo(): ConversationInfo = synchronized(lock) {
        val active = activeLocked()
        info(active, true)
    }

    fun title(conversationId: String): String? = synchronized(lock) {
        conversationLocked(conversationId)?.title
    }

    /** Newest conversations first; optional search checks both titles and message text. */
    fun conversations(query: String = ""): List<ConversationInfo> = synchronized(lock) {
        val q = query.trim().lowercase()
        conversations.values
            .asSequence()
            .filter { c -> q.isEmpty() || c.title.lowercase().contains(q) || c.messages.any { it.text.lowercase().contains(q) } }
            .sortedByDescending { it.updatedAt }
            .map { info(it, it.id == activeConversationId) }
            .toList()
    }

    fun contains(id: String): Boolean = synchronized(lock) { conversations.containsKey(id) }

    /** Create a fresh thread. Reuse the current thread if it is already completely empty. */
    fun createNew(): String = synchronized(lock) {
        val current = activeLocked()
        if (current.messages.isEmpty() && current.title == DEFAULT_TITLE) return current.id
        val next = newConversation()
        conversations[next.id] = next
        activeConversationId = next.id
        persistLocked()
        next.id
    }

    fun switchTo(id: String): Boolean = synchronized(lock) {
        if (!conversations.containsKey(id)) return false
        activeConversationId = id
        persistLocked()
        true
    }

    fun rename(id: String, newTitle: String): Boolean = synchronized(lock) {
        val clean = newTitle.replace(Regex("\\s+"), " ").trim().take(MAX_TITLE_LENGTH)
        if (clean.isBlank()) return false
        val c = conversationLocked(id) ?: return false
        c.title = clean
        c.customTitle = true
        c.updatedAt = System.currentTimeMillis()
        persistLocked()
        true
    }

    /** Delete one thread. A new empty thread is created if the last conversation was removed. */
    fun delete(id: String): Boolean = synchronized(lock) {
        if (conversations.remove(id) == null) return false
        if (activeConversationId == id) {
            activeConversationId = conversations.values.maxByOrNull { it.updatedAt }?.id
        }
        if (conversations.isEmpty()) {
            val next = newConversation()
            conversations[next.id] = next
            activeConversationId = next.id
        }
        persistLocked()
        true
    }

    /** Clear all history while leaving the app ready for a new message. Returns IDs that were removed. */
    fun deleteAll(): List<String> = synchronized(lock) {
        val removed = conversations.keys.toList()
        conversations.clear()
        val next = newConversation()
        conversations[next.id] = next
        activeConversationId = next.id
        persistLocked()
        removed
    }

    /** Clear only the active thread, preserving its identity. */
    fun clear() = synchronized(lock) {
        val c = activeLocked()
        c.messages.clear()
        c.title = DEFAULT_TITLE
        c.customTitle = false
        c.updatedAt = System.currentTimeMillis()
        persistLocked()
    }

    fun snapshot(): List<Msg> = synchronized(lock) { ArrayList(activeLocked().messages) }

    fun snapshot(id: String): List<Msg> = synchronized(lock) {
        conversationLocked(id)?.let { ArrayList(it.messages) } ?: emptyList()
    }

    fun add(role: String, text: String): Msg = add(activeId(), role, text)

    fun add(conversationId: String, role: String, text: String): Msg = synchronized(lock) {
        val c = conversationLocked(conversationId)
            ?: throw IllegalStateException("Conversation $conversationId no longer exists")
        val isFirstUserMessage = role == "user" && c.messages.none { it.role == "user" }
        val msg = Msg(role, text)
        c.messages.add(msg)
        while (c.messages.size > KEEP_MESSAGES_PER_CHAT) c.messages.removeAt(0)
        if (isFirstUserMessage && !c.customTitle) c.title = titleFrom(text)
        c.updatedAt = System.currentTimeMillis()
        msg
    }

    fun remove(m: Msg) = remove(activeId(), m)

    fun remove(conversationId: String, m: Msg) = synchronized(lock) {
        conversationLocked(conversationId)?.let {
            if (it.messages.remove(m)) it.updatedAt = System.currentTimeMillis()
        }
    }

    /** Persists the most recent messages of every conversation using an atomic replacement. */
    fun save() = synchronized(lock) { persistLocked() }

    private fun persistLocked() {
        val f = file ?: return
        val rows = JSONArray()
        for (c in conversations.values.sortedByDescending { it.updatedAt }) {
            val msgs = JSONArray()
            for (m in c.messages.filter { it.role != "error" }.takeLast(KEEP_MESSAGES_PER_CHAT)) {
                msgs.put(JSONObject().put("role", m.role).put("text", m.text))
            }
            rows.put(
                JSONObject()
                    .put("id", c.id)
                    .put("title", c.title)
                    .put("createdAt", c.createdAt)
                    .put("updatedAt", c.updatedAt)
                    .put("customTitle", c.customTitle)
                    .put("messages", msgs)
            )
        }
        val payload = JSONObject()
            .put("version", VERSION)
            .put("activeConversationId", activeConversationId)
            .put("conversations", rows)
            .toString()
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(payload)
            if (!tmp.renameTo(f)) {
                f.writeText(payload)
                tmp.delete()
            }
        } catch (_: Exception) {
            // Chat stays usable in memory; the next save can retry persistence.
        }
    }

    /** Clears process memory after a simulated process restart. The on-disk store remains untouched. */
    fun detach() = synchronized(lock) {
        conversations.clear()
        activeConversationId = null
        file = null
    }

    /** Only user and assistant text is sent to the model; tool notes stay visible but out of prompt history. */
    fun forRequest(): List<Pair<String, String>> = forRequest(activeId())

    fun forRequest(conversationId: String): List<Pair<String, String>> = synchronized(lock) {
        conversationLocked(conversationId)?.messages
            ?.filter { (it.role == "user" || it.role == "assistant") && it.text.isNotEmpty() }
            ?.map { it.role to it.text }
            ?: emptyList()
    }
}
