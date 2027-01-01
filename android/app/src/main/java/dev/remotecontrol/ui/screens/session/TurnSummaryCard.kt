package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.remotecontrol.model.Item
import dev.remotecontrol.state.turnHeadline
import dev.remotecontrol.R
import dev.remotecontrol.ui.components.RcIcon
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
 * End of a turn at a glance, in one row: how it ended, then files and lines changed, tests, steps and cost. When files
 * changed the whole card opens the Changes tab (a chevron shows it can be tapped); commit and discard live there with
 * their confirmations, so they aren't duplicated here.
 */
@Composable
fun TurnSummaryCard(t: Item.TurnSummary, onReviewChanges: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val tone = when (t.stopReason) { "end_turn" -> Rc.mint; "refusal" -> Rc.coral; else -> Rc.amber }
    val headline = turnHeadline(t.stopReason)
    val opens = t.files.isNotEmpty()
    val details = buildAnnotatedString {
        val sep = { withStyle(SpanStyle(color = Rc.faint)) { append(" · ") } }
        withStyle(SpanStyle(color = if (opens) Rc.text else Rc.soft)) { append(filesLine(t)) }
        t.testsPassed?.let { ok -> sep(); withStyle(SpanStyle(color = if (ok) Rc.mint else Rc.coral)) { append(if (ok) "Tests passed" else "Tests failed") } }
        sep(); withStyle(SpanStyle(color = if (t.failedTools > 0) Rc.amber else Rc.faint)) { append(stepsLine(t)) }
    }
    Row(
        Modifier.fillMaxWidth().testTag("turn-summary").clip(shape).background(Rc.raised).border(1.dp, Rc.hair, shape)
            .then(if (opens) Modifier.clickable(onClickLabel = "Review changes", role = Role.Button, onClick = onReviewChanges) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) { contentDescription = "Turn summary: $headline" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(tone))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row {
                Text(headline, style = RcType.label13.copy(color = Rc.text, fontWeight = FontWeight(600)), modifier = Modifier.weight(1f))
                costText(t.costUsd)?.let { Text(it, style = RcType.small11_5) }
            }
            Text(details, style = RcType.small11_5)
        }
        if (opens) RcIcon(R.drawable.ic_chev, tint = Rc.faint, size = 18.dp)
    }
}
