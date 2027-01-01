package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.clickable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import dev.remotecontrol.ui.components.Group
import androidx.compose.foundation.verticalScroll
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

/** The conversation: user bubbles, agent text, one quiet line per tool call, a card per sub-agent (tap to open it), the plan, and queued follow-ups. */
@Composable
fun ChatTab(s: SessionUi, modifier: Modifier = Modifier, sendNow: ((queueId: String) -> Unit)? = null, onOpenAgent: (agentId: String) -> Unit = {},
    /** Tapping a file path in a reply (`src/a.ts:42`). Null: paths are not tappable. */
    onOpenPath: ((dev.remotecontrol.md.ChatPath) -> Unit)? = null,
    /** Tapping a turn's summary card (when files changed) opens the Changes tab. */
    onReviewChanges: () -> Unit = {},
    /** Hoist this to keep the scroll position when the chat leaves the screen (for example while a sub-agent is open). */
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    /** Tapping "…continued with Kiro" opens the session that took the task over. */
    onOpenSession: (sessionId: String) -> Unit = {},
    /** The browser card's buttons: open the live view, and take over there at once. */
    onBrowser: (takeOver: Boolean) -> Unit = {},
) {
    var memoryOpen by remember { mutableStateOf<List<dev.remotecontrol.model.MemoryEntry>?>(null) }
    memoryOpen?.let { MemorySheet(it) { memoryOpen = null } }
    /** Queued items the user pushed with "Send now", until the daemon starts them. */
    var pushed by remember { mutableStateOf(emptySet<String>()) }
    val list = listState
    val noAnim = dev.remotecontrol.ui.components.animationsOff()
    val rise = with(androidx.compose.ui.platform.LocalDensity.current) { 6.dp.roundToPx() }
    val settle = with(androidx.compose.ui.platform.LocalDensity.current) { 4.dp.roundToPx() }
    val working = workingLine(s)
    // When this turn's working line first appeared (reset per user message), for its elapsed time.
    val turnKey = s.timeline.lastOrNull { it is Item.UserMsg }?.id
    val startedAt = remember(turnKey, working != null) { System.currentTimeMillis() }

    // Follow the newest output until the user drags up to read; scrolling back to the end follows again.
    // Start following only when the list is at its end: coming back to a chat that was scrolled up must not jump down.
    var follow by remember { mutableStateOf(!list.canScrollForward) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { i ->
            when (i) {
                is androidx.compose.foundation.interaction.DragInteraction.Start -> dragging = true
                is androidx.compose.foundation.interaction.DragInteraction.Stop, is androidx.compose.foundation.interaction.DragInteraction.Cancel -> dragging = false
            }
        }
    }
    LaunchedEffect(list) {
        androidx.compose.runtime.snapshotFlow { list.canScrollForward to dragging }.collect { (more, drag) ->
            if (!more) follow = true else if (drag) follow = false
        }
    }
    val last = s.timeline.lastOrNull()
    val lastKey = last?.let { it.id + ((it as? Item.AgentText)?.length ?: 0) }
    val rows = remember(s.timeline) { groupTools(s.timeline) }
    val total = rows.size + 1 // + the working-line slot
    // Scroll to the very end (offset past the last item is clamped), so a long final message shows its end.
    LaunchedEffect(lastKey, total, follow, working) { if (follow && s.timeline.isNotEmpty()) list.scrollToItem(total - 1, Int.MAX_VALUE) }

    if (s.timeline.isEmpty()) { NewChat(s.summary, modifier); return }
    val opener = remember(s.summary.cwd, onOpenPath) { onOpenPath?.let { dev.remotecontrol.md.PathOpener(s.summary.cwd, it) } }
    androidx.compose.runtime.CompositionLocalProvider(dev.remotecontrol.md.LocalPathOpener provides opener) {
    Box(modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize().testTag("chat-list"), state = list, contentPadding = PaddingValues(horizontal = Rc.gutter, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(rows, key = { r -> if (r is ToolGroup) r.id else (r as Item).id }) { item ->
            when (item) {
                is ToolGroup -> ToolGroupLine(item, s.activeToolId)
                is Item.UserMsg -> UserBubble(item.text, item.attachments)
                is Item.Queued -> QueuedBubble(
                    item.text,
                    onSendNow = item.queueId?.takeIf { sendNow != null && it !in pushed }?.let { q -> { pushed = pushed + q; sendNow!!(q) } },
                    stopping = item.queueId != null && item.queueId in pushed,
                )
                // Messages are selectable in place (long-press a word, drag the handles, Copy). One container per
                // message: a lazy list drops off-screen items, so selection across messages can't work anyway.
                is Item.AgentText -> SelectionContainer { when {
                    item.thought -> Text(item.text, style = RcType.small11_5.copy(color = Rc.faint))
                    item === last && working == null && s.summary.state != SessionState.ended && trailingQuestion(item.text) != null -> {
                        val q = trailingQuestion(item.text)!!
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            item.text.trimEnd().removeSuffix(q).trimEnd().takeIf { it.isNotEmpty() }?.let { MarkdownView(it) }
                            ProseQuestion(q)
                        }
                    }
                    else -> MarkdownView(item.text)
                } }
                is Item.Tool ->
                    if (item.subAgent != null) AgentCard(s.agents.firstOrNull { it.id == item.id }, item, onOpen = { onOpenAgent(item.id) })
                    else ToolLine(item, active = item.id == s.activeToolId)
                is Item.Browser -> dev.remotecontrol.ui.screens.session.browser.BrowserCard(item.view, agentName(s.summary.cli), onWatch = { onBrowser(false) }, onTakeOver = { onBrowser(true) })
                is Item.PlanItem -> PlanBlock(item.entries)
                is Item.Notice -> SelectionContainer { Text(item.text, style = RcType.small11_5.copy(color = if (item.error) Rc.coral else Rc.soft)) }
                is Item.TurnSummary -> TurnSummaryCard(item, onReviewChanges)
                is Item.Memory -> AiLine(memoryLine(item.items.size), onClick = { memoryOpen = item.items }, tag = "memory-line")
                is Item.Limit -> AiLine(limitLine(item.resetsAt))
                is Item.Failover -> AiLine(failoverLine(item.from, item.to), onClick = { onOpenSession(item.sessionId) }, tag = "failover-line")
                else -> Unit
            }
        }
        item(key = "working") {
            androidx.compose.animation.AnimatedVisibility(
                visible = working != null,
                enter = if (noAnim) androidx.compose.animation.EnterTransition.None else
                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.SLOW, easing = androidx.compose.animation.core.FastOutSlowInEasing)) +
                        androidx.compose.animation.slideInVertically(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.SLOW, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { rise },
                exit = if (noAnim) androidx.compose.animation.ExitTransition.None else
                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.MED, easing = androidx.compose.animation.core.FastOutSlowInEasing)) +
                        androidx.compose.animation.slideOutVertically(androidx.compose.animation.core.tween(dev.remotecontrol.ui.theme.Motion.MED, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { settle },
            ) {
                // Keep the last shown phase while fading out.
                val shown = remember { mutableStateOf(Working(null)) }
                if (working != null) shown.value = working
                WorkingLine(shown.value, startedAt, noAnim)
            }
        }
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = !follow, modifier = Modifier.align(Alignment.BottomEnd).padding(end = Rc.gutter, bottom = 12.dp),
        enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut(),
    ) {
        Text(
            "↓ Latest", style = RcType.label13.copy(color = Rc.accentHi),
            modifier = Modifier.testTag("jump-latest").clip(RoundedCornerShape(999.dp)).background(Rc.raised2)
                .clickable { follow = true }.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
    }
    } // LocalPathOpener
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
            SelectionContainer { Text(text, style = RcType.body13) }
        }
    }
}

/** A plain-text question the agent ended its turn with, highlighted so it isn't missed. */
@Composable
private fun ProseQuestion(q: String) {
    Column(
        Modifier.fillMaxWidth().testTag("prose-question").clip(RoundedCornerShape(12.dp)).background(Rc.amberWash)
            .drawBehind { drawRect(Rc.amber, Offset.Zero, androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)) }
            .padding(start = 14.dp, end = 12.dp, top = 9.dp, bottom = 10.dp),
    ) {
        Text("? Waiting for your answer", style = RcType.tiny11.copy(color = Rc.amber, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
        Text(q, style = RcType.body13, modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
private fun QueuedBubble(text: String, onSendNow: (() -> Unit)? = null, stopping: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(start = 46.dp), horizontalAlignment = Alignment.End) {
        Text(text, style = RcType.body13.copy(color = Rc.soft), modifier = Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)).background(Rc.sunken).padding(horizontal = 12.dp, vertical = 9.dp))
        Row(Modifier.padding(top = 3.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (stopping) "Stopping current turn…" else "Queued · sends after this turn", style = RcType.tiny11.copy(color = Rc.faint))
            if (onSendNow != null) Text(
                "Send now", style = RcType.tiny11.copy(color = Rc.accentHi, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                modifier = Modifier.testTag("send-now").clip(RoundedCornerShape(8.dp)).background(Rc.accentWash).clickable(onClick = onSendNow).padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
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

/** A chat nobody has written in yet: where it will work and how, so the first message can be short. */
@Composable
private fun NewChat(s: dev.remotecontrol.model.SessionSummary, modifier: Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState()).testTag("new-chat"), verticalArrangement = Arrangement.Center) {
        EmptyState("What should ${agentName(s.cli)} do in ${s.project}? Write it below.", icon = R.drawable.ic_msg)
        Group {
            listOfNotNull(
                "Folder" to s.cwd.split('/').filter { it.isNotEmpty() }.takeLast(2).joinToString("/"),
                s.branch?.let { "Branch" to it },
                s.model?.let { "Model" to it },
                "Asks before" to when (s.askBefore) { dev.remotecontrol.model.AskBefore.everything -> "Everything"; dev.remotecontrol.model.AskBefore.risky -> "Risky actions"; dev.remotecontrol.model.AskBefore.nothing -> "Nothing" },
            ).forEachIndexed { i, (label, value) ->
                Row(Modifier.fillMaxWidth().drawBehind { if (i > 0) drawLine(Rc.hair, androidx.compose.ui.geometry.Offset(0f, 0f), androidx.compose.ui.geometry.Offset(size.width, 0f), 1.dp.toPx()) }
                    .padding(horizontal = Rc.itemPadH, vertical = Rc.itemPadV), horizontalArrangement = Arrangement.spacedBy(Rc.space.l)) {
                    Text(label, style = RcType.body13.copy(color = Rc.soft))
                    Text(value, style = RcType.body13, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
        }
    }
}
