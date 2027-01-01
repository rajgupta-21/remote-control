package dev.remotecontrol.ui.screens

import dev.remotecontrol.ui.components.Chip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.net.RcException
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.BottomNav
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.components.Segmented
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.components.StatusWord
import dev.remotecontrol.ui.components.DeltaText
import dev.remotecontrol.ui.components.TabHeader
import dev.remotecontrol.ui.components.statusWord
import dev.remotecontrol.ui.components.Tab
import dev.remotecontrol.ui.sessionFacts
import dev.remotecontrol.ui.sessionMeta
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import androidx.compose.runtime.remember
import java.io.File
import kotlinx.coroutines.launch

@Composable
fun SessionsScreen(
    state: AppState, onOpen: (String) -> Unit, onNew: () -> Unit, onNavigate: (Tab) -> Unit, worktrees: WorktreeSource = StoreWorktrees,
    /** Active segment shown as a board (columns) instead of a list; remembered in Prefs by the caller. */
    board: Boolean = false,
    onBoardChange: (Boolean) -> Unit = {},
) {
    var kept by remember { mutableStateOf<List<dev.remotecontrol.model.KeptWorktree>>(emptyList()) }
    var finishing by remember { mutableStateOf<dev.remotecontrol.model.KeptWorktree?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var tabSaved by rememberSaveable { mutableIntStateOf(0) }
    /** The Scheduled filter only on computers that run schedules (an old daemon shows the first three). */
    val hasSchedules = state.machine?.has(dev.remotecontrol.model.Feature.SCHEDULES) == true
    val filters = SessionFilter.entries.filter { it != SessionFilter.Scheduled || hasSchedules }
    val tab = if (tabSaved >= filters.size) 0 else tabSaved
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(tab) { if (tab == 1) Store.launch("Couldn't load the saved sessions") { Store.listSaved() } }
    LaunchedEffect(tab, reload) { if (tab == 2) kept = runCatching { worktrees.list() }.getOrDefault(kept) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    finishing?.let { k ->
        EndSessionSheet(k.info, title = "Finish worktree", onDismiss = { finishing = null }, onPick = { pick ->
            finishing = null
            if (pick != "keep") scope.launch {
                try { worktrees.finish(k.path, pick) } catch (e: Exception) { Store.fail("Couldn't finish the worktree", e) }
                reload++
            }
        })
    }
    val q = query.trim()
    fun match(vararg s: String) = q.isEmpty() || s.any { it.contains(q, ignoreCase = true) }
    val live = state.sessions.values.map { it.summary }.filter { it.state != SessionState.ended && match(it.title, it.project) }.sortedByDescending { it.updatedAt }
    val ended = state.sessions.values.map { it.summary }.filter { it.state == SessionState.ended && match(it.title, it.project) }.sortedByDescending { it.updatedAt }
    val wtSessions = state.sessions.values.map { it.summary }.filter { it.worktree != null && match(it.title, it.project) }.sortedByDescending { it.updatedAt }
    val saved = state.saved.filter { match(it.title, it.cwd) }
    /** The board also shows ended sessions (its Finished column). */
    val boardSessions = state.sessions.values.map { it.summary }.filter { match(it.title, it.project) }

    RcScreen(
        onRefresh = { runCatching { Store.listSaved() }; if (tab == 2) kept = runCatching { worktrees.list() }.getOrDefault(kept) },
        header = {
            TabHeader("Sessions") {
                    if (tab == 0) IconBtn(if (board) R.drawable.ic_list else R.drawable.ic_kanban, if (board) "Show as list" else "Show as board",
                        { onBoardChange(!board) }, Modifier.testTag("board-toggle"))
                    IconBtn(R.drawable.ic_plus, "New session", onNew)
            }
            Column(Modifier.padding(horizontal = Rc.gutter).padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Rc.raised).padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RcIcon(R.drawable.ic_search, tint = Rc.faint, size = 14.dp)
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) Text("Search titles and projects", style = RcType.body13.copy(color = Rc.faint))
                        BasicTextField(query, { query = it }, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent), singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("sessions-search"))
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).testTag("sessions-filters"), horizontalArrangement = Arrangement.spacedBy(Rc.space.s)) {
                    filters.forEachIndexed { i, f ->
                        val label = when (f) { SessionFilter.Active -> "Active ${live.size}"; else -> f.label }
                        Chip(label, Modifier.testTag("filter-${f.name}"), selected = i == tab) { tabSaved = i }
                    }
                }
            }
        },
        bottom = { BottomNav(Tab.Sessions, onNavigate) },
    ) {
        if (tab == 1) { AllSessionsPane(query, onOpen); return@RcScreen }
        if (tab == 0 && board) { SessionBoard(boardSessions, onOpen); return@RcScreen }
        if (filters.getOrNull(tab) == SessionFilter.Scheduled) {
            val ran = scheduledSessions(state.sessions.values.map { it.summary }.filter { match(it.title, it.project) })
            LazyColumn(Modifier.fillMaxSize()) {
                if (ran.isEmpty()) item { EmptyState(if (q.isEmpty()) "No sessions started by a schedule yet." else "Nothing matches “$q”.", icon = R.drawable.ic_clock) }
                ran.groupBy { it.project }.forEach { (project, list) ->
                    item { SectionTitle(project) }
                    item {
                        Group {
                            list.forEachIndexed { i, s ->
                                GroupItem(s.title, subtitle = sessionFacts(s), divider = i > 0, leading = { StatusDot(s.state) },
                                    trailing = { s.schedule?.let { ScheduleTagChip(it.name) }; if (statusWord(s.state) != null) StatusWord(s.state) else DeltaText(s.added, s.removed) }, onClick = { onOpen(s.id) })
                            }
                        }
                    }
                }
            }
            return@RcScreen
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (tab == 0) {
                if (live.isEmpty()) item { if (q.isEmpty()) EmptyState("Nothing is running right now.", action = "Start a session", onAction = onNew, icon = R.drawable.ic_cup) else EmptyState("Nothing matches “$q”.", icon = R.drawable.ic_search) }
                live.groupBy { it.project }.forEach { (project, list) ->
                    item { SectionTitle(project) }
                    item {
                        Group {
                            list.forEachIndexed { i, s ->
                                GroupItem(s.title, subtitle = sessionFacts(s), divider = i > 0, leading = { StatusDot(s.state) },
                                    trailing = {
                                        s.schedule?.let { ScheduleTagChip(it.name) }
                                        if (statusWord(s.state) != null) StatusWord(s.state) else DeltaText(s.added, s.removed)
                                    },
                                    onClick = { onOpen(s.id) })
                            }
                        }
                    }
                }
                // A short list leaves room: what ended last is often what you want to look at next.
                if (ended.isNotEmpty() && live.size <= SHORT_LIST) {
                    item { SectionTitle("Ended recently") }
                    item {
                        Group(Modifier.testTag("sessions-ended")) {
                            ended.take(ENDED_SHOWN).forEachIndexed { i, s ->
                                GroupItem(s.title, subtitle = "${s.project} · ${sessionFacts(s)}", divider = i > 0, leading = { StatusDot(s.state) },
                                    trailing = { DeltaText(s.added, s.removed) }, onClick = { onOpen(s.id) })
                            }
                        }
                    }
                }
            } else if (tab == 2) {
                val livePaths = wtSessions.filter { it.state != SessionState.ended }.map { it.worktree!!.path }.toSet()
                val orphans = kept.filter { it.path !in livePaths && match(it.title, it.repo) }
                if (wtSessions.isEmpty() && orphans.isEmpty()) item { EmptyState("No worktree sessions. Turn on “Separate worktree” when starting one.", icon = R.drawable.ic_branch) }
                if (wtSessions.isNotEmpty()) item {
                    Group {
                        wtSessions.forEachIndexed { i, s ->
                            val w = s.worktree!!
                            GroupItem(s.title, subtitle = "${w.branch} · from ${w.base} · ${s.project}", divider = i > 0, leading = { StatusDot(s.state) }, trailing = { StatusWord(s.state) }, onClick = { onOpen(s.id) })
                        }
                    }
                }
                if (orphans.isNotEmpty()) {
                    item { SectionTitle("Kept on your computer") }
                    item {
                        Group {
                            orphans.forEachIndexed { i, k ->
                                GroupItem(k.title.ifEmpty { k.branch }, subtitle = "${k.branch} · from ${k.base} · ${File(k.repo).name}", divider = i > 0, onClick = { finishing = k })
                            }
                        }
                    }
                }
            } else {
                if (ended.isNotEmpty()) {
                    item { SectionTitle("Ended on this computer") }
                    item {
                        Group {
                            ended.forEachIndexed { i, s ->
                                GroupItem(s.title, subtitle = "${s.project} · ${sessionMeta(s)}", divider = i > 0, leading = { StatusDot(s.state) },
                                    trailing = { s.schedule?.let { ScheduleTagChip(it.name) } }, onClick = { onOpen(s.id) })
                            }
                        }
                    }
                }
                if (saved.isEmpty() && ended.isEmpty()) item { EmptyState("No saved sessions yet.") }
                saved.groupBy { File(it.cwd).name.ifEmpty { "Other" } }.forEach { (project, list) ->
                    item { SectionTitle(project) }
                    item {
                        Group {
                            list.forEachIndexed { i, s ->
                                GroupItem(s.title, subtitle = dev.remotecontrol.ui.agoText(s.updatedAt), divider = i > 0, leading = { StatusDot(SessionState.idle) },
                                    trailing = { dev.remotecontrol.ui.components.RowAction("Resume") },
                                    onClick = {
                                        Store.launch("Couldn't resume the session") {
                                            try { onOpen(Store.resume(s.id).id) } catch (e: RcException) {
                                                if (e.code == "unsupported") Store.errors.value = "This tool can't resume that session from the phone." else throw e
                                            }
                                        }
                                    })
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.size(16.dp)) }
        }
    }
}

private const val SHORT_LIST = 5
private const val ENDED_SHOWN = 3

/** The Sessions filter chips (board screen 3). Schedules themselves are managed from the Computer tab. */
enum class SessionFilter(val label: String) { Active("Active"), All("All"), Worktrees("Worktrees"), Scheduled("Scheduled") }

/** Sessions a schedule started, newest first. */
fun scheduledSessions(all: Collection<dev.remotecontrol.model.SessionSummary>): List<dev.remotecontrol.model.SessionSummary> =
    all.filter { it.schedule != null }.sortedByDescending { it.updatedAt }

/** Small tag on a session started by a schedule. */
@Composable
fun ScheduleTagChip(name: String) {
    Row(
        Modifier.testTag("schedule-tag").clip(RoundedCornerShape(999.dp)).background(Rc.raised2).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        RcIcon(R.drawable.ic_clock, tint = Rc.soft, size = 10.dp)
        Text(name, style = RcType.tiny11.copy(color = Rc.soft), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 110.dp))
    }
}
