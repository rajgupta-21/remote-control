package dev.remotecontrol.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.net.RcException
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.ScreenTitle
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.components.Segmented
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.theme.Rc
import java.io.File

@Composable
fun SessionsScreen(state: AppState, onOpen: (String) -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    LaunchedEffect(tab) { if (tab == 1) Store.launch { Store.listSaved() } }
    Column(Modifier.fillMaxSize().background(Rc.base).statusBarsPadding()) {
        ScreenTitle("Sessions")
        Segmented(listOf("Active", "History"), tab, Modifier.padding(horizontal = Rc.gutter, vertical = 12.dp)) { tab = it }
        LazyColumn(Modifier.weight(1f)) {
            if (tab == 0) {
                val live = state.sessions.values.map { it.summary }.filter { it.state != SessionState.ended }.sortedByDescending { it.updatedAt }
                if (live.isEmpty()) item { EmptyState("No active sessions. Start one from Home.") }
                live.groupBy { it.project }.forEach { (project, list) ->
                    item { SectionTitle(project) }
                    item {
                        Group {
                            list.forEachIndexed { i, s ->
                                GroupItem(s.title, subtitle = sessionSubtitle(s), divider = i > 0, leading = { StatusDot(s.state) },
                                    trailing = { RcIcon(R.drawable.ic_chev, tint = Rc.faint) }, onClick = { onOpen(s.id) })
                            }
                        }
                    }
                }
            } else {
                if (state.saved.isEmpty()) item { EmptyState("No saved kiro sessions yet.") }
                state.saved.groupBy { File(it.cwd).name.ifEmpty { "Other" } }.forEach { (project, list) ->
                    item { SectionTitle(project) }
                    item {
                        Group {
                            list.forEachIndexed { i, s ->
                                GroupItem(s.title, subtitle = "Resume · ${s.updatedAt.take(10)}", divider = i > 0,
                                    leading = { StatusDot(SessionState.idle) }, trailing = { RcIcon(R.drawable.ic_chev, tint = Rc.faint) },
                                    onClick = {
                                        Store.launch {
                                            try { onOpen(Store.resume(s.id).id) } catch (e: RcException) {
                                                Store.errors.value = if (e.code == "unsupported") "kiro can't resume this session from the phone" else e.message
                                            }
                                        }
                                    })
                            }
                        }
                    }
                }
            }
        }
    }
}
