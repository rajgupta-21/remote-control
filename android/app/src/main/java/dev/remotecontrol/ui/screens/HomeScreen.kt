package dev.remotecontrol.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.horizontalScroll
import dev.remotecontrol.state.Store
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import dev.remotecontrol.ui.components.StatusWord
import dev.remotecontrol.ui.components.Tab
import dev.remotecontrol.ui.homeModel
import dev.remotecontrol.ui.previewSessionFor
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.remotecontrol.ui.homeSubline
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import java.io.File
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import dev.remotecontrol.model.RecapItem
import dev.remotecontrol.state.formatWhen
import dev.remotecontrol.state.recapCounts
import dev.remotecontrol.state.recapStateWords
import dev.remotecontrol.state.sortRecap
import dev.remotecontrol.state.zoneOf

fun connDot(c: Conn): SessionState = when (c) {
    is Conn.Online -> SessionState.done
    Conn.Connecting -> SessionState.working
    is Conn.Rejected -> SessionState.error
    is Conn.Unreachable -> if (c.addressGone) SessionState.error else SessionState.idle
    Conn.Unpaired -> SessionState.idle
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    state: AppState, lastProject: String?, lastTool: String?, onOpen: (String) -> Unit, onNewSession: () -> Unit, onNavigate: (Tab) -> Unit, onSearch: () -> Unit = {},
    /** "While you were away" (feature `recap`); empty = not shown. */
    recap: List<RecapItem> = emptyList(),
    onDismissRecap: () -> Unit = {},
    /** The computer's time zone (from `listSchedules`) for the next scheduled run; null = the phone's. */
    scheduleTimeZone: String? = null,
    onOpenSchedules: () -> Unit = {},
    /** Your name for this computer (kept on the phone); long-press the name to change it. */
    nickname: String? = null,
    onRename: ((String?) -> Unit)? = null,
    /** Sessions started on the computer outside rc (Claude Code / kiro-cli in a terminal), newest first; resumable here. */
    laptopSessions: suspend () -> List<dev.remotecontrol.model.SessionRow> = { Store.listAllSessions(state = "saved").sessions },
    onResume: (savedId: String) -> Unit = { sid -> Store.launch { runCatching { onOpen(Store.resume(sid).id) }.onFailure { Store.errors.value = it.message } } },
    /** Open a dev server's preview in a session's Preview tab (see [previewSessionFor]). */
    onOpenPreview: (sessionId: String) -> Unit = { id ->
        Store.paletteRequest.value = dev.remotecontrol.ui.palette.PaletteAction.OpenTab(id, "preview"); onOpen(id)
    },
) {
    val m = homeModel(state)
    val online = state.conn is dev.remotecontrol.model.Conn.Online
    var laptop by remember { mutableStateOf(emptyList<dev.remotecontrol.model.SessionRow>()) }
    LaunchedEffect(online) {
        if (online) runCatching { laptopSessions() }.onSuccess { rows -> laptop = rows.filter { it.savedId != null }.take(LAPTOP_COUNT) }
    }
    var renaming by remember { mutableStateOf(false) }
    if (renaming && onRename != null) NicknameSheet(m.machineName ?: "your computer", nickname, onDismiss = { renaming = false }, onSave = onRename)
    RcScreen(
        onRefresh = { if (state.conn is dev.remotecontrol.model.Conn.Online) runCatching { Store.refreshUsage() } else Store.reconnect() },
        header = {
            Column(Modifier.padding(start = Rc.gutter, end = Rc.gutter, top = 8.dp, bottom = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(nickname ?: m.machineName ?: "Your computer", style = RcType.sheet16, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).testTag("home-computer-name")
                            .then(if (onRename != null) Modifier.combinedClickable( onLongClickLabel = "Rename computer", onLongClick = { renaming = true }, onClick = {}) else Modifier))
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
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Rc.raised)
                        .clickable(onClick = onNewSession).padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RcIcon(R.drawable.ic_folder, tint = Rc.faint)
                    Text(project?.let { "New task in $it…" } ?: "Start a new task…", style = RcType.body13.copy(color = Rc.faint), modifier = Modifier.weight(1f), maxLines = 1)
                    RcIcon(R.drawable.ic_plus, tint = Rc.soft)
                }
                BottomNav(Tab.Home, onNavigate, knowledge = state.machine?.has(dev.remotecontrol.model.Feature.KNOWLEDGE) == true)
            }
        },
    ) {
        LazyColumn(Modifier.fillMaxSize()) {
            if (recap.isNotEmpty()) item { RecapCard(recap, onOpen, onDismissRecap) }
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
                                trailing = { Text("Review", style = RcType.label13.copy(color = Rc.accentHi)) },
                                onClick = { onOpen(s.id) },
                            )
                        }
                    }
                }
            }
            item { SectionTitle("Working now") }
            item {
                if (m.running.isEmpty()) EmptyState("Nothing running.", action = "Start a session", onAction = onNewSession)
                else Group(Modifier.testTag("home-running")) {
                    m.running.forEachIndexed { i, s ->
                        GroupItem(s.title, subtitle = activity(s), divider = i > 0, leading = { StatusDot(s.state) },
                            trailing = { StatusWord(s.state); DeltaText(s.added, s.removed) }, onClick = { onOpen(s.id) })
                    }
                }
            }
            if (m.recent.isNotEmpty()) {
                item { SectionTitle("Continue") }
                item {
                    Group(Modifier.testTag("home-continue")) {
                        m.recent.forEachIndexed { i, s ->
                            GroupItem(s.title, subtitle = listOfNotNull(s.project, s.branch).joinToString(" · "), divider = i > 0, leading = { StatusDot(s.state, pulse = false) },
                                trailing = { RcIcon(R.drawable.ic_right, tint = Rc.faint, size = 14.dp) }, onClick = { onOpen(s.id) })
                        }
                    }
                }
            }
            if (laptop.isNotEmpty()) {
                item { SectionTitle("From your laptop") }
                item {
                    Group(Modifier.testTag("home-laptop")) {
                        laptop.forEachIndexed { i, r ->
                            GroupItem(r.title, subtitle = listOfNotNull(r.project, if (r.cli == "claude") "Claude Code" else if (r.cli == "kiro") "kiro-cli" else null, r.updatedAt.take(10)).joinToString(" · "),
                                divider = i > 0, leading = { StatusDot(SessionState.idle, pulse = false) },
                                trailing = { Text("Resume", style = RcType.tiny11.copy(color = Rc.accentHi)) }, onClick = { r.savedId?.let(onResume) })
                        }
                        GroupItem("All sessions on this computer", divider = true, leading = { RcIcon(R.drawable.ic_search, tint = Rc.faint) },
                            onClick = { onNavigate(Tab.Sessions) })
                    }
                }
            }
            val servers = state.machine?.devServers.orEmpty()
            if (servers.isNotEmpty()) {
                item { SectionTitle("Previews") }
                item {
                    Group(Modifier.testTag("home-previews")) {
                        servers.forEachIndexed { i, d ->
                            val target = previewSessionFor(d, state.sessions)
                            GroupItem(
                                listOfNotNull(":${d.port}", d.framework).joinToString(" · "), mono = true, divider = i > 0,
                                subtitle = listOfNotNull(d.project?.substringAfterLast('/') ?: d.cwd?.substringAfterLast('/') ?: d.process.ifEmpty { null }, if (d.fromTerminal) "from terminal" else null,
                                    if (target == null) "start a session to preview it" else null).joinToString(" · ").ifEmpty { null },
                                leading = { RcIcon(R.drawable.ic_globe) },
                                trailing = if (target != null) { { Text("Open", style = RcType.tiny11.copy(color = Rc.accentHi)) } } else null,
                                onClick = target?.let { t -> { onOpenPreview(t) } },
                            )
                        }
                    }
                }
            }
            nextRunText(state.machine?.nextRun, scheduleTimeZone)?.let { next ->
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Rc.gutter).padding(top = 12.dp).testTag("next-run").clip(RoundedCornerShape(12.dp)).background(Rc.raised)
                            .clickable(onClick = onOpenSchedules).padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RcIcon(R.drawable.ic_clock, tint = Rc.faint, size = 14.dp)
                        Text("Next scheduled run: $next", style = RcType.body13, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        RcIcon(R.drawable.ic_right, tint = Rc.faint, size = 14.dp)
                    }
                }
            }
            state.machine?.stats?.let { st -> item { SectionTitle("Computer") }; item { ComputerHealth(st, (state.conn as? dev.remotecontrol.model.Conn.Online)?.latencyMs) } }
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

/** "Today 09:00" in the computer's zone, or null when there is no next run (or it can't be read). */
internal fun nextRunText(nextRun: String?, timeZone: String?): String? = formatWhen(nextRun, zoneOf(timeZone))

/** "While you were away": each session that did something, needing-you first; tap opens it, × hides the card. */
@Composable
private fun RecapCard(items: List<RecapItem>, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    Column(Modifier.testTag("recap")) {
        Row(Modifier.fillMaxWidth().padding(start = Rc.gutter, end = Rc.gutter - 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("While you were away", style = RcType.section13, modifier = Modifier.weight(1f))
            IconBtn(R.drawable.ic_x, "Dismiss while you were away", onDismiss, Modifier.testTag("recap-dismiss"))
        }
        Group {
            sortRecap(items).forEachIndexed { i, it ->
                val st = runCatching { SessionState.valueOf(it.state) }.getOrDefault(SessionState.idle)
                val hair = Rc.hair
                Row(
                    Modifier.fillMaxWidth().testTag("recap-${it.sessionId}").clickable { onOpen(it.sessionId) }
                        .drawBehind { if (i > 0) drawLine(hair, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
                        .padding(horizontal = Rc.itemPadH, vertical = Rc.itemPadV),
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    StatusDot(if (it.needsYou) SessionState.needs_you else st, Modifier.padding(top = 4.dp), pulse = false)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(it.title, style = RcType.label13, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${it.project} · ${recapStateWords(it.state, it.needsYou)}", style = RcType.small11_5.copy(color = if (it.needsYou) Rc.amber else Rc.soft), maxLines = 1)
                        Text(recapCounts(it), style = RcType.small11_5.copy(color = Rc.faint), maxLines = 1)
                        it.last?.takeIf { l -> l.isNotBlank() }?.let { l -> Text(l, style = RcType.small11_5, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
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


/** CPU, memory, battery and uptime as small meters — numbers animate when they change. */
@Composable
private fun ComputerHealth(st: dev.remotecontrol.model.MachineStats, latency: Int?) {
    Group {
        Row(Modifier.fillMaxWidth().padding(horizontal = Rc.itemPadH, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Meter("CPU", st.cpu, Modifier.weight(1f))
            Meter("Memory", st.mem, Modifier.weight(1f))
            st.battery?.let { Meter(if (st.charging == true) "Battery ⚡" else "Battery", it, Modifier.weight(1f), warnBelow = 20) }
        }
        Row(Modifier.fillMaxWidth().padding(start = Rc.itemPadH, end = Rc.itemPadH, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("up ${uptime(st.uptimeS)}", style = RcType.small11_5)
            latency?.let { Text("$it ms", style = RcType.small11_5) }
        }
    }
}

@Composable
private fun Meter(label: String, pct: Int, modifier: Modifier = Modifier, warnBelow: Int? = null) {
    val v by androidx.compose.animation.core.animateFloatAsState(pct.coerceIn(0, 100) / 100f, dev.remotecontrol.ui.theme.Motion.soft, label = label)
    val warn = (warnBelow != null && pct < warnBelow) || (warnBelow == null && pct >= 90)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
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

private const val LAPTOP_COUNT = 3
