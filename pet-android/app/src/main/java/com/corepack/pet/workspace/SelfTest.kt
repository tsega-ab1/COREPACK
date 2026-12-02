package com.corepack.pet.workspace

/** Turns a rendered dashboard into the self-test report: what worked, what failed, why, and two ways forward for each failure. */
object SelfTest {
    fun report(ui: DashboardUi, contract: Contract): Map<String, Any?> {
        val sections = ui.sections.map { placed ->
            val s = placed.ui
            if (s is ErrorUi) {
                mapOf("id" to s.id, "status" to "failed", "checks" to emptyList<String>(), "code" to s.code, "reason" to s.reason,
                    "alternatives" to alternatives(s, contract))
            } else {
                mapOf("id" to s.id, "status" to "ok", "checks" to listOf("fetched live data and built the section"))
            }
        }
        val ok = sections.count { it["status"] == "ok" }
        val overall = if (ok == sections.size) "pass" else if (ok == 0) "fail" else "partial"
        return mapOf("overall" to overall, "sections" to sections)
    }

    fun alternatives(e: ErrorUi, contract: Contract): List<String> {
        val accepts = e.component?.let { contract.components[it]?.accepts }
        return when {
            e.code == "missing_secret" -> listOf(
                "Ask for it with request_input (for_source set to this section's source); the model never receives the value",
                "Replace this section with a static one the user fills in by hand until the secret is available")
            e.code == "source_error" -> listOf(
                "Check that the gateway is reachable and the tool name is right, then run workspace_build again",
                "Use a static section for now and switch to the live source later")
            e.code == "shape_mismatch" -> listOf(
                "Choose a component that accepts this data (components: ${contract.components.keys.sorted()})",
                "Choose a source that returns one of $accepts")
            e.code == "bad_props" -> listOf("Correct the values named in the reason", "Drop the optional props and use the component's defaults")
            e.code == "bad_data" -> listOf("Fix the map so the component's fields point at fields the source really returns", "Pick a source whose rows already have the fields this component needs")
            e.code == "unknown_component" || e.code == "no_renderer" -> listOf("Use one of: ${contract.components.keys.sorted()}", "Ask the user to update the app to get this component")
            else -> listOf("Fix the problem named in the reason and build again", "Remove this section and offer it again once the data is available")
        }
    }
}
