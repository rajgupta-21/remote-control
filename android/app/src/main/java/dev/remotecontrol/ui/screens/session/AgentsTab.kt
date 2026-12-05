package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.remotecontrol.model.AgentNode
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.delay

private fun elapsed(a: AgentNode, now: Long): String {
    val s = (((a.endedAt ?: now) - a.startedAt) / 1000).coerceAtLeast(0)
    return if (s < 60) "${s}s" else "${s / 60}m ${s % 60}s"
}

/** Main agent plus every sub-agent it started, on a hairline rail. Tap one to see what it did. */
@Composable
fun AgentsTab(s: SessionUi) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var open by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(s.agents.any { it.endedAt == null }) { while (s.agents.any { it.endedAt == null }) { delay(1000); now = System.currentTimeMillis() } }

    val main = s.summary
    val mainActivity = s.pending.firstOrNull()?.let { "Waiting for you to approve ${it.detail ?: it.title}" }
        ?: (s.timeline.lastOrNull { it is Item.Tool } as? Item.Tool)?.title
        ?: when (main.state) { SessionState.done -> "Finished"; SessionState.idle -> "Idle"; else -> "Thinking" }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Rc.gutter, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatusDot(main.state)
            Column { Text("Main agent", style = RcType.label13); Text(mainActivity, style = RcType.small11_5, maxLines = 1) }
        }
        if (s.agents.isEmpty()) {
            EmptyState("No sub-agents in this session yet", Modifier.padding(0.dp))
        } else {
            Row(Modifier.height(IntrinsicSize.Min)) {
                Box(Modifier.padding(start = 5.dp).width(1.dp).fillMaxHeight().background(Rc.hair))
                Column(Modifier.padding(start = 13.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    s.agents.forEach { a ->
                        Column(Modifier.fillMaxWidth().clickable { open = if (open == a.id) null else a.id }) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                StatusDot(a.state)
                                Column(Modifier.weight(1f)) { Text(a.name, style = RcType.label13); Text(a.activity, style = RcType.small11_5, maxLines = 1) }
                                Text(elapsed(a, now), style = RcType.small11_5)
                            }
                            if (open == a.id) {
                                val tool = s.timeline.firstOrNull { it.id == a.id } as? Item.Tool
                                Text(
                                    tool?.output?.takeIf { it.isNotBlank() } ?: "No output yet.",
                                    style = RcType.mono10.copy(color = Rc.soft),
                                    modifier = Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Rc.sunken).padding(10.dp),
                                )
                            }
                        }
                    }
                }
            }
            Text("Tap an agent to see what it reported.", style = RcType.small11_5.copy(color = Rc.faint))
        }
        if (s.context != null || s.costUsd != null) {
            Text("Session", style = RcType.section13, modifier = Modifier.padding(top = 4.dp))
            dev.remotecontrol.ui.components.Group(Modifier.padding(horizontal = 0.dp)) {
                s.costUsd?.let { c -> dev.remotecontrol.ui.components.GroupItem("Cost", trailing = { Text("$" + "%.2f".format(c), style = RcType.mono11.copy(color = Rc.soft)) }) }
                s.context?.let { c ->
                    dev.remotecontrol.ui.components.GroupItem("Context used", divider = s.costUsd != null, trailing = {
                        Box(Modifier.width(90.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Rc.hair)) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(c.fraction).background(if (c.fraction > 0.85f) Rc.amber else Rc.accent))
                        }
                        Text("${(c.fraction * 100).toInt()}%", style = RcType.small11_5, modifier = Modifier.padding(start = 8.dp))
                    })
                }
            }
        }
    }
}
