package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.remotecontrol.model.PermissionRequest
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

fun approvalTitle(kind: String) = when (kind) {
    "execute" -> "Run this command?"
    "edit" -> "Edit this file?"
    "delete" -> "Delete this file?"
    "move" -> "Move this file?"
    "fetch" -> "Fetch this page?"
    else -> "Allow this?"
}

/** Docks over the composer with an amber edge. Same choices as the notification. */
@Composable
fun ApprovalDock(
    pending: List<PermissionRequest>,
    project: String,
    agent: String,
    onAnswer: (requestId: String, optionId: String) -> Unit,
    onReplyInstead: (requestId: String, rejectOptionId: String, text: String) -> Unit,
) {
    val req = pending.first()
    LegacyDock(req) { onAnswer(req.requestId, it) }
}

@Composable
private fun LegacyDock(req: PermissionRequest, onAnswer: (String) -> Unit) {
    val deny = req.options.firstOrNull { it.kind == "reject_once" } ?: req.options.firstOrNull { it.kind.startsWith("reject") }
    val allow = req.options.firstOrNull { it.kind == "allow_once" } ?: req.options.firstOrNull { it.kind.startsWith("allow") }
    val always = req.options.firstOrNull { it.kind == "allow_always" }
    Column(
        Modifier.padding(horizontal = 10.dp).padding(bottom = 12.dp).navigationBarsPadding().fillMaxWidth()
            .clip(RoundedCornerShape(22.dp)).background(Rc.raised).border(1.dp, Rc.amber.copy(alpha = 0.35f), RoundedCornerShape(22.dp)).padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusDot(SessionState.needs_you)
            Text(approvalTitle(req.kind), style = RcType.label13.copy(fontWeight = androidx.compose.ui.text.font.FontWeight(600)))
        }
        Text(
            req.detail ?: req.title, style = RcType.mono11,
            modifier = Modifier.padding(top = 10.dp, bottom = 12.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Rc.sunken).padding(horizontal = 10.dp, vertical = 9.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            deny?.let { RcButton("Deny", ButtonKind.Ghost, Modifier.weight(1f)) { onAnswer(it.optionId) } }
            allow?.let { RcButton("Allow", ButtonKind.Primary, Modifier.weight(1.4f)) { onAnswer(it.optionId) } }
        }
        always?.let {
            val what = (req.detail ?: req.title).trim().split(Regex("\\s+")).firstOrNull().orEmpty()
            Text(
                "Always allow $what in this session", style = RcType.body12_5.copy(color = Rc.accentHi), textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp).clickable { onAnswer(it.optionId) },
            )
        }
    }
}
