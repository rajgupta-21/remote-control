package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.remotecontrol.model.MemoryEntry
import dev.remotecontrol.ui.components.ContextRing
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

// One-line chat notes for what rc's AI did by itself: project memory, tidied context, usage limits. No settings.

private val CLI_NAMES = mapOf("claude" to "Claude", "kiro" to "Kiro")
fun cliDisplayName(id: String): String = CLI_NAMES[id] ?: id

fun memoryLine(count: Int): String = "Remembered $count ${if (count == 1) "thing" else "things"} about this project"

fun failoverLine(from: String, to: String): String = "${cliDisplayName(from)} reached its limit — continued with ${cliDisplayName(to)}"

/** "Usage limit — resets at 14:30" (today), "…resets Tue 14:30" (this week), "…resets 12 Jan" (later), in local time. */
fun limitLine(resetsAt: String, zone: ZoneId = ZoneId.systemDefault(), now: ZonedDateTime = ZonedDateTime.now(zone)): String {
    val at = runCatching { Instant.parse(resetsAt).atZone(zone) }.getOrNull() ?: return "Usage limit — waiting for it to reset"
    val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())
    val time = at.format(DateTimeFormatter.ofPattern("HH:mm", Locale.US))
    val wh = when {
        days <= 0L -> "at $time"
        days < 7L -> at.format(DateTimeFormatter.ofPattern("EEE", Locale.US)) + " " + time
        else -> at.format(DateTimeFormatter.ofPattern("d MMM", Locale.US))
    }
    return "Usage limit — resets $wh"
}

private fun sourceLabel(from: String) = when (from) {
    "decision" -> "Decision"
    "claude" -> "From Claude's memory"
    "kiro" -> "From Kiro's steering"
    else -> "Your note"
}

/** A quiet chat line; [onClick] makes it tappable (accent colour). */
@Composable
fun AiLine(text: String, onClick: (() -> Unit)? = null, tag: String? = null) {
    Text(
        text,
        style = RcType.small11_5.copy(color = if (onClick != null) Rc.accentHi else Rc.soft),
        modifier = Modifier
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .padding(vertical = 2.dp),
    )
}

/** The list behind "Remembered N things about this project". */
@Composable
fun MemorySheet(items: List<MemoryEntry>, onDismiss: () -> Unit) {
    RcSheet(onDismiss = onDismiss, title = "What this session remembers") {
        Column(Modifier.fillMaxWidth()) {
            items.forEachIndexed { i, e -> GroupItem(e.title, subtitle = sourceLabel(e.from), divider = i > 0) }
        }
    }
}

/** The context ring for the top bar; long-press shows the percent. */
@Composable
fun ContextMeter(fraction: Float) {
    var tip by remember { mutableStateOf(false) }
    val pct = (fraction * 100).toInt()
    Box(
        Modifier.size(36.dp).pointerInput(Unit) { detectTapGestures(onLongPress = { tip = true }) }
            .semantics { contentDescription = "Context $pct% full" }.testTag("context-meter"),
        contentAlignment = Alignment.Center,
    ) {
        ContextRing(fraction, Modifier.size(16.dp))
        DropdownMenu(tip, { tip = false }, containerColor = Rc.raised2) {
            Text("$pct% of the context used", style = RcType.body13, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
        }
    }
}
