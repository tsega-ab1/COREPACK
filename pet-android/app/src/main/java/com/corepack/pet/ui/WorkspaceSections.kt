package com.corepack.pet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corepack.pet.workspace.*

/** What the user can do on a workspace. The screen decides what each one means. */
class WorkspaceActions(
    val onToggle: (itemId: String) -> Unit,
    val onApprove: (ProposalUi) -> Unit,
    val onEdit: (ProposalUi) -> Unit,
    val onReject: (ProposalUi) -> Unit,
)

private val WorkspaceCard = RoundedCornerShape(30.dp)

private fun workspaceTone(t: Tone): Color = when (t) {
    Tone.GOOD -> Color(0xFF1B6B2A)
    Tone.WARN -> Color(0xFF8A5A00)
    Tone.BAD -> Color(0xFFB3261E)
    Tone.NEUTRAL -> Muted
}

/** Draws one section from its ready-made UI model. Nothing here calculates; the workspace core already did. */
@Composable
fun WorkspaceSection(ui: SectionUi, actions: WorkspaceActions, statusOf: (String) -> ProposalStatus?, modifier: Modifier = Modifier) {
    when (ui) {
        is StatCardUi -> WorkspaceStatCard(ui, modifier)
        is ListUi -> WorkspaceList(ui, modifier)
        is ChecklistUi -> WorkspaceChecklist(ui, actions, modifier)
        is ApprovalUi -> WorkspaceApproval(ui, actions, statusOf, modifier)
        is ErrorUi -> WorkspaceError(ui, modifier)
    }
}

@Composable
private fun WorkspaceProgressBar(fraction: Float, color: Color) {
    Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(color.copy(alpha = 0.16f))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(4.dp)).background(color))
    }
}

@Composable
fun WorkspaceStatCard(ui: StatCardUi, modifier: Modifier = Modifier) {
    val tint = Tints.Sky
    Column(modifier.fillMaxWidth().tinted(tint, WorkspaceCard).padding(horizontal = 21.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Txt(ui.title, tint.ink.copy(alpha = 0.7f), 13.sp, weight = FontWeight.SemiBold)
        Txt(ui.valueText, tint.ink, 34.sp, serif = true)
        ui.deltaText?.let { Txt(it, workspaceTone(ui.deltaTone), 13.sp, weight = FontWeight.SemiBold) }
        ui.progress?.let { p ->
            Box(Modifier.padding(top = 6.dp)) { WorkspaceProgressBar(p, tint.ink) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Txt(ui.progressText.orEmpty(), tint.ink, 13.sp, weight = FontWeight.SemiBold)
                Txt(ui.goalText.orEmpty(), tint.ink.copy(alpha = 0.7f), 13.sp)
            }
        }
        if (ui.progress == null) ui.goalText?.let { Txt(it, tint.ink.copy(alpha = 0.7f), 13.sp) }
    }
}

@Composable
fun WorkspaceList(ui: ListUi, modifier: Modifier = Modifier) {
    val compact = ui.variant == "compact"
    Column(modifier.fillMaxWidth().glass(WorkspaceCard).padding(horizontal = 21.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 12.dp)) {
        Txt(ui.title, Ink, 15.sp, weight = FontWeight.SemiBold)
        if (ui.rows.isEmpty()) Txt(ui.emptyText ?: "Nothing to show.", Muted, 14.sp)
        ui.rows.forEach { row ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.rank?.let { Box(Modifier.size(28.dp).clip(CircleShape).background(Tints.Violet.from), contentAlignment = Alignment.Center) { Txt("$it", Tints.Violet.ink, 13.sp, weight = FontWeight.SemiBold) } }
                Column(Modifier.weight(1f)) {
                    Txt(row.title, Ink, 15.sp)
                    if (!compact) row.subtitle?.let { Txt(it, Muted, 12.sp) }
                }
                row.statusText?.let { Txt(it, workspaceTone(row.tone), 15.sp, weight = FontWeight.SemiBold) }
                row.trailing?.let { Txt(it, Muted, 13.sp) }
            }
        }
    }
}

@Composable
fun WorkspaceChecklist(ui: ChecklistUi, actions: WorkspaceActions, modifier: Modifier = Modifier) {
    val tint = Tints.Mint
    Column(modifier.fillMaxWidth().tinted(tint, WorkspaceCard).padding(horizontal = 21.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Txt(ui.title, tint.ink, 15.sp, weight = FontWeight.SemiBold)
            if (ui.variant == "progress" || ui.variant == "grouped") Txt("${ui.doneCount} of ${ui.totalCount}", tint.ink.copy(alpha = 0.7f), 13.sp)
        }
        if (ui.variant == "progress") Box(Modifier.padding(vertical = 6.dp)) { WorkspaceProgressBar(ui.progress, tint.ink) }
        if (ui.groups.isEmpty()) Txt(ui.emptyText ?: "All done.", tint.ink.copy(alpha = 0.7f), 14.sp)
        ui.groups.forEach { g ->
            g.name?.let { Txt(it, tint.ink.copy(alpha = 0.7f), 12.sp, Modifier.padding(top = 8.dp), weight = FontWeight.SemiBold) }
            g.items.forEach { item ->
                val canTick = ui.allowToggle && !item.done
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = canTick) { actions.onToggle(item.id) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.size(24.dp).clip(CircleShape).background(if (item.done) tint.ink else tint.ink.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                        if (item.done) Txt("\u2713", tint.from, 14.sp, weight = FontWeight.Bold)
                    }
                    Column(Modifier.weight(1f)) {
                        Txt(item.label, tint.ink.copy(alpha = if (item.done) 0.55f else 1f), if (ui.variant == "compact") 14.sp else 15.sp)
                        item.due?.let { Txt("Due $it", tint.ink.copy(alpha = 0.7f), 12.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkspaceButton(label: String, onClick: () -> Unit, strong: Boolean = false) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        (if (strong) Modifier.height(40.dp).tinted(Tints.Violet, shape) else Modifier.height(40.dp).glass(shape))
            .clickable(onClickLabel = label, onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(label, if (strong) Tints.Violet.ink else Ink, 13.sp, weight = FontWeight.SemiBold) }
}

@Composable
fun WorkspaceApproval(ui: ApprovalUi, actions: WorkspaceActions, statusOf: (String) -> ProposalStatus?, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Txt(ui.title, Ink, 15.sp, weight = FontWeight.SemiBold)
        if (ui.proposals.isEmpty()) Txt(ui.emptyText ?: "Nothing waiting for you.", Muted, 14.sp)
        ui.proposals.forEach { p ->
            val status = statusOf(p.id) ?: ProposalStatus.PENDING
            val tint = Tints.Peach
            Column(Modifier.fillMaxWidth().tinted(tint, WorkspaceCard).padding(horizontal = 21.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Txt(p.manager, tint.ink.copy(alpha = 0.7f), 12.sp, weight = FontWeight.SemiBold)
                    if (ui.showRisk) p.risk?.let { Txt(it.uppercase(), workspaceTone(when (it) { "high" -> Tone.BAD; "medium" -> Tone.WARN; else -> Tone.GOOD }), 12.sp, weight = FontWeight.Bold) }
                }
                Txt(p.title, tint.ink, 17.sp, serif = true)
                if (ui.variant != "compact") Txt(p.body, tint.ink, 14.sp)
                Txt(p.actionSummary, tint.ink.copy(alpha = 0.7f), 12.sp)
                if (ui.variant == "review") p.actionArgs.forEach { (k, v) -> Txt("$k: $v", tint.ink, 12.sp) }
                when (status) {
                    ProposalStatus.PENDING -> Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WorkspaceButton("Approve", { actions.onApprove(p) }, strong = true)
                        WorkspaceButton("Edit", { actions.onEdit(p) })
                        WorkspaceButton("Reject", { actions.onReject(p) })
                    }
                    ProposalStatus.APPROVED -> Txt("Approved", workspaceTone(Tone.GOOD), 13.sp, weight = FontWeight.SemiBold)
                    ProposalStatus.REJECTED -> Txt("Rejected", Muted, 13.sp)
                }
            }
        }
    }
}

@Composable
fun WorkspaceError(ui: ErrorUi, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().glass(WorkspaceCard).padding(horizontal = 21.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Txt("This section couldn't load", Tints.Rose.ink, 15.sp, weight = FontWeight.SemiBold)
        Txt(ui.reason, Muted, 12.sp)
    }
}
