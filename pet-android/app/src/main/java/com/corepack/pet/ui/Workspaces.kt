package com.corepack.pet.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.corepack.pet.ChatActivity
import com.corepack.pet.PetStores
import com.corepack.pet.workspace.*
import com.assistance.business.model.BusinessDashboardData
import com.assistance.business.ui.BusinessModule
import com.assistance.business.ui.BusinessScreen
import com.assistance.business.ui.BusinessTheme
import com.assistance.business.ui.BusinessUiState
import com.assistance.education.model.EducationDashboardData
import com.assistance.education.ui.EducationModule
import com.assistance.education.ui.EducationScreen
import com.assistance.education.ui.EducationTheme
import com.assistance.education.ui.EducationUiState
import com.assistance.agriculture.model.AgricultureDashboardData
import com.assistance.agriculture.ui.AgricultureModule
import com.assistance.agriculture.ui.AgricultureScreen
import com.assistance.agriculture.ui.AgricultureUiState
import com.assistance.healthcare.model.HealthcareDashboardData
import com.assistance.healthcare.ui.HealthcareScreen
import com.assistance.healthcare.ui.HealthcareUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val WORKSPACE_EDITABLE_KEYS = listOf("text", "message", "body", "title")

private data class WorkspaceKind(
    val id: String,
    val title: String,
    val description: String,
    val icon: String,
    val tint: Tint
)

private val WORKSPACE_KINDS = listOf(
    WorkspaceKind("business", "Business", "Sales, inventory, customers, finance and analytics", "▦", Tints.Sky),
    WorkspaceKind("education", "Education", "Courses, assignments, notes and research", "✦", Tints.Violet),
    WorkspaceKind("agriculture", "Agriculture", "Farms, crops, weather, soil and markets", "♧", Tints.Mint),
    WorkspaceKind("healthcare", "Healthcare", "Records, laboratory, medication and care", "✚", Tints.Rose),
)

/** Favorites are small UI preferences and stay on this phone; no server account is required. */
private object WorkspaceFavoritesStore {
    private const val PREFS = "corepack_workspace_preferences"
    private const val KEY = "favorite_workspace_ids"

    fun read(context: Context): Set<String> = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getStringSet(KEY, mutableSetOf())?.toSet() ?: emptySet()

    fun write(context: Context, favorites: Set<String>) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putStringSet(KEY, favorites.toMutableSet()).apply()
    }
}

/** The user's workspace directory, specialist workspaces and saved AI-created dashboards. */
@Composable
fun WorkspacesScreen(tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var selectedKind by remember { mutableStateOf<String?>(null) }
    var openId by remember { mutableStateOf(WorkspaceHub.openRequest.also { WorkspaceHub.openRequest = null }) }
    var drawerOpen by remember { mutableStateOf(false) }
    var favorites by remember { mutableStateOf(WorkspaceFavoritesStore.read(ctx)) }
    val savedBoards = remember(tick, openId) { WorkspaceHub.store(ctx).list() }

    LaunchedEffect(tick) {
        WorkspaceHub.openRequest?.let { openId = it; selectedKind = null; WorkspaceHub.openRequest = null }
    }

    fun toggleFavorite(id: String) {
        favorites = if (id in favorites) favorites - id else favorites + id
        WorkspaceFavoritesStore.write(ctx, favorites)
    }

    fun selectWorkspace(id: String) {
        selectedKind = id
        openId = null
        drawerOpen = false
    }

    BackHandler(enabled = drawerOpen || selectedKind != null || openId != null) {
        when {
            drawerOpen -> drawerOpen = false
            selectedKind != null -> selectedKind = null
            openId != null -> openId = null
        }
    }

    Box(Modifier.fillMaxSize()) {
        when {
            selectedKind == "business" -> BusinessDestination(
                isFavorite = "business" in favorites,
                onToggleFavorite = { toggleFavorite("business") },
                onMenu = { drawerOpen = true }, context = ctx
            )
            selectedKind == "education" -> EducationDestination(
                isFavorite = "education" in favorites,
                onToggleFavorite = { toggleFavorite("education") },
                onMenu = { drawerOpen = true }, context = ctx
            )
            selectedKind == "agriculture" -> AgricultureDestination(
                isFavorite = "agriculture" in favorites,
                onToggleFavorite = { toggleFavorite("agriculture") },
                onMenu = { drawerOpen = true }, context = ctx
            )
            selectedKind == "healthcare" -> HealthcareDestination(
                isFavorite = "healthcare" in favorites,
                onToggleFavorite = { toggleFavorite("healthcare") },
                onMenu = { drawerOpen = true }, context = ctx
            )
            openId != null -> Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 21.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    GlassButton("Back to workspaces", { openId = null }) { BackIcon() }
                    Txt(savedBoards.firstOrNull { it.id == openId }?.name ?: "Workspace", Ink, 21.sp, serif = true, maxLines = 1)
                    Spacer(Modifier.weight(1f))
                    GlassButton("Open workspace menu", { drawerOpen = true }) { Txt("☰", Ink, 20.sp, weight = FontWeight.SemiBold) }
                }
                WorkspaceView(openId!!, tick)
            }
            else -> WorkspaceDirectory(
                savedBoards = savedBoards,
                favorites = favorites,
                onBack = onBack,
                onOpenMenu = { drawerOpen = true },
                onOpenKind = ::selectWorkspace,
                onToggleFavorite = ::toggleFavorite,
                onOpenSaved = { openId = it }
            )
        }

        if (drawerOpen) {
            WorkspaceNavigationDrawer(
                favorites = favorites,
                savedBoards = savedBoards,
                onClose = { drawerOpen = false },
                onSelectWorkspace = ::selectWorkspace,
                onOpenSaved = { openId = it; selectedKind = null; drawerOpen = false },
                onToggleFavorite = ::toggleFavorite
            )
        }
    }
}

@Composable
private fun WorkspaceDirectory(
    savedBoards: List<WorkspaceSummary>,
    favorites: Set<String>,
    onBack: () -> Unit,
    onOpenMenu: () -> Unit,
    onOpenKind: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onOpenSaved: (String) -> Unit
) {
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 21.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            GlassButton("Back", onBack) { BackIcon() }
            Txt("Workspaces", Ink, 22.sp, serif = true)
            Spacer(Modifier.weight(1f))
            GlassButton("Open workspace menu", onOpenMenu) { Txt("☰", Ink, 20.sp, weight = FontWeight.SemiBold) }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 21.dp, end = 21.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(Modifier.padding(bottom = 4.dp)) {
                    Txt("Choose your workspace", Ink, 25.sp, serif = true)
                    Txt("Focused tools and an AI assistant for the work you do.", Muted, 14.sp, Modifier.padding(top = 4.dp))
                }
            }
            item { Txt("EXPLORE", Muted, 11.sp, weight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
            items(WORKSPACE_KINDS, key = { it.id }) { kind ->
                WorkspaceDirectoryCard(
                    kind = kind,
                    isFavorite = kind.id in favorites,
                    onOpen = { onOpenKind(kind.id) },
                    onToggleFavorite = { onToggleFavorite(kind.id) }
                )
            }
            if (savedBoards.isNotEmpty()) {
                item {
                    Column(Modifier.padding(top = 10.dp, bottom = 2.dp)) {
                        Txt("MY WORKSPACES", Muted, 11.sp, weight = FontWeight.Bold)
                        Txt("Dashboards created with COREPACK", Ink, 17.sp, weight = FontWeight.SemiBold, modifier = Modifier.padding(top = 3.dp))
                    }
                }
                items(savedBoards, key = { "saved-${it.id}" }) { board ->
                    SavedWorkspaceDirectoryCard(
                        board = board,
                        isFavorite = "custom:${board.id}" in favorites,
                        onOpen = { onOpenSaved(board.id) },
                        onToggleFavorite = { onToggleFavorite("custom:${board.id}") }
                    )
                }
            } else {
                item {
                    EmptyCard("No custom dashboards yet. Ask COREPACK to build a workspace for a project, business or personal goal.")
                }
            }
        }
    }
}

@Composable
private fun WorkspaceDirectoryCard(
    kind: WorkspaceKind,
    isFavorite: Boolean,
    onOpen: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().tinted(kind.tint, RoundedCornerShape(26.dp))
            .clickable(onClick = onOpen)
            .padding(start = 18.dp, end = 12.dp, top = 16.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        Box(
            Modifier.size(48.dp).background(Color.White.copy(alpha = .48f), RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) { Txt(kind.icon, kind.tint.ink, 25.sp, weight = FontWeight.Bold) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Txt(kind.title, kind.tint.ink, 19.sp, weight = FontWeight.Bold)
            Txt(kind.description, kind.tint.ink.copy(alpha = .82f), 12.sp, maxLines = 2)
        }
        Box(
            Modifier.size(42.dp).clickable(onClickLabel = if (isFavorite) "Remove ${kind.title} from favorites" else "Star ${kind.title}", onClick = onToggleFavorite),
            contentAlignment = Alignment.Center
        ) { Txt(if (isFavorite) "★" else "☆", kind.tint.ink, 27.sp, weight = FontWeight.Bold) }
    }
}


@Composable
private fun SavedWorkspaceDirectoryCard(
    board: WorkspaceSummary,
    isFavorite: Boolean,
    onOpen: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().tinted(Tints.Mint, RoundedCornerShape(24.dp))
            .padding(start = 18.dp, end = 10.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f).clickable(onClick = onOpen), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Txt(board.name, Tints.Mint.ink, 18.sp, serif = true)
            Txt("${board.sections} sections", Tints.Mint.ink.copy(alpha = .78f), 13.sp)
        }
        Box(
            Modifier.size(42.dp).clickable(
                onClickLabel = if (isFavorite) "Remove ${board.name} from favorites" else "Star ${board.name}",
                onClick = onToggleFavorite
            ),
            contentAlignment = Alignment.Center
        ) { Txt(if (isFavorite) "★" else "☆", Tints.Mint.ink, 27.sp, weight = FontWeight.Bold) }
    }
}

@Composable
private fun SavedWorkspaceDrawerRow(
    board: WorkspaceSummary,
    isFavorite: Boolean,
    onOpen: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).padding(start = 10.dp, end = 5.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(35.dp).background(Tints.Mint.from.copy(alpha = .72f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center
        ) { Txt("▤", Tints.Mint.ink, 19.sp) }
        Column(Modifier.weight(1f).padding(start = 10.dp).clickable(onClick = onOpen), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(board.name, Ink, 14.sp, weight = FontWeight.SemiBold, maxLines = 1)
            Txt("${board.sections} sections", Muted, 10.sp, maxLines = 1)
        }
        Box(
            Modifier.size(42.dp).clickable(
                onClickLabel = if (isFavorite) "Unstar ${board.name}" else "Star ${board.name}",
                onClick = onToggleFavorite
            ),
            contentAlignment = Alignment.Center
        ) { Txt(if (isFavorite) "★" else "☆", if (isFavorite) Color(0xFFE4A82E) else Muted, 24.sp, weight = FontWeight.Bold) }
    }
}

@Composable
private fun WorkspaceNavigationDrawer(
    favorites: Set<String>,
    savedBoards: List<WorkspaceSummary>,
    onClose: () -> Unit,
    onSelectWorkspace: (String) -> Unit,
    onOpenSaved: (String) -> Unit,
    onToggleFavorite: (String) -> Unit
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Row(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxHeight().fillMaxWidth(.84f).widthIn(max = 330.dp)
                    .background(Paper).windowInsetsPadding(WindowInsets.systemBars)
                    .padding(horizontal = 20.dp, vertical = 18.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Txt("Workspaces", Ink, 24.sp, serif = true)
                        Txt("Your tools, your way", Muted, 12.sp)
                    }
                    GlassButton("Close workspace menu", onClose) { Txt("×", Ink, 27.sp) }
                }
                LazyColumn(
                    Modifier.fillMaxSize().padding(top = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                    contentPadding = PaddingValues(bottom = 20.dp)
                ) {
                    item { Txt("FAVORITES", Muted, 11.sp, weight = FontWeight.Bold, modifier = Modifier.padding(bottom = 3.dp)) }
                    val favoriteKinds = WORKSPACE_KINDS.filter { it.id in favorites }
                    val favoriteBoards = savedBoards.filter { "custom:${it.id}" in favorites }
                    if (favoriteKinds.isEmpty() && favoriteBoards.isEmpty()) {
                        item {
                            Txt("Star a workspace to keep it here for quick access.", Muted, 13.sp, Modifier.padding(vertical = 8.dp))
                        }
                    } else {
                        items(favoriteKinds, key = { "fav-${it.id}" }) { kind ->
                            WorkspaceDrawerRow(kind, true, { onSelectWorkspace(kind.id) }, { onToggleFavorite(kind.id) })
                        }
                        items(favoriteBoards, key = { "fav-custom-${it.id}" }) { board ->
                            SavedWorkspaceDrawerRow(
                                board = board,
                                isFavorite = true,
                                onOpen = { onOpenSaved(board.id) },
                                onToggleFavorite = { onToggleFavorite("custom:${board.id}") }
                            )
                        }
                    }
                    item { Txt("ALL WORKSPACES", Muted, 11.sp, weight = FontWeight.Bold, modifier = Modifier.padding(top = 16.dp, bottom = 3.dp)) }
                    items(WORKSPACE_KINDS, key = { "all-${it.id}" }) { kind ->
                        WorkspaceDrawerRow(kind, kind.id in favorites, { onSelectWorkspace(kind.id) }, { onToggleFavorite(kind.id) })
                    }
                    if (savedBoards.isNotEmpty()) {
                        item { Txt("MY DASHBOARDS", Muted, 11.sp, weight = FontWeight.Bold, modifier = Modifier.padding(top = 16.dp, bottom = 3.dp)) }
                        items(savedBoards, key = { "drawer-saved-${it.id}" }) { board ->
                            SavedWorkspaceDrawerRow(
                                board = board,
                                isFavorite = "custom:${board.id}" in favorites,
                                onOpen = { onOpenSaved(board.id) },
                                onToggleFavorite = { onToggleFavorite("custom:${board.id}") }
                            )
                        }
                    }
                }
            }
            Box(
                Modifier.weight(1f).fillMaxHeight().background(Color.Black.copy(alpha = .34f)).clickable(onClick = onClose)
            )
        }
    }
}

@Composable
private fun WorkspaceDrawerRow(
    kind: WorkspaceKind,
    isFavorite: Boolean,
    onOpen: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onOpen).padding(start = 10.dp, end = 5.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(35.dp).background(kind.tint.from.copy(alpha = .72f), RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
            Txt(kind.icon, kind.tint.ink, 19.sp, weight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Txt(kind.title, Ink, 14.sp, weight = FontWeight.SemiBold)
            Txt(kind.description, Muted, 10.sp, maxLines = 1)
        }
        Box(Modifier.size(42.dp).clickable(onClickLabel = if (isFavorite) "Unstar ${kind.title}" else "Star ${kind.title}", onClick = onToggleFavorite), contentAlignment = Alignment.Center) {
            Txt(if (isFavorite) "★" else "☆", if (isFavorite) Color(0xFFE4A82E) else Muted, 24.sp, weight = FontWeight.Bold)
        }
    }
}

@Composable
private fun BusinessDestination(isFavorite: Boolean, onToggleFavorite: () -> Unit, onMenu: () -> Unit, context: Context) {
    BusinessTheme {
        BusinessScreen(
            state = BusinessUiState.Ready(BusinessDashboardData(assistantAvailable = true)),
            onMenuClick = onMenu,
            isFavorite = isFavorite,
            onToggleFavorite = onToggleFavorite,
            onOpenModule = { openWorkspaceAssistant(context, "Business", it.title, it.title.contains("AI Assistant")) }
        )
    }
}

@Composable
private fun EducationDestination(isFavorite: Boolean, onToggleFavorite: () -> Unit, onMenu: () -> Unit, context: Context) {
    EducationTheme {
        EducationScreen(
            state = EducationUiState.Ready(EducationDashboardData(learningAssistantAvailable = true)),
            onMenuClick = onMenu,
            isFavorite = isFavorite,
            onToggleFavorite = onToggleFavorite,
            onOpenModule = { openWorkspaceAssistant(context, "Education", it.title, it.title.contains("AI Assistant")) }
        )
    }
}

@Composable
private fun AgricultureDestination(isFavorite: Boolean, onToggleFavorite: () -> Unit, onMenu: () -> Unit, context: Context) {
    AgricultureScreen(
        state = AgricultureUiState.Ready(AgricultureDashboardData(agronomyAssistantAvailable = true)),
        onMenuClick = onMenu,
        isFavorite = isFavorite,
        onToggleFavorite = onToggleFavorite,
        onOpenModule = { openWorkspaceAssistant(context, "Agriculture", it.title, it.title.contains("Assistant")) }
    )
}

@Composable
private fun HealthcareDestination(isFavorite: Boolean, onToggleFavorite: () -> Unit, onMenu: () -> Unit, context: Context) {
    HealthcareScreen(
        state = HealthcareUiState.Ready(HealthcareDashboardData(assistantAvailable = true)),
        onMenuClick = onMenu,
        onSaveWorkspaceClick = onToggleFavorite,
        isFavorite = isFavorite,
        onOpenAssistant = { openWorkspaceAssistant(context, "Healthcare", "Health AI Assistant", true) },
        onOpenModule = { openWorkspaceAssistant(context, "Healthcare", it, false) }
    )
}

private fun openWorkspaceAssistant(context: Context, domain: String, module: String, isAssistant: Boolean) {
    val prompt = buildString {
        append("I'm using the ").append(domain).append(" workspace. ")
        if (isAssistant) append("Act as my specialised ").append(domain.lowercase()).append(" assistant. ")
        else append("Help me use the ").append(module).append(" module. ")
        append("Guide me through the next steps and ask for the real information or data source needed. ")
        append("Do not invent records, measurements, financial values, weather, course progress, or personal data.")
        if (domain == "Healthcare") append(" Do not diagnose or replace a qualified healthcare professional; handle patient information carefully.")
    }
    context.startActivity(Intent(context, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_INITIAL_PROMPT, prompt))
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
