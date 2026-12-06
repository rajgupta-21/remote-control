package dev.remotecontrol.ui.screens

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
import dev.remotecontrol.ui.components.Tab
import dev.remotecontrol.ui.sessionMeta
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import androidx.compose.runtime.remember
import java.io.File
import kotlinx.coroutines.launch

@Composable
fun SessionsScreen(state: AppState, onOpen: (String) -> Unit, onNew: () -> Unit, onNavigate: (Tab) -> Unit, worktrees: WorktreeSource = StoreWorktrees) {
    var kept by remember { mutableStateOf<List<dev.remotecontrol.model.KeptWorktree>>(emptyList()) }
    var finishing by remember { mutableStateOf<dev.remotecontrol.model.KeptWorktree?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(tab) { if (tab == 1) Store.launch { Store.listSaved() } }
    LaunchedEffect(tab, reload) { if (tab == 2) kept = runCatching { worktrees.list() }.getOrDefault(kept) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    finishing?.let { k ->
        EndSessionSheet(k.info, title = "Finish worktree", onDismiss = { finishing = null }, onPick = { pick ->
            finishing = null
            if (pick != "keep") scope.launch {
                try { worktrees.finish(k.path, pick) } catch (e: Exception) { Store.errors.value = e.message ?: "Couldn't finish the worktree" }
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

    RcScreen(
        onRefresh = { runCatching { Store.listSaved() }; if (tab == 2) kept = runCatching { worktrees.list() }.getOrDefault(kept) },
        header = {
            Column(Modifier.padding(horizontal = Rc.gutter).padding(top = 8.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Sessions", style = RcType.title22, modifier = Modifier.weight(1f))
                    IconBtn(R.drawable.ic_plus, "New session", onNew)
                }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Rc.raised).padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RcIcon(R.drawable.ic_search, tint = Rc.faint, size = 14.dp)
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) Text("Search titles and projects", style = RcType.body13.copy(color = Rc.faint))
                        BasicTextField(query, { query = it }, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent), singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("sessions-search"))
                    }
                }
                Segmented(listOf("Active ${live.size}".trim(), "All", "Worktrees"), tab) { tab = it }
            }
        },
        bottom = { BottomNav(Tab.Sessions, onNavigate) },
    ) {
        if (tab == 1) { AllSessionsPane(query, onOpen); return@RcScreen }
        LazyColumn(Modifier.fillMaxSize()) {
            if (tab == 0) {
                if (live.isEmpty()) item { EmptyState(if (q.isEmpty()) "No active sessions. Start one with +." else "Nothing matches “$q”.") }
                live.groupBy { it.project }.forEach { (project, list) ->
                    item { SectionTitle(project) }
                    item {
                        Group {
                            list.forEachIndexed { i, s ->
                                GroupItem(s.title, subtitle = sessionMeta(s), divider = i > 0, leading = { StatusDot(s.state) },
                                    trailing = { if (s.state == SessionState.needs_you) Text("Review", style = RcType.tiny11.copy(color = Rc.accentHi)) },
                                    onClick = { onOpen(s.id) })
                            }
                        }
                    }
                }
            } else if (tab == 2) {
                val livePaths = wtSessions.filter { it.state != SessionState.ended }.map { it.worktree!!.path }.toSet()
                val orphans = kept.filter { it.path !in livePaths && match(it.title, it.repo) }
                if (wtSessions.isEmpty() && orphans.isEmpty()) item { EmptyState("No worktree sessions. Turn on “Separate worktree” when starting one.") }
                if (wtSessions.isNotEmpty()) item {
                    Group {
                        wtSessions.forEachIndexed { i, s ->
                            val w = s.worktree!!
                            GroupItem(s.title, subtitle = "${w.branch} · from ${w.base} · ${s.project}", divider = i > 0, leading = { StatusDot(s.state) }, onClick = { onOpen(s.id) })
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
                                GroupItem(s.title, subtitle = "${s.project} · ${sessionMeta(s)}", divider = i > 0, leading = { StatusDot(s.state) }, onClick = { onOpen(s.id) })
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
                                GroupItem(s.title, subtitle = s.updatedAt.take(10), divider = i > 0, leading = { StatusDot(SessionState.idle) },
                                    trailing = { Text("Resume", style = RcType.tiny11.copy(color = Rc.accentHi)) },
                                    onClick = {
                                        Store.launch {
                                            try { onOpen(Store.resume(s.id).id) } catch (e: RcException) {
                                                Store.errors.value = if (e.code == "unsupported") "This tool can't resume that session from the phone" else e.message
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
