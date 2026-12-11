package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.remotecontrol.model.Item
import dev.remotecontrol.state.turnHeadline
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import java.util.Locale

/** "2 files changed · +14 −3", or "No files changed". */
internal fun filesLine(t: Item.TurnSummary): String =
    if (t.files.isEmpty()) "No files changed"
    else "${t.files.size} ${if (t.files.size == 1) "file" else "files"} changed · +${t.added} −${t.removed}"

/** "5 steps · 1 failed". */
internal fun stepsLine(t: Item.TurnSummary): String =
    "${t.tools} ${if (t.tools == 1) "step" else "steps"}" + if (t.failedTools > 0) " · ${t.failedTools} failed" else ""

/** "$0.25", "<$0.01", or null when the agent reports no cost. */
internal fun costText(usd: Double?): String? = when {
    usd == null || usd <= 0.0 -> null
    usd < 0.01 -> "<$0.01"
    else -> "$" + String.format(Locale.US, "%.2f", usd)
}

/**
 * End of a turn at a glance: how it ended, files and lines changed, tests, steps, cost. "Review changes" opens the
 * Changes tab, where commit and discard live with their confirmations (not duplicated here).
 */
@Composable
fun TurnSummaryCard(t: Item.TurnSummary, onReviewChanges: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val tone = when (t.stopReason) { "end_turn" -> Rc.mint; "refusal" -> Rc.coral; else -> Rc.amber }
    val headline = turnHeadline(t.stopReason)
    Column(
        Modifier.fillMaxWidth().testTag("turn-summary").clip(shape).background(Rc.raised).border(1.dp, Rc.hair, shape).padding(12.dp)
            .semantics(mergeDescendants = false) { contentDescription = "Turn summary: $headline" },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(tone))
            Text(headline, style = RcType.label13.copy(color = Rc.text, fontWeight = FontWeight(600)), modifier = Modifier.padding(start = 8.dp))
        }
        Text(filesLine(t), style = RcType.small11_5.copy(color = if (t.files.isEmpty()) Rc.soft else Rc.text))
        t.testsPassed?.let { ok ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(if (ok) Rc.mint else Rc.coral))
                Text(if (ok) "Tests passed" else "Tests failed", style = RcType.small11_5.copy(color = if (ok) Rc.mint else Rc.coral), modifier = Modifier.padding(start = 6.dp))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stepsLine(t), style = RcType.small11_5.copy(color = if (t.failedTools > 0) Rc.amber else Rc.faint))
            costText(t.costUsd)?.let { Text(it, style = RcType.small11_5.copy(color = Rc.faint)) }
        }
        if (t.files.isNotEmpty()) RcButton("Review changes", ButtonKind.Ghost, Modifier.padding(top = 2.dp), onClick = onReviewChanges)
    }
}
