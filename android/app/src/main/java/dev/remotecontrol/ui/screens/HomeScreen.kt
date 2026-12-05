package dev.remotecontrol.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.defaultTool
import dev.remotecontrol.model.ready
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.UsageChart
import dev.remotecontrol.ui.components.Composer
import dev.remotecontrol.ui.components.DeltaText
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.homeModel
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import java.io.File

fun connLabel(c: Conn, name: String?): Pair<String, SessionState> = when (c) {
    is Conn.Online -> (name ?: "Your computer") to SessionState.done
    Conn.Connecting -> "Connecting to ${name ?: "your computer"}…" to SessionState.idle
    is Conn.Unreachable -> (when { c.addressGone -> "Can't reach it — if the computer restarted, run rc pair and scan again"; c.asleepLikely -> "Computer asleep"; else -> "Can't reach ${name ?: "your computer"}" }) to SessionState.idle
    is Conn.Rejected -> "Not paired — pair again in Settings" to SessionState.error
    Conn.Unpaired -> "No computer paired" to SessionState.idle
}

@Composable
fun HomeScreen(state: AppState, lastProject: String?, lastTool: String?, onOpen: (String) -> Unit, onNewSession: () -> Unit) {
    val m = homeModel(state)
    var draft by remember { mutableStateOf("") }
    val tool = defaultTool(state.machine?.clis.orEmpty(), lastTool)
    Column(Modifier.fillMaxSize().background(Rc.base).statusBarsPadding()) {
        LazyColumn(Modifier.weight(1f)) {
            item {
                val (label, dot) = connLabel(m.conn, m.machineName)
                Row(Modifier.padding(start = Rc.gutter, top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    StatusDot(dot)
                    Text(label, style = RcType.body12_5.copy(color = Rc.soft))
                }
                Text("Today", style = RcType.title22, modifier = Modifier.padding(horizontal = Rc.gutter, vertical = 2.dp))
                Spacer(Modifier.height(14.dp))
                Row(Modifier.padding(horizontal = Rc.gutter), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val (big, unit) = when {
                        m.costToday != null -> "$" + "%.2f".format(m.costToday) to "spent today"
                        m.creditsToday != null -> "%.1f".format(m.creditsToday) to "credits used"
                        else -> "${m.promptsToday}" to "prompts today"
                    }
                    Text(big, style = RcType.stat26)
                    Text(unit, style = RcType.body12_5.copy(color = Rc.soft), modifier = Modifier.padding(bottom = 5.dp))
                    Spacer(Modifier.weight(1f))
                    Text(
                        listOfNotNull(m.tokensToday?.let { if (it >= 1000) "${it / 1000}k tokens" else "$it tokens" }, "${m.sessionCount} sessions").joinToString(" · "),
                        style = RcType.small11_5, modifier = Modifier.padding(bottom = 5.dp),
                    )
                }
                UsageChart(m.bars, m.dayLabels, Modifier.padding(horizontal = Rc.gutter, vertical = 10.dp))
            }
            if (m.needsYou.isNotEmpty()) {
                item { SectionTitle("Needs you") }
                item { SessionGroup(m.needsYou, onOpen, needsYou = true) }
            }
            item { SectionTitle("Running") }
            item {
                if (m.running.isEmpty()) EmptyState("Nothing running. Describe a task below to start one.")
                else SessionGroup(m.running, onOpen)
            }
        }
        val project = lastProject
        Composer(
            value = draft,
            onValueChange = { draft = it },
            placeholder = project?.let { "New ${tool?.name?.let { n -> "$n " } ?: ""}task in ${File(it).name}…" } ?: "Pick a project to start…",
            leadingIcon = R.drawable.ic_folder,
            onLeading = onNewSession,
            sendEnabled = draft.isNotBlank() && project != null && m.conn is Conn.Online && tool?.ready() == true,
            onSend = {
                val text = draft
                draft = ""
                Store.launch { onOpen(Store.newSession(project!!, text, AskBefore.risky, cli = tool!!.id).id) }
            },
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

@Composable
fun SessionGroup(list: List<SessionSummary>, onOpen: (String) -> Unit, needsYou: Boolean = false) {
    Group {
        list.forEachIndexed { i, s ->
            GroupItem(
                title = s.title,
                subtitle = sessionSubtitle(s),
                divider = i > 0,
                leading = { StatusDot(s.state) },
                trailing = {
                    if (needsYou) Text("Review", style = RcType.label13.copy(color = Rc.accentHi))
                    else DeltaText(s.added, s.removed)
                },
                onClick = { onOpen(s.id) },
            )
        }
    }
}

fun sessionSubtitle(s: SessionSummary): String = when (s.state) {
    SessionState.needs_you -> s.allPending.firstOrNull()?.let { "Wants to ${verb(it.kind)} ${it.detail ?: it.title}" } ?: "Waiting for you"
    SessionState.working, SessionState.starting -> "${s.project} · working"
    SessionState.done -> "${s.project} · finished"
    SessionState.error -> "${s.project} · stopped with an error"
    SessionState.idle -> "${s.project} · idle"
    SessionState.ended -> "${s.project} · ended"
}

fun verb(kind: String) = when (kind) { "execute" -> "run"; "edit" -> "edit"; "delete" -> "delete"; "move" -> "move"; "fetch" -> "fetch"; else -> "use" }

