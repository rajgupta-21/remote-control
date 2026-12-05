package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.md.MarkdownView
import dev.remotecontrol.model.AttachmentChip
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.PlanEntry
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/** The conversation: user bubbles, agent text, one quiet line per tool call, the plan, and queued follow-ups. */
@Composable
fun ChatTab(s: SessionUi, modifier: Modifier = Modifier) {
    val list = rememberLazyListState()
    val atBottom by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 2 } ?: true } }
    val last = s.timeline.lastOrNull()
    val lastKey = last?.let { it.id + ((it as? Item.AgentText)?.length ?: 0) }
    LaunchedEffect(lastKey) { if (atBottom && s.timeline.isNotEmpty()) list.scrollToItem(s.timeline.lastIndex) }

    if (s.timeline.isEmpty()) { Box(modifier.fillMaxSize()) { EmptyState("Nothing here yet. Send a message below.") }; return }
    LazyColumn(modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(horizontal = Rc.gutter, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(s.timeline, key = { it.id }) { item ->
            when (item) {
                is Item.UserMsg -> UserBubble(item.text, item.attachments)
                is Item.Queued -> QueuedBubble(item.text)
                is Item.AgentText -> if (item.thought) Text(item.text, style = RcType.small11_5.copy(color = Rc.faint)) else MarkdownView(item.text)
                is Item.Tool -> ToolLine(item, active = item.id == s.activeToolId)
                is Item.PlanItem -> PlanBlock(item.entries)
                is Item.Notice -> Text(item.text, style = RcType.small11_5.copy(color = if (item.error) Rc.coral else Rc.soft))
            }
        }
    }
}

@Composable
private fun UserBubble(text: String, attachments: List<AttachmentChip>) {
    Box(Modifier.fillMaxWidth().padding(start = 46.dp, top = 4.dp, bottom = 4.dp), contentAlignment = Alignment.CenterEnd) {
        Column(Modifier.clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)).background(Rc.raised).padding(horizontal = 12.dp, vertical = 9.dp)) {
            attachments.forEach { a ->
                Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RcIcon(if (a.kind == "image") R.drawable.ic_image else R.drawable.ic_file, size = 13.dp)
                    Text(a.name ?: a.path ?: "image", style = if (a.kind == "image") RcType.tiny11 else RcType.mono10.copy(color = Rc.soft), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text(text, style = RcType.body13)
        }
    }
}

@Composable
private fun QueuedBubble(text: String) {
    Column(Modifier.fillMaxWidth().padding(start = 46.dp), horizontalAlignment = Alignment.End) {
        Text(text, style = RcType.body13.copy(color = Rc.soft), modifier = Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)).background(Rc.sunken).padding(horizontal = 12.dp, vertical = 9.dp))
        Text("Queued · sends after this turn", style = RcType.tiny11.copy(color = Rc.faint), modifier = Modifier.padding(top = 3.dp, end = 4.dp))
    }
}

@Composable
private fun PlanBlock(entries: List<PlanEntry>) {
    val hair = Rc.hair
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).drawBehind { drawLine(hair, Offset(0f, 0f), Offset(0f, size.height), 2.dp.toPx()) }.padding(start = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        val done = entries.count { it.status == "completed" }
        Text("Plan · $done of ${entries.size}", style = RcType.tiny11.copy(color = Rc.faint))
        entries.forEach { e ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (e.status) {
                    "completed" -> RcIcon(R.drawable.ic_check, tint = Rc.faint, size = 12.dp)
                    "in_progress" -> StatusDot(SessionState.working, Modifier.size(12.dp))
                    else -> Box(Modifier.size(12.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(4.dp).clip(RoundedCornerShape(2.dp)).background(Rc.faint)) }
                }
                Text(
                    e.content,
                    style = RcType.small11_5.copy(
                        color = when (e.status) { "completed" -> Rc.faint; "in_progress" -> Rc.text; else -> Rc.soft },
                        textDecoration = if (e.status == "completed") TextDecoration.LineThrough else null,
                    ),
                )
            }
        }
    }
}
