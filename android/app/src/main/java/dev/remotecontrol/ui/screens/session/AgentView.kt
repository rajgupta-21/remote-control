package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.md.MarkdownView
import dev.remotecontrol.model.AgentNode
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.components.rememberCopy
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.delay

/** "42s" or "3m 05s": how long a sub-agent has been running (or ran for). */
fun agentElapsed(a: AgentNode, now: Long): String {
    val s = (((a.endedAt ?: now) - a.startedAt) / 1000).coerceAtLeast(0)
    return if (s < 60) "${s}s" else "${s / 60}m ${(s % 60).toString().padStart(2, '0')}s"
}

/** The state in words: "Working", "Finished", "Failed". */
fun agentStateLabel(state: SessionState): String = when (state) {
    SessionState.done -> "Finished"
    SessionState.error -> "Failed"
    SessionState.needs_you -> "Needs you"
    SessionState.working, SessionState.starting -> "Working"
    else -> "Idle"
}

/** A running agent has no end time yet. */
private fun AgentNode.running() = endedAt == null

/** Re-reads the clock once a second while [running], so an elapsed time keeps counting. */
@Composable
private fun rememberNow(running: Boolean): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running) { while (running) { delay(1000); now = System.currentTimeMillis() } }
    return now
}

/**
 * A sub-agent, shown in the chat where the main agent started it: its name, what it was asked, its state and how long
 * it has run. Tap it to open the agent's own view; Back returns to the chat.
 */
@Composable
fun AgentCard(node: AgentNode?, tool: Item.Tool, onOpen: () -> Unit) {
    val name = node?.name ?: tool.subAgent ?: "Agent"
    val state = node?.state ?: when (tool.status) { "completed" -> SessionState.done; "failed" -> SessionState.error; else -> SessionState.working }
    val now = rememberNow(node?.running() == true)
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth().testTag("agent-card").clip(shape).background(Rc.raised).border(1.dp, Rc.hair, shape)
            .clickable(onClickLabel = "Open agent", onClick = onOpen).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StatusDot(state)
        Column(Modifier.weight(1f)) {
            Text(name, style = RcType.label13, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(node?.activity ?: tool.title, style = RcType.small11_5, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(agentStateLabel(state), style = RcType.tiny11.copy(color = stateColor(state), fontWeight = FontWeight(600)))
            if (node != null) Text(agentElapsed(node, now), style = RcType.small11_5)
        }
        Text("\u203A", style = RcType.sheet16.copy(color = Rc.faint))
    }
}

private fun stateColor(s: SessionState) = when (s) {
    SessionState.done -> Rc.mint
    SessionState.error -> Rc.coral
    SessionState.needs_you -> Rc.amber
    SessionState.working, SessionState.starting -> Rc.accentHi
    else -> Rc.soft
}

/**
 * One sub-agent, full screen: its live state, the task it was given and everything it has reported so far.
 * The report is drawn with the same renderer as the chat, so tables, notes and links look the same.
 * The sub-agent's report arrives on the main agent's tool call, so it updates here while the agent works.
 */
@Composable
fun AgentScreen(s: SessionUi, agentId: String, onClose: () -> Unit, dock: (@Composable () -> Unit)? = null) {
    val node = s.agents.firstOrNull { it.id == agentId }
    val tool = s.timeline.firstOrNull { it.id == agentId } as? Item.Tool
    val now = rememberNow(node?.running() == true)
    val copy = rememberCopy()
    val report = tool?.output?.takeIf { it.isNotBlank() }
    val state = node?.state ?: SessionState.idle
    RcScreen(
        header = {
            TopBar(
                node?.name ?: "Agent",
                subtitle = node?.let { "${agentStateLabel(it.state)} · ${agentElapsed(it, now)}" },
                onBack = onClose,
            ) { if (report != null) IconBtn(R.drawable.ic_copy, "Copy report", { copy(report) }) }
        },
        bottom = dock,
    ) {
        if (node == null) {
            EmptyState("This agent is no longer in the session.")
            return@RcScreen
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Rc.gutter, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatusDot(state)
                Text(agentStateLabel(state), style = RcType.label13.copy(color = stateColor(state)))
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Task", style = RcType.section13)
                SelectionContainer { Text(node.activity, style = RcType.body13) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Report", style = RcType.section13)
                when {
                    report != null -> SelectionContainer { MarkdownView(report) }
                    node.running() -> Text("Still working. Its report appears here as soon as it has something to show.", style = RcType.small11_5.copy(color = Rc.faint))
                    else -> Text("This agent finished without a written report.", style = RcType.small11_5.copy(color = Rc.faint))
                }
            }
        }
    }
}
