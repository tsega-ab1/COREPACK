package com.corepack.pet.workspace

import java.io.File

data class WorkspaceSummary(val id: String, val name: String, val sections: Int, val updatedMs: Long)

/** Saved dashboards, one JSON file each. Small and plain on purpose, like the app's other stores. */
class WorkspaceStore(private val dir: File, private val now: () -> Long = System::currentTimeMillis, private val maxWorkspaces: Int = 30) {

    fun idFor(name: String): String =
        name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(40).ifEmpty { "workspace" }

    private fun file(id: String) = File(dir, "$id.json")

    /** Saves (or replaces) the dashboard. Returns its id. Throws IllegalStateException when there are too many workspaces. */
    @Synchronized
    fun save(dashboard: Map<String, Any?>, plan: Map<String, Any?>? = null): String {
        val name = dashboard["workspace"] as? String ?: "Workspace"
        val id = idFor(name)
        if (!file(id).exists() && list().size >= maxWorkspaces) throw IllegalStateException("too many workspaces ($maxWorkspaces). Delete one first")
        dir.mkdirs()
        val body = mutableMapOf<String, Any?>("id" to id, "name" to name, "updated" to now(), "dashboard" to dashboard)
        if (plan != null) body["plan"] = plan
        val tmp = File(dir, "$id.json.tmp")
        tmp.writeText(JsonBridge.stringify(body), Charsets.UTF_8)
        if (!tmp.renameTo(file(id))) { file(id).delete(); tmp.renameTo(file(id)) }
        return id
    }

    @Synchronized
    fun load(id: String): Map<String, Any?>? {
        val f = file(id)
        if (!f.isFile) return null
        return runCatching { JsonBridge.parse(f.readText(Charsets.UTF_8)).asMap()["dashboard"].asMap() }.getOrNull()
    }

    @Synchronized
    fun list(): List<WorkspaceSummary> =
        (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()).mapNotNull { f ->
            runCatching {
                val m = JsonBridge.parse(f.readText(Charsets.UTF_8)).asMap()
                WorkspaceSummary(m["id"] as String, m["name"] as String, m["dashboard"].asMap()["sections"].asList().size, (m["updated"] as Number).toLong())
            }.getOrNull()
        }.sortedByDescending { it.updatedMs }

    @Synchronized
    fun delete(id: String): Boolean = file(id).delete()
}

enum class StoredStatus { PENDING, APPROVED, REJECTED }

data class StoredProposal(
    val id: String, val workspace: String, val manager: String, val title: String, val body: String,
    val risk: String?, val tool: String, val summary: String, val args: Map<String, Any?>, val status: StoredStatus,
)

/** Actions a "manager" (the model, acting for the workspace) has prepared. Nothing in here runs by itself. */
class ProposalStore(private val file: File, private val maxPending: Int = 50) {
    private val items = ArrayList<StoredProposal>()
    private var nextId = 1

    init {
        if (file.isFile) runCatching {
            for (raw in JsonBridge.parse(file.readText(Charsets.UTF_8)).asList()) {
                val m = raw.asMap()
                items += StoredProposal(
                    m["id"] as String, m["workspace"] as String, m["manager"] as String, m["title"] as String, m["body"] as String,
                    m["risk"] as? String, m["tool"] as String, m["summary"] as String, m["args"].asMap(),
                    StoredStatus.valueOf(m["status"] as String),
                )
            }
            nextId = (items.mapNotNull { it.id.removePrefix("pr_").toIntOrNull() }.maxOrNull() ?: 0) + 1
        }
    }

    private fun persist() {
        file.parentFile?.mkdirs()
        file.writeText(JsonBridge.stringify(items.map {
            mapOf("id" to it.id, "workspace" to it.workspace, "manager" to it.manager, "title" to it.title, "body" to it.body,
                "risk" to it.risk, "tool" to it.tool, "summary" to it.summary, "args" to it.args, "status" to it.status.name)
        }), Charsets.UTF_8)
    }

    /** Returns null when too many proposals are already waiting. */
    @Synchronized
    fun add(workspace: String, manager: String, title: String, body: String, risk: String?, tool: String, summary: String, args: Map<String, Any?>): StoredProposal? {
        if (items.count { it.status == StoredStatus.PENDING } >= maxPending) return null
        val p = StoredProposal("pr_${nextId++}", workspace, manager, title, body, risk, tool, summary, args, StoredStatus.PENDING)
        items += p
        persist()
        return p
    }

    @Synchronized
    fun pending(workspace: String? = null): List<StoredProposal> =
        items.filter { it.status == StoredStatus.PENDING && (workspace.isNullOrEmpty() || it.workspace == workspace) }

    @Synchronized
    fun get(id: String): StoredProposal? = items.firstOrNull { it.id == id }

    @Synchronized
    fun mark(id: String, status: StoredStatus): Boolean {
        val i = items.indexOfFirst { it.id == id }
        if (i < 0) return false
        items[i] = items[i].copy(status = status)
        persist()
        return true
    }

    @Synchronized
    fun updateArgs(id: String, changes: Map<String, Any?>): Boolean {
        val i = items.indexOfFirst { it.id == id && it.status == StoredStatus.PENDING }
        if (i < 0) return false
        items[i] = items[i].copy(args = items[i].args + changes)
        persist()
        return true
    }

    fun toPayload(list: List<StoredProposal>): Payload = Payload("proposals", mapOf("items" to list.map {
        val action = mutableMapOf<String, Any?>("tool" to it.tool, "summary" to it.summary)
        if (it.args.isNotEmpty()) action["args"] = it.args
        val m = mutableMapOf<String, Any?>("id" to it.id, "manager" to it.manager, "title" to it.title, "body" to it.body, "action" to action)
        if (it.risk != null) m["risk"] = it.risk
        m
    }))
}
