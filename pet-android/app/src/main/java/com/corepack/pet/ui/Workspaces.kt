package com.corepack.pet.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.corepack.pet.PetStores
import com.corepack.pet.workspace.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val WORKSPACE_EDITABLE_KEYS = listOf("text", "message", "body", "title")

/** The user's workspaces: a list, and each one drawn from its saved dashboard with live data. */
@Composable
fun WorkspacesScreen(tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var openId by remember { mutableStateOf(WorkspaceHub.openRequest.also { WorkspaceHub.openRequest = null }) }
    LaunchedEffect(tick) { WorkspaceHub.openRequest?.let { openId = it; WorkspaceHub.openRequest = null } }
    BackHandler(enabled = openId != null) { openId = null }
    val list = remember(tick, openId) { WorkspaceHub.store(ctx).list() }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 21.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassButton("Back", { if (openId != null) openId = null else onBack() }) { BackIcon() }
            Txt(list.firstOrNull { it.id == openId }?.name ?: "Workspaces", Ink, 21.sp, serif = true)
        }
        val id = openId
        if (id != null) {
            WorkspaceView(id, tick)
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(21.dp, 8.dp, 21.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (list.isEmpty()) item { EmptyCard("No workspaces yet. Turn on Workspaces under Tools, then ask the pet, for example: help me track my spice shop.") }
                items(list.size) { i ->
                    val w = list[i]
                    Column(Modifier.fillMaxWidth().tinted(Tints.Mint, RoundedCornerShape(30.dp)).clickable { openId = w.id }.padding(horizontal = 21.dp, vertical = 16.dp)) {
                        Txt(w.name, Tints.Mint.ink, 21.sp, serif = true)
                        Txt("${w.sections} sections", Tints.Mint.ink, 14.sp, Modifier.padding(top = 2.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkspaceView(id: String, tick: Int) {
    val ctx = LocalContext.current
    val env = remember { WorkspaceHub.env(ctx) }
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var dash by remember { mutableStateOf<DashboardUi?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirming by remember { mutableStateOf<ProposalUi?>(null) }
    var editing by remember { mutableStateOf<ProposalUi?>(null) }

    LaunchedEffect(id, version, tick) {
        dash = withContext(Dispatchers.IO) { env.store.load(id)?.let { DashboardEngine(env.contract.registry(), env.source).render(it) } }
    }
    val d = dash
    if (d == null) { Txt("Loading", Muted, 14.sp, Modifier.padding(21.dp)); return }

    val proposals = d.sections.map { it.ui }.filterIsInstance<ApprovalUi>().flatMap { it.proposals }
    val gate = remember(d) { ApprovalGate(ToolActionExecutor { WorkspaceHub.rawTools(ctx) }, proposals) }

    fun approve(p: ProposalUi, confirmed: Boolean) {
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                gate.approve(p.id, confirmed).also { if (it == ApproveResult.Executed) env.proposals.mark(p.id, StoredStatus.APPROVED) }
            }
            when (r) {
                ApproveResult.Executed -> { message = "Done: ${p.actionSummary}"; version++ }
                is ApproveResult.NeedsConfirmation -> confirming = p
                is ApproveResult.Failed -> message = "Could not run it: ${r.message}"
                else -> {}
            }
        }
    }
    val actions = WorkspaceActions(
        onToggle = { itemId ->
            val n = itemId.removePrefix("t").toLongOrNull()
            if (n != null) scope.launch { withContext(Dispatchers.IO) { PetStores.tasks(ctx).complete(n) }; version++ }
        },
        onApprove = { approve(it, false) },
        onEdit = { p ->
            if (WORKSPACE_EDITABLE_KEYS.none { p.actionArgs[it] is String }) message = "This action has no text to edit." else editing = p
        },
        onReject = { p -> scope.launch { withContext(Dispatchers.IO) { gate.reject(p.id); env.proposals.mark(p.id, StoredStatus.REJECTED) }; version++ } },
    )

    Column(Modifier.fillMaxSize()) {
        message?.let { Txt(it, Tints.Violet.ink, 13.sp, Modifier.padding(horizontal = 21.dp, vertical = 4.dp).clickable { message = null }) }
        LazyVerticalGrid(
            columns = GridCells.Fixed(d.layoutCols),
            contentPadding = PaddingValues(21.dp, 8.dp, 21.dp, 32.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(d.sections, key = { it.ui.id }, span = { GridItemSpan(minOf(it.cols, d.layoutCols)) }) { placed ->
                WorkspaceSection(placed.ui, actions, { pid -> gate.status(pid) })
            }
        }
    }

    confirming?.let { p ->
        Dialog(onDismissRequest = { confirming = null }) {
            Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(30.dp)).padding(21.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Txt("Run this high-risk action?", Ink, 17.sp, serif = true)
                Txt("${p.title}\n${p.actionSummary}", Muted, 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WorkspaceDialogButton("Run it", true) { confirming = null; approve(p, true) }
                    WorkspaceDialogButton("Cancel", false) { confirming = null }
                }
            }
        }
    }

    editing?.let { p ->
        val key = WORKSPACE_EDITABLE_KEYS.first { p.actionArgs[it] is String }
        var draft by remember(p.id) { mutableStateOf(p.actionArgs[key] as String) }
        Dialog(onDismissRequest = { editing = null }) {
            Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(30.dp)).padding(21.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Txt("Edit before approving", Ink, 17.sp, serif = true)
                BasicTextField(draft, { draft = it }, Modifier.fillMaxWidth().background(Ink.copy(alpha = 0.06f), RoundedCornerShape(16.dp)).padding(14.dp), textStyle = TextStyle(color = Ink, fontSize = 15.sp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WorkspaceDialogButton("Save", true) {
                        scope.launch { withContext(Dispatchers.IO) { gate.edit(p.id, mapOf(key to draft)); env.proposals.updateArgs(p.id, mapOf(key to draft)) }; editing = null; version++ }
                    }
                    WorkspaceDialogButton("Cancel", false) { editing = null }
                }
            }
        }
    }
}

@Composable
private fun WorkspaceDialogButton(label: String, strong: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        (if (strong) Modifier.tinted(Tints.Violet, shape) else Modifier.glass(shape)).clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(label, if (strong) Tints.Violet.ink else Ink, 13.sp, weight = FontWeight.SemiBold) }
}
