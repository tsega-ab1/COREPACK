package com.corepack.pet.workspace

import com.corepack.pet.agent.RemoteToolInfo
import java.io.File

/** Where the contract files come from: the app's assets on the phone, a folder in tests. */
interface ContractFiles {
    fun read(path: String): String?
    fun list(dir: String): List<String>
}

class DirContractFiles(private val root: File) : ContractFiles {
    override fun read(path: String): String? = File(root, path).takeIf { it.isFile }?.readText(Charsets.UTF_8)
    override fun list(dir: String): List<String> = File(root, dir).list()?.sorted() ?: emptyList()
}

/** A data source the app itself provides (the phone's tasks, reminders, notes, manager proposals). */
data class SourceManifest(
    val source: String, val description: String, val returns: String,
    val argsSchema: Map<String, Any?>, val fields: List<String>,
    val needsSecrets: List<String>, val sideEffects: Boolean, val fixture: Map<String, Any?>,
)

/** Any source the model may name: the app's own or a gateway tool. [returns] is null when it is not known in advance (gateway tools). */
data class SourceInfo(
    val id: String, val description: String, val returns: String?,
    val argsSchema: Map<String, Any?>, val fields: List<String>,
    val confirmRequired: Boolean, val remote: Boolean,
)

class Contract(
    val rawManifests: Map<String, Map<String, Any?>>,
    val samples: Map<String, List<Map<String, Any?>>>,
    val localSources: Map<String, SourceManifest>,
    val dashboardSchema: Map<String, Any?>,
    val shapesSchema: Map<String, Any?>,
    val planSchema: Map<String, Any?>,
    val reportSchema: Map<String, Any?>,
    val requestInputSchema: Map<String, Any?>,
) {
    val components: Map<String, ComponentManifest> = rawManifests.mapValues { ComponentManifest.from(it.value) }

    fun registry(): ComponentRegistry = defaultRegistry(components.values.toList())

    companion object {
        private fun obj(files: ContractFiles, path: String): Map<String, Any?> {
            val text = files.read(path) ?: throw IllegalStateException("workspace contract file missing: $path")
            return JsonBridge.parse(text).asMap()
        }

        fun load(files: ContractFiles): Contract {
            val raw = LinkedHashMap<String, Map<String, Any?>>()
            val samples = LinkedHashMap<String, List<Map<String, Any?>>>()
            for (dir in files.list("components")) {
                val m = files.read("components/$dir/manifest.json") ?: continue
                raw[dir] = JsonBridge.parse(m).asMap()
                files.read("components/$dir/sample.json")?.let { s -> samples[dir] = JsonBridge.parse(s).asList().map { it.asMap() } }
            }
            val sources = LinkedHashMap<String, SourceManifest>()
            for (f in files.list("sources").filter { it.endsWith(".json") }) {
                val s = obj(files, "sources/$f")
                val id = s["source"] as String
                sources[id] = SourceManifest(
                    id, s["description"] as String, s["returns"] as String, s["args_schema"].asMap(),
                    s["fields"].asList().map { it.toString() }, s["needs_secrets"].asList().map { it.toString() },
                    s["side_effects"] == true, s["dry_run_fixture"].asMap(),
                )
            }
            return Contract(
                raw, samples, sources,
                obj(files, "schema/dashboard.schema.json"), obj(files, "schema/shapes.schema.json"),
                obj(files, "schema/plan.schema.json"), obj(files, "schema/test_report.schema.json"),
                obj(files, "schema/request_input.schema.json"),
            )
        }
    }
}

/** Every source the model may name right now: the app's own plus the gateway's tools. */
class SourceDirectory(private val contract: Contract, private val remote: () -> List<RemoteToolInfo>) {
    private val idPattern = Regex("^[a-z0-9_.-]+$")

    fun all(): Map<String, SourceInfo> {
        val out = LinkedHashMap<String, SourceInfo>()
        for (s in contract.localSources.values) {
            out[s.source] = SourceInfo(s.source, s.description, s.returns, s.argsSchema, s.fields, confirmRequired = false, remote = false)
        }
        for (t in remote()) {
            if (!idPattern.matches(t.name)) continue        // a name the dashboard format cannot address
            val schema = if (t.parametersJson.isBlank()) emptyMap() else runCatching { JsonBridge.parse(t.parametersJson).asMap() }.getOrDefault(emptyMap())
            out["gateway:${t.name}"] = SourceInfo("gateway:${t.name}", t.description, null, schema, emptyList(), t.needsConfirm, remote = true)
        }
        return out
    }
}

/** What a dashboard looks like. Shown to the model in the catalog and again whenever a build is rejected for its structure. */
object DashboardFormat {
    /** A complete, valid dashboard. A test checks that this very text builds, so it can never drift from the rules. */
    const val EXAMPLE = """{"workspace":"Spice shop","layout":{"type":"grid","cols":2},"sections":[""" +
        """{"id":"low_stock","component":"list","cols":2,"props":{"title":"Running low","variant":"status","status_rules":[{"lt":3,"tone":"bad"},{"lt":10,"tone":"warn"}]},""" +
        """"data":{"source":"static:stock","inline":{"shape":"rows","value":{"items":[{"name":"Berbere (kg)","supplier":"Ato Dawit","qty":2},{"name":"Mitmita (kg)","supplier":"Ato Dawit","qty":6}]}},""" +
        """"map":{"title":"name","subtitle":"supplier","status":"qty"}}},""" +
        """{"id":"open_tasks","component":"stat_card","props":{"title":"Open tasks","variant":"plain"},"data":{"source":"local:tasks.count"}}]}"""

    val RULES = listOf(
        "A dashboard is ONE JSON object with exactly three keys: workspace (its name), layout ({\"type\": \"grid\" or \"stack\", \"cols\": 1 to 4}) and sections (an array).",
        "Every section has: id (lowercase, underscores), component (a type from this catalog), props (title is required), data, and optionally cols.",
        "data.source is a source id from this catalog, or static:<any_name> for data the user gave you. A static source MUST also have data.inline, one of the data_shapes below.",
        "Static data does not update by itself. Say so, and prefer a live source when one fits.",
        "For rows data, data.map renames the source's fields to the component's map_fields: {\"title\": \"name\", \"status\": \"qty\"}.",
        "Secrets are never written in the dashboard. Use {\"secretRef\": \"name\"} in data.args.",
        "You only get a few steps: send a small, correct dashboard the first time, and fix exactly what workspace_build lists.",
    )

    /** One valid payload per shape the user can hand-write. A test checks each against the shapes schema. */
    val SHAPES = linkedMapOf(
        "scalar" to """{"shape":"scalar","value":{"value":18450,"unit":"ETB","delta":2300,"label":"vs yesterday"}}""",
        "rows" to """{"shape":"rows","value":{"items":[{"name":"Berbere (kg)","qty":2}]}}""",
        "checklist" to """{"shape":"checklist","value":{"items":[{"id":"a","label":"Call the supplier","done":false,"due":"2026-12-05"}]}}""",
    )

    fun asMap(): Map<String, Any?> = mapOf(
        "rules" to RULES,
        "example" to JsonBridge.parse(EXAMPLE),
        "data_shapes" to SHAPES.mapValues { JsonBridge.parse(it.value) },
    )
}

object Catalog {
    /** Everything the model may choose from, generated from the manifests and the live tool list. */
    fun build(contract: Contract, sources: Collection<SourceInfo>): Map<String, Any?> {
        val components = contract.rawManifests.values.map { m ->
            mapOf(
                "type" to m["type"], "category" to m["category"], "description" to m["description"],
                "use_when" to m["use_when"], "avoid_when" to (m["avoid_when"] ?: emptyList<String>()),
                "accepts" to m["accepts"], "map_fields" to m["fields"], "variants" to (m["variants"] ?: emptyList<String>()),
                "props" to m["props_schema"].asMap()["properties"], "required_props" to (m["props_schema"].asMap()["required"] ?: emptyList<String>()),
                "events" to m["events"].asList().map { it.asMap()["id"] }, "max_cols" to m["size"].asMap()["max_cols"],
            )
        }
        val srcs = sources.map { s ->
            mapOf(
                "source" to s.id, "description" to s.description, "returns" to (s.returns ?: "unknown: the tool's reply is read as JSON"),
                "args" to (s.argsSchema["properties"] ?: emptyMap<String, Any?>()),
                "required_args" to (s.argsSchema["required"] ?: emptyList<String>()),
                "row_fields" to s.fields,
                "usable_in_dashboard" to !s.confirmRequired,
            ) + (if (s.confirmRequired) mapOf("note" to "asks the user every time it runs, so it cannot refresh a dashboard; use workspace_propose_action instead") else emptyMap())
        }
        return mapOf("dashboard_format" to DashboardFormat.asMap(), "components" to components, "sources" to srcs)
    }

    fun text(contract: Contract, sources: Collection<SourceInfo>): String = JsonBridge.stringify(build(contract, sources))
}
