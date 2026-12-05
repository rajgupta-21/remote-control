package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.dp
import dev.remotecontrol.md.MarkdownView
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

@Composable
fun ChatTab(s: SessionUi, modifier: Modifier = Modifier) {
    val list = rememberLazyListState()
    val atBottom by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 2 } ?: true } }
    val last = s.timeline.lastOrNull()
    val lastKey = last?.let { it.id + ((it as? Item.AgentText)?.length ?: 0) }
    LaunchedEffect(lastKey) { if (atBottom && s.timeline.isNotEmpty()) list.scrollToItem(s.timeline.lastIndex) }

    if (s.timeline.isEmpty()) { Box(modifier.fillMaxSize()) { EmptyState("Nothing here yet. Send kiro a message below.") }; return }
    LazyColumn(modifier.fillMaxSize(), state = list, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = Rc.gutter, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
        items(s.timeline, key = { it.id }) { item ->
            when (item) {
                is Item.UserMsg -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    Text(item.text, style = RcType.body12_5, modifier = Modifier.widthIn(max = 280.dp).clip(RoundedCornerShape(16.dp, 16.dp, 5.dp, 16.dp)).background(Rc.raised).padding(horizontal = 12.dp, vertical = 9.dp))
                }
                is Item.AgentText -> if (item.thought) Text(item.text, style = RcType.small11_5.copy(color = Rc.faint)) else MarkdownView(item.text)
                is Item.Tool -> ToolLine(item, active = item.id == s.activeToolId)
                is Item.PlanItem -> Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    item.entries.forEach { e ->
                        val mark = when (e.status) { "completed" -> "✓"; "in_progress" -> "›"; else -> "·" }
                        Text("$mark  ${e.content}", style = RcType.small11_5.copy(color = if (e.status == "completed") Rc.faint else Rc.soft))
                    }
                }
                is Item.Notice -> Text(item.text, style = RcType.small11_5.copy(color = if (item.error) Rc.coral else Rc.soft))
                is Item.Queued -> Text("Queued · ${item.text}", style = RcType.small11_5.copy(color = Rc.faint))
            }
        }
    }
}
