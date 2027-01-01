package dev.remotecontrol.ui.screens.session

import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.PermissionRequest
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

fun approvalTitle(kind: String) = when (kind) {
    "execute" -> "Run this command?"
    "edit" -> "Edit this file?"
    "delete" -> "Delete this file?"
    "move" -> "Move this file?"
    "fetch" -> "Fetch this page?"
    "browser" -> "Press this button?"
    else -> "Allow this?"
}

/** Collapsed command height: about 4 lines, or 2 while the keyboard is up. Expanded: up to 200 dp, scrolling inside. */
/** While an approval waits, the dock may take most of the space left above the keyboard. */
const val APPROVAL_BOTTOM_FRACTION = 0.8f
private const val REARM_MS = 450L

private const val LINES_COLLAPSED = 4
private const val LINES_COMPACT = 2

/**
 * Sits in the session's bottom slot while anything waits for approval. The command box is capped and scrolls on
 * its own, and the middle of the dock shrinks first, so Deny and Allow are always on screen — even with a
 * 60-line command, large text and the keyboard open. Several pending approvals are stepped through in order.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApprovalDock(
    pending: List<PermissionRequest>,
    project: String,
    agent: String,
    onAnswer: (requestId: String, optionId: String) -> Unit,
    onReplyInstead: (requestId: String, rejectOptionId: String, text: String) -> Unit,
    compact: Boolean = WindowInsets.isImeVisible,
    initialNote: String = "",
) {
    if (pending.isEmpty()) return
    var index by rememberSaveable { mutableIntStateOf(0) }
    val i = index.coerceIn(0, pending.lastIndex)
    val req = pending[i]
    var expanded by rememberSaveable(req.requestId) { mutableStateOf(false) }
    var replying by rememberSaveable(req.requestId) { mutableStateOf(false) }
    var note by rememberSaveable(req.requestId) { mutableStateOf(initialNote) }
    // When the request on screen changes (one was answered), ignore taps briefly so a double tap can't approve the next one.
    var armed by remember { mutableStateOf(true) }
    var shownId by remember { mutableStateOf(req.requestId) }
    LaunchedEffect(req.requestId) {
        if (req.requestId != shownId) {
            shownId = req.requestId
            armed = false
            delay(REARM_MS)
            armed = true
        }
    }
    val answer = { optionId: String -> if (armed) onAnswer(req.requestId, optionId) }

    val deny = req.options.firstOrNull { it.kind == "reject_once" } ?: req.options.firstOrNull { it.kind.startsWith("reject") }
    val allow = req.options.firstOrNull { it.kind == "allow_once" } ?: req.options.firstOrNull { it.kind.startsWith("allow") }
    val always = req.options.firstOrNull { it.kind == "allow_always" }
    val command = req.detail ?: req.title
    val lines = command.lines()
    val lineH = (Rc.codeSp * 1.55f)
    val collapsedLines = if (compact) LINES_COMPACT else LINES_COLLAPSED
    val shape = RoundedCornerShape(20.dp)
    // Swipe right = Allow, left = Deny: the card follows the finger and fills with the answer's colour past the threshold.
    val view = androidx.compose.ui.platform.LocalView.current
    val drag = androidx.compose.runtime.remember(req.requestId) { androidx.compose.animation.core.Animatable(0f) }
    val dragScope = androidx.compose.runtime.rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val threshold = with(density) { 96.dp.toPx() }
    val frac = (drag.value / threshold).coerceIn(-1f, 1f)
    val fill = when {
        frac > 0f -> Rc.accent.copy(alpha = 0.22f * frac)
        frac < 0f -> Rc.coral.copy(alpha = 0.22f * -frac)
        else -> androidx.compose.ui.graphics.Color.Transparent
    }

    Column(
        Modifier.padding(horizontal = Rc.gutter).padding(top = 6.dp, bottom = 8.dp).fillMaxWidth()
            .graphicsLayer { translationX = drag.value; rotationZ = frac * 1.5f }
            .pointerInput(req.requestId, armed) {
                if (!armed) return@pointerInput
                detectHorizontalDragGestures(
                    onDragEnd = {
                        val v = drag.value
                        dragScope.launch {
                            when {
                                v > threshold && allow != null -> { dev.remotecontrol.ui.theme.Haptics.confirm(view); answer(allow.optionId) }
                                v < -threshold && deny != null -> { dev.remotecontrol.ui.theme.Haptics.reject(view); answer(deny.optionId) }
                            }
                            drag.animateTo(0f, dev.remotecontrol.ui.theme.Motion.soft)
                        }
                    },
                    onDragCancel = { dragScope.launch { drag.animateTo(0f, dev.remotecontrol.ui.theme.Motion.soft) } },
                ) { change, dx ->
                    change.consume()
                    val before = drag.value
                    dragScope.launch { drag.snapTo(before + dx) }
                    if ((before < threshold && before + dx >= threshold) || (before > -threshold && before + dx <= -threshold)) dev.remotecontrol.ui.theme.Haptics.tick(view)
                }
            }
            .clip(shape).background(Rc.raised).background(fill).border(1.dp, Rc.amber.copy(alpha = 0.4f), shape)
            .padding(start = 12.dp, end = 12.dp, top = 11.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        // header
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusDot(SessionState.needs_you)
            Text(approvalTitle(req.kind), style = RcType.label13.copy(fontWeight = FontWeight(600)), modifier = Modifier.weight(1f), maxLines = 1)
            if (pending.size > 1) Row(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable { index = (i + 1) % pending.size }.padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${i + 1} of ${pending.size}", style = RcType.tiny11.copy(color = Rc.faint))
                RcIcon(R.drawable.ic_right, tint = Rc.faint, size = 12.dp)
            }
        }
        // middle: shrinks first when space is short, scrolls on its own (header and buttons never do)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(Rc.sunken).animateContentSize()) {
                val cap = if (expanded) 200.dp else (lineH * collapsedLines + 18).dp
                Box(Modifier.fillMaxWidth().heightIn(max = cap).then(if (expanded) Modifier.verticalScroll(rememberScrollState()) else Modifier)) {
                    Text(command, style = RcType.mono11, modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                        overflow = if (expanded) TextOverflow.Clip else TextOverflow.Ellipsis, maxLines = if (expanded) Int.MAX_VALUE else collapsedLines)
                }
                if (lines.size > collapsedLines) Row(
                    Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(start = 10.dp, end = 10.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    RcIcon(R.drawable.ic_expand, tint = Rc.accentHi, size = 12.dp)
                    Text(if (expanded) "Show less" else "Show all ${lines.size} lines", style = RcType.tiny11.copy(color = Rc.accentHi))
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                riskHints(req, project).forEach { h ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        RcIcon(h.icon, tint = if (h.text == "destructive") Rc.coral else Rc.faint, size = 12.dp)
                        Text(h.text, style = RcType.tiny11.copy(color = if (h.text == "destructive") Rc.coral else Rc.soft), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            // reply-instead field (also shown while typing with the keyboard up)
            if ((replying || compact) && deny != null) Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(Rc.sunken).padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    if (note.isEmpty()) Text("Tell $agent what to do instead…", style = RcType.body12_5.copy(color = Rc.faint), maxLines = 1)
                    BasicTextField(note, { note = it }, textStyle = RcType.body12_5, cursorBrush = SolidColor(Rc.accent), singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                Text("Send to $agent", style = RcType.tiny11.copy(color = Rc.accentHi), modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = note.isNotBlank()) { onReplyInstead(req.requestId, deny.optionId, note.trim()) }.padding(horizontal = 8.dp, vertical = 6.dp))
            }
        }
        // the buttons — always rendered, never inside the scrolling part
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            deny?.let { RcButton("Deny", ButtonKind.Ghost, Modifier.weight(1f)) { answer(it.optionId) } }
            allow?.let { RcButton("Allow", ButtonKind.Primary, Modifier.weight(1.4f)) { answer(it.optionId) } }
        }
        if (!compact) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            always?.let {
                val what = command.trim().split(Regex("\\s+")).take(2).joinToString(" ")
                Text("Always allow $what", style = RcType.tiny11.copy(color = Rc.accentHi), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).clickable { answer(it.optionId) })
            } ?: Box(Modifier)
            if (deny != null && !replying) Text("Reply instead", style = RcType.tiny11.copy(color = Rc.accentHi), modifier = Modifier.clickable { replying = true })
        }
    }
}
