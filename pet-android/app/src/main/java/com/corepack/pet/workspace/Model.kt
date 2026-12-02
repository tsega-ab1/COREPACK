package com.corepack.pet.workspace

enum class Tone { GOOD, WARN, BAD, NEUTRAL }

/** Data in one of the shared shapes (scalar, rows, checklist, proposals, ...). Same format as the Python side. */
data class Payload(val shape: String, val value: Map<String, Any?>) {
    companion object {
        fun from(m: Map<String, Any?>) = Payload(m["shape"] as? String ?: "", m["value"].asMap())
    }
}

data class ComponentManifest(
    val type: String,
    val accepts: List<String>,
    val requiredFields: List<String>,
    val optionalFields: List<String>,
    val variants: List<String>,
    val propsSchema: Map<String, Any?>,
    val maxCols: Int,
) {
    companion object {
        fun from(m: Map<String, Any?>) = ComponentManifest(
            type = m["type"] as String,
            accepts = m["accepts"].asList().map { it.toString() },
            requiredFields = m["fields"].asMap()["required"].asList().map { it.toString() },
            optionalFields = m["fields"].asMap()["optional"].asList().map { it.toString() },
            variants = m["variants"].asList().map { it.toString() },
            propsSchema = m["props_schema"].asMap(),
            maxCols = (m["size"].asMap()["max_cols"] as? Number)?.toInt() ?: 1,
        )
    }
}

// ---- UI models: everything a composable needs, already computed. Composables never calculate. ----

sealed interface SectionUi { val id: String }

data class StatCardUi(
    override val id: String, val title: String, val variant: String,
    val valueText: String,
    val deltaText: String?, val deltaTone: Tone,
    val progress: Float?, val goalText: String?, val progressText: String?,
) : SectionUi

data class ListRowUi(
    val title: String, val subtitle: String?, val statusText: String?, val tone: Tone,
    val trailing: String?, val rank: Int?, val raw: Map<String, Any?>,
)

data class ListUi(
    override val id: String, val title: String, val variant: String,
    val rows: List<ListRowUi>, val emptyText: String?,
) : SectionUi

data class ChecklistItemUi(val id: String, val label: String, val done: Boolean, val due: String?, val group: String?)

data class ChecklistGroupUi(val name: String?, val items: List<ChecklistItemUi>)

data class ChecklistUi(
    override val id: String, val title: String, val variant: String,
    val groups: List<ChecklistGroupUi>,
    val doneCount: Int, val totalCount: Int,
    val allowToggle: Boolean, val emptyText: String?,
) : SectionUi {
    val progress: Float get() = if (totalCount == 0) 0f else doneCount.toFloat() / totalCount
}

data class ProposalUi(
    val id: String, val manager: String, val title: String, val body: String,
    val risk: String?, val actionTool: String, val actionSummary: String,
    val actionArgs: Map<String, Any?>,
)

data class ApprovalUi(
    override val id: String, val title: String, val variant: String,
    val proposals: List<ProposalUi>, val showRisk: Boolean, val emptyText: String?,
) : SectionUi

/** A section that could not be built. Shown as a small placeholder; the tester reads `code` and `reason`. */
data class ErrorUi(override val id: String, val code: String, val reason: String, val component: String?) : SectionUi

data class PlacedSection(val ui: SectionUi, val cols: Int)

data class DashboardUi(val workspace: String, val layoutType: String, val layoutCols: Int, val sections: List<PlacedSection>)

class BuildException(message: String) : Exception(message)
