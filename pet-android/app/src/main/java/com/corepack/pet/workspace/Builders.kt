package com.corepack.pet.workspace

import kotlin.math.abs
import kotlin.math.roundToLong

private fun tone(name: Any?): Tone = when ((name as? String)?.lowercase()) {
    "good" -> Tone.GOOD; "warn" -> Tone.WARN; "bad" -> Tone.BAD; else -> Tone.NEUTRAL
}

object StatCardBuilder : ComponentBuilder {
    override fun build(ctx: BuildContext): SectionUi {
        val p = ctx.props
        val v = ctx.payload.value
        val value = v["value"].asDouble() ?: throw BuildException("the data has no numeric value")
        val variant = p["variant"] as? String ?: "plain"
        val format = p["format"] as? String ?: "number"
        val goal = p["goal"].asDouble() ?: v["goal"].asDouble()
        val delta = v["delta"].asDouble()
        val goodDown = p["good_direction"] == "down"
        val label = (v["label"] as? String)?.let { " $it" } ?: ""

        fun deltaTone(d: Double) = when {
            d == 0.0 -> Tone.NEUTRAL
            (d > 0 && !goodDown) || (d < 0 && goodDown) -> Tone.GOOD
            else -> Tone.BAD
        }

        var deltaText: String? = null
        var dTone = Tone.NEUTRAL
        var progress: Float? = null
        var goalText: String? = null
        var progressText: String? = null

        when (variant) {
            "trend" -> if (delta != null) { deltaText = Format.signed(delta, format) + label; dTone = deltaTone(delta) }
            "progress" -> {
                if (goal == null || goal <= 0.0) throw BuildException("the progress variant needs a goal (props.goal or a goal in the data)")
                progress = (value / goal).coerceIn(0.0, 1.0).toFloat()
                goalText = "of ${Format.value(goal, format)}"
                progressText = "${(value / goal * 100).roundToLong()}%"
            }
            "compare" -> {
                if (delta != null) { deltaText = Format.signed(delta, format) + label; dTone = deltaTone(delta) }
                if (goal != null) goalText = "goal ${Format.value(goal, format)}"
            }
        }
        return StatCardUi(ctx.id, p["title"] as String, variant, Format.value(value, format), deltaText, dTone, progress, goalText, progressText)
    }
}

object ListBuilder : ComponentBuilder {
    override fun build(ctx: BuildContext): SectionUi {
        val p = ctx.props
        val variant = p["variant"] as? String ?: "plain"
        val max = (p["max_items"] as? Number)?.toInt() ?: Int.MAX_VALUE
        val rules = p["status_rules"].asList().map { it.asMap() }

        fun statusTone(raw: Any?): Tone {
            if (variant != "status" || rules.isEmpty()) return Tone.NEUTRAL
            val n = raw.asDouble() ?: return Tone.NEUTRAL
            val hit = rules.firstOrNull { n < (it["lt"].asDouble() ?: Double.NEGATIVE_INFINITY) }
            return if (hit == null) Tone.GOOD else tone(hit["tone"])
        }

        val rows = ctx.payload.value["items"].asList().take(max).mapIndexed { i, raw ->
            val r = raw.asMap()
            ListRowUi(
                title = Format.cell(r["title"]) ?: throw BuildException("row ${i + 1} has no title"),
                subtitle = Format.cell(r["subtitle"]),
                statusText = Format.cell(r["status"]),
                tone = statusTone(r["status"]),
                trailing = Format.cell(r["trailing"]),
                rank = if (variant == "ranked") i + 1 else null,
                raw = r,
            )
        }
        return ListUi(ctx.id, p["title"] as String, variant, rows, p["empty_text"] as? String)
    }
}

object ChecklistBuilder : ComponentBuilder {
    override fun build(ctx: BuildContext): SectionUi {
        val p = ctx.props
        val variant = p["variant"] as? String ?: "plain"
        val all = ctx.payload.value["items"].asList().mapIndexed { i, raw ->
            val r = raw.asMap()
            ChecklistItemUi(
                id = r["id"] as? String ?: throw BuildException("item ${i + 1} has no id"),
                label = r["label"] as? String ?: throw BuildException("item ${i + 1} has no label"),
                done = r["done"] as? Boolean ?: throw BuildException("item ${i + 1} has no done flag"),
                due = r["due"] as? String,
                group = r["group"] as? String,
            )
        }
        val shown = if (p["hide_done"] == true) all.filter { !it.done } else all
        val groups = if (variant == "grouped") {
            shown.groupBy { it.group ?: "Other" }.map { (name, items) -> ChecklistGroupUi(name, items) }
        } else listOf(ChecklistGroupUi(null, shown))
        return ChecklistUi(
            ctx.id, p["title"] as String, variant,
            groups = if (shown.isEmpty()) emptyList() else groups,
            doneCount = all.count { it.done }, totalCount = all.size,
            allowToggle = p["allow_toggle"] as? Boolean ?: true,
            emptyText = p["empty_text"] as? String,
        )
    }
}

object ApprovalBuilder : ComponentBuilder {
    override fun build(ctx: BuildContext): SectionUi {
        val p = ctx.props
        val variant = p["variant"] as? String ?: "stack"
        val items = ctx.payload.value["items"].asList().mapIndexed { i, raw ->
            val r = raw.asMap()
            val a = r["action"].asMap()
            ProposalUi(
                id = r["id"] as? String ?: throw BuildException("proposal ${i + 1} has no id"),
                manager = r["manager"] as? String ?: throw BuildException("proposal ${i + 1} has no manager"),
                title = r["title"] as? String ?: throw BuildException("proposal ${i + 1} has no title"),
                body = r["body"] as? String ?: throw BuildException("proposal ${i + 1} has no body"),
                risk = r["risk"] as? String,
                actionTool = a["tool"] as? String ?: throw BuildException("proposal ${i + 1} has no action tool"),
                actionSummary = a["summary"] as? String ?: throw BuildException("proposal ${i + 1} has no action summary"),
                actionArgs = a["args"].asMap(),
            )
        }
        return ApprovalUi(
            ctx.id, p["title"] as String, variant,
            proposals = if (variant == "single") items.take(1) else items,
            showRisk = p["show_risk"] as? Boolean ?: true,
            emptyText = p["empty_text"] as? String,
        )
    }
}

/** Builders the app ships with. A manifest without a builder here is registered manifest-only. */
val DEFAULT_BUILDERS: Map<String, ComponentBuilder> = mapOf(
    "stat_card" to StatCardBuilder,
    "list" to ListBuilder,
    "checklist" to ChecklistBuilder,
    "approval_card" to ApprovalBuilder,
)

fun defaultRegistry(manifests: List<ComponentManifest>): ComponentRegistry {
    val r = ComponentRegistry()
    for (m in manifests) {
        val b = DEFAULT_BUILDERS[m.type]
        if (b != null) r.register(m, b) else r.registerManifestOnly(m)
    }
    return r
}
