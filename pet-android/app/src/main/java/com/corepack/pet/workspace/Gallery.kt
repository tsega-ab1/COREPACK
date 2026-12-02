package com.corepack.pet.workspace

/** Builds one dashboard showing every sample case of every component. Doubles as a demo and a visual test. */
object Gallery {
    fun dashboard(samples: Map<String, List<Map<String, Any?>>>): Map<String, Any?> {
        val sections = ArrayList<Map<String, Any?>>()
        for ((type, cases) in samples) {
            for (c in cases) {
                val name = (c["name"] as? String ?: "case").replace(Regex("[^a-z0-9]+"), "_")
                sections += mapOf(
                    "id" to "${type}_$name",
                    "component" to type,
                    "cols" to if (type == "stat_card") 1 else 2,
                    "props" to c["props"].asMap(),
                    "data" to mapOf("source" to "static:sample", "inline" to c["data"].asMap()),
                )
            }
        }
        return mapOf(
            "workspace" to "Component gallery",
            "layout" to mapOf("type" to "grid", "cols" to 2),
            "sections" to sections,
        )
    }
}
