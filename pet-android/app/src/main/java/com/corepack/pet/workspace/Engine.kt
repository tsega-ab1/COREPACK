package com.corepack.pet.workspace

/** Where data comes from (the phone's own stores, gateway tools, manager proposals). Returns one of the shared shapes. */
interface DataSource {
    fun fetch(sourceId: String, args: Map<String, Any?>): Payload
}

/** A secret the section needs has not been provided yet (or was never allowed for this source). */
class MissingSecret(val secret: String, message: String) : Exception(message)

class BuildContext(
    val id: String,
    val props: Map<String, Any?>,
    val payload: Payload,
    val manifest: ComponentManifest,
)

/** One per component type. Pure: props + data in, UI model out. */
interface ComponentBuilder {
    fun build(ctx: BuildContext): SectionUi
}

class ComponentRegistry {
    private val manifests = LinkedHashMap<String, ComponentManifest>()
    private val builders = HashMap<String, ComponentBuilder>()

    /** Registering a component means one manifest and one builder. Nothing else changes. */
    fun register(manifest: ComponentManifest, builder: ComponentBuilder): ComponentRegistry {
        manifests[manifest.type] = manifest
        builders[manifest.type] = builder
        return this
    }

    /** A manifest the model can see but the app cannot draw yet. Sections using it show a placeholder. */
    fun registerManifestOnly(manifest: ComponentManifest): ComponentRegistry {
        manifests[manifest.type] = manifest
        return this
    }

    fun manifest(type: String) = manifests[type]
    fun builder(type: String) = builders[type]
    fun types(): Set<String> = manifests.keys
}

class DashboardEngine(private val registry: ComponentRegistry, private val data: DataSource) {

    fun render(dashboard: Map<String, Any?>): DashboardUi {
        val layout = dashboard["layout"].asMap()
        val layoutCols = ((layout["cols"] as? Number)?.toInt() ?: 1).coerceIn(1, 4)
        val seen = HashSet<String>()
        val placed = dashboard["sections"].asList().map { raw ->
            val s = raw.asMap()
            val id = s["id"] as? String ?: "unnamed"
            if (!seen.add(id)) {
                PlacedSection(ErrorUi(id, "duplicate_id", "section id is used more than once", s["component"] as? String), 1)
            } else {
                renderSection(id, s, layoutCols)
            }
        }
        return DashboardUi(
            workspace = dashboard["workspace"] as? String ?: "",
            layoutType = layout["type"] as? String ?: "stack",
            layoutCols = layoutCols,
            sections = placed,
        )
    }

    private fun renderSection(id: String, s: Map<String, Any?>, layoutCols: Int): PlacedSection {
        val type = s["component"] as? String ?: ""
        fun err(code: String, reason: String) = PlacedSection(ErrorUi(id, code, reason, type), 1)

        val manifest = registry.manifest(type)
            ?: return err("unknown_component", "'$type' is not a known component (known: ${registry.types().sorted()})")
        val builder = registry.builder(type)
            ?: return err("no_renderer", "this app version cannot draw '$type' yet")
        val cols = ((s["cols"] as? Number)?.toInt() ?: 1).coerceAtMost(manifest.maxCols).coerceAtMost(layoutCols).coerceAtLeast(1)

        val props = s["props"].asMap()
        SchemaLite.validate(manifest.propsSchema, props).takeIf { it.isNotEmpty() }
            ?.let { return err("bad_props", it.joinToString("; ")) }

        val d = s["data"].asMap()
        val source = d["source"] as? String ?: return err("source_error", "section has no data source")
        val payload = try {
            if (source.startsWith("static:")) Payload.from(d["inline"].asMap())
            else data.fetch(source, d["args"].asMap())
        } catch (e: MissingSecret) {
            return err("missing_secret", e.message ?: "a secret is missing")
        } catch (e: Exception) {
            return err("source_error", "${e::class.simpleName}: ${e.message}")
        }

        if (payload.shape !in manifest.accepts)
            return err("shape_mismatch", "$source returned '${payload.shape}' but $type accepts ${manifest.accepts}")

        val mapped = applyMap(payload, d["map"].asMap())
            ?: return err("bad_data", "rows are missing a field named in the map")

        return try {
            PlacedSection(builder.build(BuildContext(id, props, mapped, manifest)), cols)
        } catch (e: BuildException) {
            err("bad_data", e.message ?: "data does not fit this component")
        }
    }

    /** `map` is {component_field: source_field}. Rows are renamed so builders only see component fields. */
    private fun applyMap(p: Payload, map: Map<String, Any?>): Payload? {
        if (p.shape != "rows" || map.isEmpty()) return p
        val items = p.value["items"].asList().map { row ->
            val r = row.asMap()
            val out = LinkedHashMap<String, Any?>(r)
            for ((compField, srcField) in map) {
                val key = srcField.toString()
                if (!r.containsKey(key)) return null
                out[compField] = r[key]
            }
            out
        }
        return Payload("rows", mapOf("items" to items))
    }
}
