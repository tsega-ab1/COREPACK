package com.corepack.pet.workspace

data class Problem(val section: String?, val code: String, val message: String)

/** Everything about a dashboard that can be checked without calling a tool. Mirrors the Python static_check. */
object DashboardChecker {
    private val SECRET_KEY = Regex("key|token|password|secret", RegexOption.IGNORE_CASE)

    /** Args and schema with secretRef values taken out of both: a secret is supplied at call time, so it counts as present but is not checked. */
    private fun withoutRefs(args: Map<String, Any?>, schema: Map<String, Any?>): Pair<Map<String, Any?>, Map<String, Any?>> {
        val refKeys = args.filterValues { it is Map<*, *> && it.containsKey("secretRef") }.keys
        if (refKeys.isEmpty()) return args to schema
        return (args - refKeys) to (schema + ("required" to schema["required"].asList().filter { it !in refKeys }))
    }

    fun check(dashboard: Map<String, Any?>, contract: Contract, sources: Map<String, SourceInfo>): List<Problem> {
        val problems = ArrayList<Problem>()
        SchemaLite.validate(contract.dashboardSchema, dashboard).forEach { problems += Problem(null, "schema", it) }
        if (problems.isNotEmpty()) return problems

        val layoutCols = (dashboard["layout"].asMap()["cols"] as Number).toInt()
        val seen = HashSet<String>()
        for (raw in dashboard["sections"].asList()) {
            val s = raw.asMap()
            val sid = s["id"] as String
            if (!seen.add(sid)) problems += Problem(sid, "duplicate_id", "section id is used more than once")

            val manifest = contract.components[s["component"]]
            if (manifest == null) {
                problems += Problem(sid, "unknown_component", "'${s["component"]}' is not in the catalog (available: ${contract.components.keys.sorted()})")
                continue
            }
            SchemaLite.validate(manifest.propsSchema, s["props"].asMap()).forEach { problems += Problem(sid, "bad_props", it) }
            val cols = (s["cols"] as? Number)?.toInt() ?: 1
            if (cols > manifest.maxCols) problems += Problem(sid, "too_wide", "${manifest.type} allows at most ${manifest.maxCols} columns, got $cols")
            if (cols > layoutCols) problems += Problem(sid, "too_wide", "section needs $cols columns but the layout has $layoutCols")

            val data = s["data"].asMap()
            val srcId = data["source"] as String
            var shape: String? = null
            var info: SourceInfo? = null
            val inline = data["inline"].asMap()

            if (srcId.startsWith("static:")) {
                if (data["inline"] == null) {
                    problems += Problem(sid, "static_without_inline", "$srcId is a static source, so data needs an \"inline\" payload in one of the data_shapes from workspace_catalog, for example {\"shape\":\"rows\",\"value\":{\"items\":[...]}}")
                } else {
                    val errs = SchemaLite.validate(contract.shapesSchema, inline)
                    errs.forEach { problems += Problem(sid, "bad_inline", it) }
                    if (errs.isEmpty()) shape = inline["shape"] as String
                }
            } else {
                info = sources[srcId]
                if (info == null) {
                    problems += Problem(sid, "unknown_source", "'$srcId' is not an available source (available: ${sources.keys.sorted()})")
                } else if (info.confirmRequired) {
                    problems += Problem(sid, "needs_approval", "$srcId asks the user each time it runs, so it cannot refresh a dashboard. Use workspace_propose_action for it instead")
                } else {
                    shape = info.returns
                    val args = data["args"].asMap()
                    val (checkedArgs, checkedSchema) = withoutRefs(args, info.argsSchema)
                    SchemaLite.validate(checkedSchema, checkedArgs).forEach { problems += Problem(sid, "bad_args", it) }
                    for ((k, v) in args) if (v is String && SECRET_KEY.containsMatchIn(k))
                        problems += Problem(sid, "plain_secret", "arg '$k' looks like a secret written in plain text; use {\"secretRef\": \"name\"}")
                }
            }

            if (shape != null && shape !in manifest.accepts)
                problems += Problem(sid, "shape_mismatch", "$srcId returns '$shape' but ${manifest.type} accepts ${manifest.accepts}")

            val map = data["map"] as? Map<*, *>
            val required = manifest.requiredFields
            val allowed = required.toSet() + manifest.optionalFields
            if (map != null && shape != null && shape != "rows") {
                problems += Problem(sid, "map_not_rows", "'map' only applies to rows sources, this one returns '$shape'")
            } else if (shape == "rows") {
                val mapped = map.asMap()
                for ((compField, srcField) in mapped) {
                    if (compField !in allowed) problems += Problem(sid, "map_unknown_field", "'$compField' is not a field of ${manifest.type} (allowed: ${allowed.sorted()})")
                    else if (info != null && info.fields.isNotEmpty() && srcField !in info.fields)
                        problems += Problem(sid, "map_unknown_source_field", "$srcId has no field '$srcField' (has: ${info.fields})")
                }
                for (f in required) {
                    if (f in mapped) continue
                    val natively = (info != null && f in info.fields) ||
                        (data["inline"] != null && inline["value"].asMap()["items"].asList().all { it.asMap().containsKey(f) })
                    if (!natively) problems += Problem(sid, "map_missing_required", "required field '$f' is not mapped")
                }
            }
        }
        return problems
    }

    fun format(problems: List<Problem>): String =
        problems.take(12).joinToString("\n") { "- [${it.section ?: "dashboard"}] ${it.code}: ${it.message}" } +
            if (problems.size > 12) "\n- ...and ${problems.size - 12} more" else ""
}
