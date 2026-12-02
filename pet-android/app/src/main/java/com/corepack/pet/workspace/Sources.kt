package com.corepack.pet.workspace

import com.corepack.pet.agent.NoteStore
import com.corepack.pet.agent.ReminderStore
import com.corepack.pet.agent.RemoteToolInfo
import com.corepack.pet.agent.TaskStore
import com.corepack.pet.agent.ToolGateway
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The sources the app provides itself: the phone's tasks, reminders and notes, and manager proposals. All read-only. */
class LocalSources(
    private val tasks: TaskStore,
    private val reminders: ReminderStore,
    private val notes: NoteStore,
    private val proposals: ProposalStore,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : DataSource {
    private val whenFmt = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.ENGLISH)
    private val dayFmt = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

    private fun limit(args: Map<String, Any?>, default: Int) = ((args["limit"] as? Number)?.toInt() ?: default).coerceIn(1, 50)

    override fun fetch(sourceId: String, args: Map<String, Any?>): Payload = when (sourceId) {
        "local:tasks.list" -> {
            val open = args["open_only"] == true
            Payload("checklist", mapOf("items" to tasks.list(!open).take(50).map { t ->
                val m = mutableMapOf<String, Any?>("id" to "t${t.id}", "label" to t.text, "done" to t.done)
                if (t.due.isNotBlank()) m["due"] = t.due
                m
            }))
        }
        "local:tasks.count" -> Payload("scalar", mapOf("value" to tasks.list(false).size.toLong(), "label" to "open tasks"))
        "local:reminders.upcoming" -> Payload("rows", mapOf("items" to reminders.active().take(limit(args, 10)).map {
            mapOf("text" to it.text, "due" to Instant.ofEpochMilli(it.dueMs).atZone(zone).format(whenFmt))
        }))
        "local:notes.recent" -> Payload("rows", mapOf("items" to notes.recent(limit(args, 10)).map {
            mapOf("title" to it.title, "text" to it.text.take(160), "created" to Instant.ofEpochMilli(it.createdMs).atZone(zone).format(dayFmt))
        }))
        "manager:proposals.pending" -> proposals.toPayload(proposals.pending(args["workspace"] as? String))
        else -> throw IllegalArgumentException("no such source: $sourceId")
    }
}

/** Reads a gateway tool's text reply as data. Tools that answer in JSON rows or in the shared shapes work best. */
object ToolText {
    private val SCALAR_KEYS = setOf("value", "unit", "label", "delta", "goal")

    fun toPayload(text: String): Payload {
        val t = text.trim()
        val parsed = if (t.startsWith("{") || t.startsWith("[")) runCatching { JsonBridge.parse(t) }.getOrNull() else null
        return when {
            parsed is Map<*, *> && parsed.containsKey("shape") && parsed.containsKey("value") -> Payload.from(parsed.asMap())
            parsed is List<*> && parsed.isNotEmpty() && parsed.all { it is Map<*, *> } -> Payload("rows", mapOf("items" to parsed))
            parsed is Map<*, *> && parsed["value"] is Number && SCALAR_KEYS.containsAll(parsed.keys.map { it.toString() }) -> Payload("scalar", parsed.asMap())
            else -> Payload("text", mapOf("markdown" to text))
        }
    }
}

/**
 * Gateway tools as data sources. Secrets are resolved here and nowhere else, only for sources they were entered for,
 * only over a safe connection, and scrubbed from whatever comes back.
 */
class GatewaySource(
    private val gateway: ToolGateway,
    private val vault: SecretVault?,
    private val baseUrl: () -> String,
) : DataSource {
    override fun fetch(sourceId: String, args: Map<String, Any?>): Payload {
        val tool = sourceId.removePrefix("gateway:")
        val real: Map<String, Any?>
        val used: List<String>
        if (vault != null) {
            val r = SecretArgs.resolve(args, vault, sourceId); real = r.first; used = r.second
        } else {
            if (SecretArgs.containsRef(args)) throw MissingSecret("?", "this section needs a secret and the vault is not available")
            real = args; used = emptyList()
        }
        if (used.isNotEmpty() && !TransportGuard.allowsSecrets(baseUrl()))
            throw IOException("refusing to send a secret over an unencrypted connection to ${TransportGuard.host(baseUrl())}")

        fun clean(s: String) = if (vault != null) SecretArgs.scrubText(s, vault) else s
        val reply = try {
            gateway.call(tool, real)
        } catch (e: Exception) {
            throw IOException(clean(e.message ?: e::class.simpleName ?: "call failed"))
        }
        val text = clean(reply.text)
        if (!reply.ok) throw IOException(text.take(300))
        return ToolText.toPayload(text)
    }
}

class CompositeSource(private val local: DataSource, private val gateway: DataSource) : DataSource {
    override fun fetch(sourceId: String, args: Map<String, Any?>): Payload = when {
        sourceId.startsWith("local:") || sourceId.startsWith("manager:") -> local.fetch(sourceId, args)
        sourceId.startsWith("gateway:") -> gateway.fetch(sourceId, args)
        else -> throw IllegalArgumentException("no such source: $sourceId")
    }
}

/** Refuses data that breaks the shape rules, so a builder never sees malformed input. */
class ValidatingSource(private val inner: DataSource, private val contract: Contract) : DataSource {
    override fun fetch(sourceId: String, args: Map<String, Any?>): Payload {
        val p = inner.fetch(sourceId, args)
        val errs = SchemaLite.validate(contract.shapesSchema, mapOf("shape" to p.shape, "value" to p.value))
        if (errs.isNotEmpty()) throw IllegalStateException("$sourceId returned data that breaks the shape rules: ${errs.take(3).joinToString("; ")}")
        return p
    }
}

/** The gateway's tool list, remembered for a minute so building a dashboard does not ask the PC for it over and over. A failure is an empty list, never an error. */
class CachedTools(
    private val gateway: ToolGateway,
    private val ttlMs: Long = 60_000,
    private val retryMs: Long = 5_000,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var fetchedAt = Long.MIN_VALUE / 2
    private var last: List<RemoteToolInfo> = emptyList()

    @Synchronized
    fun get(): List<RemoteToolInfo> {
        val age = now() - fetchedAt
        if (age > ttlMs || (last.isEmpty() && age > retryMs)) {
            last = try { gateway.list() } catch (e: Exception) { emptyList() }
            fetchedAt = now()
        }
        return last
    }
}
