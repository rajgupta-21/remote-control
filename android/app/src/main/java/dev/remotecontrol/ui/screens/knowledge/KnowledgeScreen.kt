package dev.remotecontrol.ui.screens.knowledge

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.knowledge.chipTypes
import dev.remotecontrol.knowledge.KnowledgeCache
import dev.remotecontrol.knowledge.KnowledgeSource
import dev.remotecontrol.knowledge.StoreKnowledge
import dev.remotecontrol.knowledge.around
import dev.remotecontrol.model.Feature
import dev.remotecontrol.knowledge.filterTypes
import dev.remotecontrol.knowledge.graphHint
import dev.remotecontrol.knowledge.linksOf
import dev.remotecontrol.knowledge.projectsIn
import dev.remotecontrol.knowledge.scopeGraph
import dev.remotecontrol.knowledge.searchNotes
import dev.remotecontrol.knowledge.typeLabel
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KNode
import dev.remotecontrol.model.KSettings
import dev.remotecontrol.model.KType
import dev.remotecontrol.model.NotesProject
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import kotlinx.coroutines.launch
import dev.remotecontrol.ui.components.BottomNav
import dev.remotecontrol.ui.components.ErrorAction
import dev.remotecontrol.ui.components.ErrorState
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.Tab
import dev.remotecontrol.ui.components.animationsOff
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.CancellationException

/** What the Note screen's buttons do; AppNav wires them to sessions, files, designs and the new-session sheet. */
class NoteActions(
    /** Open a chat note's session: the live one, or resume the saved one. */
    val openChat: (KNode) -> Unit = {},
    /** Open a code or note file in the Files tab of the live session [sessionId] (same folder). */
    val openFile: (KNode, sessionId: String) -> Unit = { _, _ -> },
    /** Open a design or board note in the Design tab. */
    val openDesign: (KNode) -> Unit = {},
    /** Start a new session about the note: [prompt] names it and its neighbours. */
    val ask: (KNode, prompt: String) -> Unit = { _, _ -> },
)

/** Where the knowledge tab is: loading, off, offline, failed, empty, or the graph. */
private sealed interface KLoad {
    data object Loading : KLoad
    data class Failed(val message: String) : KLoad
    data object Ready : KLoad
}

/**
 * The Knowledge tab (feature `knowledge`): the whole graph, filters, project scope, "Everything / Around a note", zoom
 * buttons, search and a peek card that opens the Note screen. When the graph is off it offers "Turn on" instead.
 */
@Composable
fun KnowledgeScreen(
    state: AppState,
    onNavigate: (Tab) -> Unit,
    onOpenSettings: () -> Unit,
    actions: NoteActions = NoteActions(),
    source: KnowledgeSource = StoreKnowledge,
    /** Open this note on arrival (from elsewhere in the app); [onOpenNoteDone] clears the request. */
    openNote: String? = null,
    onOpenNoteDone: () -> Unit = {},
    /** Open the note editor for [project]; [id] null = a new note, [title] pre-fills it. */
    onEditNote: (project: String, id: String?, title: String?) -> Unit = { _, _, _ -> },
    /** Library → Boards. */
    onSection: (dev.remotecontrol.ui.screens.LibrarySection) -> Unit = {},
) {
    val online = state.conn is Conn.Online
    val mid = state.machine?.id
    var settings by remember(mid) { mutableStateOf(KnowledgeCache.get(mid)) }
    var graph by remember(mid) { mutableStateOf(KnowledgeCache.graph(mid)) }
    var load by remember(mid) { mutableStateOf<KLoad>(if (graph != null) KLoad.Ready else KLoad.Loading) }
    var reloads by remember { mutableIntStateOf(0) }
    // Written notes need the `notes` feature: an older daemon gets no notes UI at all.
    val notesOn = state.machine?.has(Feature.NOTES) == true
    // Repos of mapped projects need the `codeMap` feature; an older daemon never sends them anyway.
    val reposOn = state.machine?.has(Feature.CODE_MAP) == true
    var noteProjects by remember(mid) { mutableStateOf<List<NotesProject>>(emptyList()) }
    var newProject by remember { mutableStateOf(false) }
    LaunchedEffect(mid, online, reloads) {
        if (!online || mid == null) return@LaunchedEffect
        try {
            val s = source.settings()
            settings = s; KnowledgeCache.put(mid, s)
            if (s.enabled) { val g = source.graph(notes = notesOn, repos = reposOn); graph = g; KnowledgeCache.putGraph(mid, g) }
            if (s.enabled && notesOn) noteProjects = runCatching { source.projects() }.getOrDefault(noteProjects)
            load = KLoad.Ready
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            if (graph == null) load = KLoad.Failed(e.message ?: "Something went wrong")
        }
    }

    // A stack of open notes, so a [[link]] or a connection opens the next note and Back returns.
    var notes by rememberSaveable { mutableStateOf(listOf<String>()) }
    LaunchedEffect(openNote) { if (openNote != null) { notes = listOf(openNote); onOpenNoteDone() } }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var types by rememberSaveable { mutableStateOf(KType.ALL.toSet()) }
    var project by rememberSaveable { mutableStateOf<String?>(null) }
    var aroundMode by rememberSaveable { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var focusAsk by remember { mutableStateOf<String?>(null) }

    val g = graph
    val openId = notes.lastOrNull()
    if (g != null && openId != null) {
        val node = g.nodes.firstOrNull { it.id == openId }
        if (node != null) {
            androidx.activity.compose.BackHandler { notes = notes.dropLast(1) }
            NoteScreen(
                g, node, state, actions,
                onBack = { notes = notes.dropLast(1) },
                onOpenNote = { id -> if (id != openId) notes = notes + id },
                onEverything = { id -> notes = emptyList(); selected = id; aroundMode = false; types = KType.ALL.toSet(); project = null; focusAsk = id },
                notesOn = notesOn, source = source, projects = noteProjects, scopeProject = project, onEdit = onEditNote,
                onChanged = { open ->
                    // the note changed on the computer: fetch the graph again so the next screen is current
                    try {
                        val fresh = source.graph(notes = notesOn, repos = reposOn)
                        graph = fresh; mid?.let { KnowledgeCache.putGraph(it, fresh) }
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { reloads++ }
                    noteProjects = try { source.projects() } catch (e: CancellationException) { throw e } catch (e: Exception) { noteProjects }
                    notes = if (open != null && graph?.nodes?.any { it.id == open } == true) notes.dropLast(1) + open else if (open == null) notes.dropLast(1) else notes
                },
            )
            return
        }
    }

    val shown: KGraph? = remember(g, types, project, aroundMode, selected) {
        g?.let { full ->
            val f = filterTypes(scopeGraph(full, project), types)
            if (!aroundMode) f else {
                val focus = selected?.takeIf { id -> f.nodes.any { it.id == id } } ?: mostLinked(f)
                focus?.let { around(f, it, 2) } ?: f
            }
        }
    }
    val off = settings?.enabled == false

    RcScreen(
        header = {
            Column(Modifier.padding(top = 4.dp)) {
                Row(Modifier.fillMaxWidth().padding(start = Rc.gutter, end = 8.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Library", style = RcType.title22, modifier = Modifier.weight(1f))
                    if (g != null && !off) {
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            ScopePill(project ?: "All projects", { menu = true }, Modifier.testTag("kscope"))
                            DropdownMenu(menu, { menu = false }, containerColor = Rc.raised2) {
                                DropdownMenuItem({ Text("All projects", style = RcType.body13) }, { menu = false; project = null })
                                scopeProjects(g, noteProjects).forEach { p ->
                                    DropdownMenuItem(
                                        { Text(p.name, style = RcType.body13) }, { menu = false; project = p.name },
                                        trailingIcon = if (p.personal) ({ RcIcon(R.drawable.ic_person, tint = Rc.soft, size = 14.dp) }) else null,
                                    )
                                }
                                if (notesOn) DropdownMenuItem({ Text("New personal project…", style = RcType.body13.copy(color = Rc.accentHi)) }, { menu = false; newProject = true }, modifier = Modifier.testTag("knew-project"))
                            }
                        }
                        if (notesOn) {
                            var pick by remember { mutableStateOf(false) }
                            Box {
                                IconBtn(R.drawable.ic_plus, "New note", { project?.let { onEditNote(it, null, null) } ?: run { pick = true } }, Modifier.testTag("knew-note"))
                                DropdownMenu(pick, { pick = false }, containerColor = Rc.raised2) {
                                    Text("Which project?", style = RcType.small11_5, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                                    scopeProjects(g, noteProjects).forEach { p ->
                                        DropdownMenuItem(
                                            { Text(p.name, style = RcType.body13) }, { pick = false; onEditNote(p.name, null, null) },
                                            trailingIcon = if (p.personal) ({ RcIcon(R.drawable.ic_person, tint = Rc.soft, size = 14.dp) }) else null,
                                        )
                                    }
                                    DropdownMenuItem({ Text("New personal project…", style = RcType.body13.copy(color = Rc.accentHi)) }, { pick = false; newProject = true })
                                }
                            }
                        }
                        IconBtn(R.drawable.ic_search, "Search notes", { searching = true })
                    }
                }
                dev.remotecontrol.ui.screens.LibrarySections(dev.remotecontrol.ui.screens.LibrarySection.Knowledge,
                    dev.remotecontrol.ui.screens.librarySections(state.machine).let { if (dev.remotecontrol.ui.screens.LibrarySection.Knowledge in it) it else it + dev.remotecontrol.ui.screens.LibrarySection.Knowledge }, onSection, Modifier.padding(horizontal = Rc.gutter).padding(bottom = 8.dp))
                if (g != null && !off) Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Rc.gutter).padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    chipTypes(notesOn, reposOn).forEach { t ->
                        TypeChip(t, t in types) { types = if (t in types) types - t else types + t }
                    }
                }
            }
        },
        bottom = { BottomNav(Tab.Library, onNavigate) },
    ) {
        when {
            off -> ErrorState(
                "Your knowledge graph is off",
                "Turn it on to see your chats, code and designs as linked notes. It's built and kept on your computer.",
                icon = R.drawable.ic_graph, primary = ErrorAction("Turn on", onOpenSettings), modifier = Modifier.testTag("knowledge-off"),
            )
            g == null && !online -> ErrorState(
                "Not connected", "Connect to your computer to see your knowledge graph — it lives there.",
                icon = R.drawable.ic_graph,
            )
            g == null && load is KLoad.Failed -> ErrorState(
                "Couldn't load the graph", (load as KLoad.Failed).message, icon = R.drawable.ic_graph,
                primary = ErrorAction("Try again") { load = KLoad.Loading; reloads++ },
            )
            g == null -> Text("Loading your notes…", style = RcType.body13.copy(color = Rc.faint), modifier = Modifier.padding(Rc.gutter).testTag("knowledge-loading"))
            g.nodes.isEmpty() -> ErrorState(
                "No notes yet",
                "Open a chat and tap the graph button to add it, or rebuild from your recent chats in Settings → Knowledge graph.",
                icon = R.drawable.ic_graph, primary = ErrorAction("Open settings", onOpenSettings), modifier = Modifier.testTag("knowledge-empty"),
            )
            else -> GraphStage(
                shown ?: g, selected, aroundMode, focusAsk,
                onSelect = { selected = it },
                onMode = { aroundMode = it },
                onFocused = { focusAsk = null },
                onOpen = { id -> notes = listOf(id) },
                onClearFilters = { types = KType.ALL.toSet(); project = null },
            )
        }
    }

    if (newProject) NewProjectDialog(
        onDismiss = { newProject = false },
        onCreate = { name ->
            val made = source.createProject(name)
            noteProjects = runCatching { source.projects() }.getOrDefault(noteProjects)
            project = made
            newProject = false
        },
    )

    if (searching && g != null) SearchSheet(g, onDismiss = { searching = false }) { n ->
        searching = false
        // a note hidden by the filters: show everything so it can be seen
        if (n.type !in types || (project != null && shown?.nodes?.none { it.id == n.id } != false)) { types = KType.ALL.toSet(); project = null }
        if (aroundMode && shown?.nodes?.none { it.id == n.id } != false) aroundMode = false
        selected = n.id
        focusAsk = n.id
    }
}

/** The scope picker's projects: those with notes in the graph plus the computer's note projects (personal ones marked), by name. */
private fun scopeProjects(g: KGraph, listed: List<NotesProject>): List<NotesProject> {
    val byName = listed.associateBy { it.name }
    val names = (projectsIn(g) + listed.map { it.name }).distinct().sortedBy { it.lowercase() }
    return names.map { byName[it] ?: NotesProject(it) }
}

/** Asks for a name and makes a personal project; shows the computer's refusal (name taken, bad name) in the dialog. */
@Composable
private fun NewProjectDialog(onDismiss: () -> Unit, onCreate: suspend (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun create() {
        val n = name.trim()
        if (n.isEmpty() || busy) return
        busy = true; error = null
        scope.launch {
            try { onCreate(n) } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "Couldn't create the project" }
            busy = false
        }
    }
    RcSheet(onDismiss, title = "New personal project") {
        Column(Modifier.padding(horizontal = Rc.gutter).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("A folder for notes that are yours. The AI can read them but never change them.", style = RcType.body12_5.copy(color = Rc.soft))
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.sunken).padding(horizontal = 12.dp, vertical = 11.dp)) {
                if (name.isEmpty()) Text("Project name", style = RcType.body13.copy(color = Rc.faint))
                BasicTextField(name, { name = it }, singleLine = true, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth().testTag("kproject-name"))
            }
            error?.let { Text(it, style = RcType.body12_5.copy(color = Rc.coral)) }
            RcButton(if (busy) "Creating…" else "Create project", enabled = name.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth().testTag("kproject-create")) { create() }
        }
    }
}

/** The best-linked note: the centre of "Around a note" when nothing is selected. */
private fun mostLinked(g: KGraph): String? {
    if (g.nodes.isEmpty()) return null
    val deg = HashMap<String, Int>()
    g.edges.forEach { deg.merge(it.from, 1, Int::plus); deg.merge(it.to, 1, Int::plus) }
    return g.nodes.maxByOrNull { deg[it.id] ?: 0 }?.id
}

@Composable
private fun GraphStage(
    g: KGraph,
    selected: String?,
    aroundMode: Boolean,
    focusAsk: String?,
    onSelect: (String?) -> Unit,
    onMode: (Boolean) -> Unit,
    onFocused: () -> Unit,
    onOpen: (String) -> Unit,
    onClearFilters: () -> Unit,
) {
    val view = rememberGraphViewState(g)
    LaunchedEffect(view, focusAsk) { if (focusAsk != null && focusAsk in view.index) { view.focus(focusAsk); onFocused() } }
    val sel = selected?.let { id -> g.nodes.firstOrNull { it.id == id } }
    Box(Modifier.fillMaxSize().testTag("knowledge-graph")) {
        if (g.nodes.isEmpty()) {
            ErrorState(
                "Nothing matches", "No notes of these types in this project.", icon = R.drawable.ic_filter,
                primary = ErrorAction("Show everything", onClearFilters),
            )
        } else GraphView(view, selected = sel?.id, onTap = onSelect, modifier = Modifier.fillMaxSize())
        OverlaySwitch(listOf("Everything", "Around a note"), if (aroundMode) 1 else 0, Modifier.align(Alignment.TopCenter).padding(top = 8.dp).testTag("kmode")) { onMode(it == 1) }
        Column(Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            MapButton(R.drawable.ic_plus, "Zoom in") { view.zoomBy(1.2f) }
            MapButton(R.drawable.ic_minus, "Zoom out") { view.zoomBy(1 / 1.2f) }
            MapButton(R.drawable.ic_center, "Recenter") { view.recenter() }
        }
        if (sel == null && g.nodes.isNotEmpty()) Text(
            graphHint(g.nodes.size, g.edges.size), style = RcType.small11_5.copy(color = Rc.faint),
            modifier = Modifier.align(Alignment.BottomStart).padding(12.dp).testTag("khint"),
        )
        val reduced = animationsOff()
        AnimatedVisibility(
            sel != null, modifier = Modifier.align(Alignment.BottomCenter),
            enter = if (reduced) fadeIn(tween(0)) else fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 6 },
            exit = if (reduced) fadeOut(tween(0)) else fadeOut(tween(180)) + slideOutVertically(tween(180)) { it / 6 },
        ) {
            // keep showing the last note while it slides away
            var last by remember { mutableStateOf(sel) }
            if (sel != null) last = sel
            last?.let { n -> PeekCard(n, linksOf(g, n.id).size) { onOpen(n.id) } }
        }
    }
}

@Composable
private fun PeekCard(n: KNode, links: Int, onOpen: () -> Unit) {
    Row(
        Modifier.padding(12.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Rc.raised).border(1.dp, Rc.hair, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp).testTag("kpeek"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TypeDot(n.type, 12.dp)
        Column(Modifier.weight(1f)) {
            Text(n.label, style = RcType.head14, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${typeLabel(n.type)} · $links link${if (links == 1) "" else "s"}", style = RcType.body12_5.copy(color = Rc.soft))
        }
        Text(
            "Open note", style = RcType.label13.copy(color = Rc.accentHi),
            modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Rc.accentWash).clickable(onClick = onOpen).padding(horizontal = 10.dp, vertical = 8.dp),
        )
    }
}

/** Type to find a note; picking one selects it on the graph. */
@Composable
private fun SearchSheet(g: KGraph, onDismiss: () -> Unit, onPick: (KNode) -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    RcSheet(onDismiss, title = "Find a note") {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.sunken).padding(horizontal = 12.dp, vertical = 11.dp)) {
            if (q.isEmpty()) Text("Note, file or decision…", style = RcType.body13.copy(color = Rc.faint))
            BasicTextField(q, { q = it }, singleLine = true, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("ksearch"))
        }
        val hits = remember(g, q) { searchNotes(g, q) }
        if (q.isNotBlank() && hits.isEmpty()) Text("No notes match “${q.trim()}”.", style = RcType.body13.copy(color = Rc.faint), modifier = Modifier.padding(top = 14.dp))
        Column(Modifier.padding(top = 6.dp)) {
            hits.forEachIndexed { i, n ->
                GroupItem(
                    n.label, subtitle = listOfNotNull(typeLabel(n.type), n.project).joinToString(" · "), divider = i > 0,
                    leading = { TypeDot(n.type, 10.dp) }, onClick = { onPick(n) }, modifier = Modifier.padding(horizontal = 0.dp),
                )
            }
        }
    }
}

/** True when the computer can do knowledge and it is on (the session top bar's "Add to graph"). */
fun knowledgeOn(state: AppState, settings: KSettings?): Boolean =
    state.machine?.has(dev.remotecontrol.model.Feature.KNOWLEDGE) == true && settings?.enabled == true
