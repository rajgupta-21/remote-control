package dev.remotecontrol.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.horizontalScroll
import dev.remotecontrol.state.Store
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.ui.UsageChart
import dev.remotecontrol.ui.components.BottomNav
import dev.remotecontrol.ui.components.DeltaText
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.components.Tab
import dev.remotecontrol.ui.homeModel
import dev.remotecontrol.ui.homeSubline
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import java.io.File

fun connDot(c: Conn): SessionState = when (c) {
    is Conn.Online -> SessionState.done
    Conn.Connecting -> SessionState.working
    is Conn.Rejected -> SessionState.error
    is Conn.Unreachable -> if (c.addressGone) SessionState.error else SessionState.idle
    Conn.Unpaired -> SessionState.idle
}

@Composable
fun HomeScreen(state: AppState, lastProject: String?, lastTool: String?, onOpen: (String) -> Unit, onNewSession: () -> Unit, onNavigate: (Tab) -> Unit, onSearch: () -> Unit = {}) {
    val m = homeModel(state)
    RcScreen(
        onRefresh = { if (state.conn is dev.remotecontrol.model.Conn.Online) runCatching { Store.refreshUsage() } else Store.reconnect() },
        header = {
            Column(Modifier.padding(start = Rc.gutter, end = Rc.gutter, top = 8.dp, bottom = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(m.machineName ?: "Your computer", style = RcType.sheet16.copy(fontSize = RcType.sheet16.fontSize * 1.06f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    StatusDot(connDot(m.conn))
                    androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                    IconBtn(R.drawable.ic_search, "Search", onSearch)
                }
                Text(homeSubline(state.machine, m.conn), style = RcType.small11_5, maxLines = 2)
            }
        },
        bottom = {
            Column {
                val project = lastProject?.let { File(it).name }
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Rc.raised)
                        .clickable(onClick = onNewSession).padding(horizontal = 14.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    RcIcon(R.drawable.ic_folder, tint = Rc.faint)
                    Text(project?.let { "New task in $it…" } ?: "Start a new task…", style = RcType.body13.copy(color = Rc.faint), modifier = Modifier.weight(1f), maxLines = 1)
                    RcIcon(R.drawable.ic_plus, tint = Rc.soft)
                }
                BottomNav(Tab.Home, onNavigate)
            }
        },
    ) {
        LazyColumn(Modifier.fillMaxSize()) {
            item { QuickActions(onNewSession, onSearch, onNavigate) }
            state.machine?.stats?.let { st -> item { SectionTitle("Computer") }; item { ComputerHealth(st, (state.conn as? dev.remotecontrol.model.Conn.Online)?.latencyMs) } }
            if (m.needsYou.isNotEmpty()) {
                item { SectionTitle("Needs you") }
                item {
                    Group {
                        m.needsYou.forEachIndexed { i, s ->
                            val req = s.allPending.firstOrNull()
                            GroupItem(
                                s.title,
                                subtitle = req?.let { (it.detail ?: it.title).lineSequence().first() } ?: "Waiting for you",
                                subtitleMono = req != null,
                                divider = i > 0,
                                leading = { StatusDot(SessionState.needs_you) },
                                trailing = { Text("Review", style = RcType.label13.copy(color = Rc.accentHi, fontSize = RcType.small11_5.fontSize * 1.05f)) },
                                onClick = { onOpen(s.id) },
                            )
                        }
                    }
                }
            }
            item { SectionTitle("Running") }
            item {
                if (m.running.isEmpty()) EmptyState("Nothing running. Start a task below.")
                else Group {
                    m.running.forEachIndexed { i, s ->
                        GroupItem(s.title, subtitle = activity(s), divider = i > 0, leading = { StatusDot(s.state) },
                            trailing = { DeltaText(s.added, s.removed) }, onClick = { onOpen(s.id) })
                    }
                }
            }
            val servers = state.machine?.devServers.orEmpty()
            if (servers.isNotEmpty()) {
                item { SectionTitle("Running on your laptop") }
                item {
                    Group {
                        servers.forEachIndexed { i, d ->
                            GroupItem(
                                listOfNotNull(":${d.port}", d.framework).joinToString(" · "), mono = true, divider = i > 0,
                                subtitle = listOfNotNull(d.project?.substringAfterLast('/') ?: d.cwd?.substringAfterLast('/') ?: d.process.ifEmpty { null }, if (d.fromTerminal) "from terminal" else null).joinToString(" · ").ifEmpty { null },
                                leading = { RcIcon(R.drawable.ic_globe) },
                            )
                        }
                    }
                }
            }
            val changed = state.sessions.values.map { it.summary }.filter { it.added + it.removed > 0 }.sortedByDescending { it.updatedAt }.take(5)
            if (changed.isNotEmpty()) {
                item { SectionTitle("Recent changes") }
                item {
                    Group {
                        changed.forEachIndexed { i, s ->
                            GroupItem(s.title, subtitle = "${s.project} · ${s.filesChanged} file${if (s.filesChanged == 1) "" else "s"}", divider = i > 0,
                                leading = { RcIcon(R.drawable.ic_diff, tint = Rc.faint) }, trailing = { DeltaText(s.added, s.removed) }, onClick = { onOpen(s.id) })
                        }
                    }
                }
            }
            val projects = state.sessions.values.map { it.summary }.groupBy { it.project }.map { (p, l) -> Triple(p, l.maxByOrNull { it.updatedAt }!!, l.count { it.state != SessionState.ended }) }
                .sortedByDescending { it.second.updatedAt }.take(5)
            if (projects.isNotEmpty()) {
                item { SectionTitle("Projects") }
                item {
                    Group {
                        projects.forEachIndexed { i, (p, last, live) ->
                            GroupItem(p, subtitle = listOfNotNull(last.branch, if (live > 0) "$live active" else null).joinToString(" · ").ifEmpty { null }, divider = i > 0,
                                leading = { RcIcon(R.drawable.ic_branch, tint = Rc.faint) }, onClick = { onOpen(last.id) })
                        }
                    }
                }
            }
            item { SectionTitle("Today") }
            item {
                Group {
                    Column(Modifier.padding(horizontal = Rc.itemPadH, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val big = when {
                                m.costToday != null -> "$" + "%.2f".format(m.costToday)
                                m.creditsToday != null -> "%.1f".format(m.creditsToday)
                                else -> "${m.promptsToday}"
                            }
                            Text(big, style = RcType.title22)
                            Text(
                                listOfNotNull(
                                    if (m.costToday == null && m.creditsToday != null) "credits" else if (m.costToday == null) "prompts" else null,
                                    m.tokensToday?.let { tokens(it) },
                                    "${m.sessionCount} sessions",
                                ).joinToString(" · "),
                                style = RcType.small11_5, modifier = Modifier.padding(bottom = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        UsageChart(m.bars, m.dayLabels, Modifier.fillMaxWidth())
                    }
                }
            }
            item { Spacer(Modifier.size(16.dp)) }
        }
    }
}

private fun tokens(n: Long) = when {
    n >= 1_000_000 -> "%.1fM tokens".format(n / 1_000_000.0)
    n >= 1_000 -> "${n / 1000}k tokens"
    else -> "$n tokens"
}

/** What a running session is doing, for the Home list. */
fun activity(s: SessionSummary): String = when (s.state) {
    SessionState.needs_you -> s.allPending.firstOrNull()?.let { "Wants to ${verb(it.kind)} ${it.detail ?: it.title}" } ?: "Waiting for you"
    SessionState.working, SessionState.starting -> "${s.project} · working"
    SessionState.done -> "${s.project} · finished"
    SessionState.error -> "${s.project} · stopped with an error"
    SessionState.idle -> "${s.project} · idle"
    SessionState.ended -> "${s.project} · ended"
}

fun verb(kind: String) = when (kind) { "execute" -> "run"; "edit" -> "edit"; "delete" -> "delete"; "move" -> "move"; "fetch" -> "fetch"; else -> "use" }


/** Horizontal row of shortcuts at the top of Home. */
@Composable
private fun QuickActions(onNew: () -> Unit, onSearch: () -> Unit, onNavigate: (Tab) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = Rc.gutter, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        dev.remotecontrol.ui.components.Chip("New session", icon = R.drawable.ic_plus, onClick = onNew)
        dev.remotecontrol.ui.components.Chip("Search", icon = R.drawable.ic_search, onClick = onSearch)
        dev.remotecontrol.ui.components.Chip("Sessions", icon = R.drawable.ic_list) { onNavigate(Tab.Sessions) }
        dev.remotecontrol.ui.components.Chip("Settings", icon = R.drawable.ic_gear) { onNavigate(Tab.Settings) }
    }
}

/** CPU, memory, battery and uptime as small meters — numbers animate when they change. */
@Composable
private fun ComputerHealth(st: dev.remotecontrol.model.MachineStats, latency: Int?) {
    Group {
        Row(Modifier.fillMaxWidth().padding(horizontal = Rc.itemPadH, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Meter("CPU", st.cpu, Modifier.weight(1f))
            Meter("Memory", st.mem, Modifier.weight(1f))
            st.battery?.let { Meter(if (st.charging == true) "Battery ⚡" else "Battery", it, Modifier.weight(1f), warnBelow = 20) }
        }
        Row(Modifier.fillMaxWidth().padding(start = Rc.itemPadH, end = Rc.itemPadH, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("up ${uptime(st.uptimeS)}", style = RcType.small11_5)
            latency?.let { Text("$it ms", style = RcType.small11_5) }
        }
    }
}

@Composable
private fun Meter(label: String, pct: Int, modifier: Modifier = Modifier, warnBelow: Int? = null) {
    val v by androidx.compose.animation.core.animateFloatAsState(pct.coerceIn(0, 100) / 100f, dev.remotecontrol.ui.theme.Motion.soft, label = label)
    val warn = (warnBelow != null && pct < warnBelow) || (warnBelow == null && pct >= 90)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            androidx.compose.animation.AnimatedContent(pct, label = "n") { n -> Text("$n%", style = RcType.label13) }
            Spacer(Modifier.size(5.dp))
            Text(label, style = RcType.small11_5)
        }
        Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(3.dp)).background(Rc.hair)) {
            Box(Modifier.fillMaxWidth(v).height(3.dp).clip(RoundedCornerShape(3.dp)).background(if (warn) Rc.amber else Rc.accent))
        }
    }
}

private fun uptime(s: Long) = when {
    s >= 86_400 -> "${s / 86_400}d ${(s % 86_400) / 3600}h"
    s >= 3600 -> "${s / 3600}h ${(s % 3600) / 60}m"
    else -> "${s / 60}m"
}
