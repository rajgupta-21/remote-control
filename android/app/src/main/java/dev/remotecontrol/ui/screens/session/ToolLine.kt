package dev.remotecontrol.ui.screens.session

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.constants.Constants
import dev.remotecontrol.model.Item
import dev.remotecontrol.ui.components.DeltaText
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.shimmer
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

fun toolIcon(t: Item.Tool): Int = when {
    t.subAgent != null -> R.drawable.ic_agents
    else -> when (t.kind) {
        "read" -> R.drawable.ic_eye
        "search" -> R.drawable.ic_search
        "fetch" -> R.drawable.ic_globe
        "edit", "delete", "move" -> R.drawable.ic_edit
        "execute" -> R.drawable.ic_term
        "think" -> R.drawable.ic_spark
        else -> R.drawable.ic_zap
    }
}

/** One quiet line per tool call; tap to see its output. The active one shimmers. */
@Composable
fun ToolLine(t: Item.Tool, active: Boolean) {
    var open by remember { mutableStateOf(false) }
    var all by remember { mutableStateOf(false) }
    val failed = t.status == "failed"
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = t.output != null) { open = !open }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RcIcon(toolIcon(t), tint = if (failed) Rc.coral else Rc.faint, size = 14.dp)
            Text(
                t.subAgent?.let { "Started agent $it" } ?: t.title,
                style = RcType.small11_5.copy(color = if (failed) Rc.coral else Rc.soft, fontSize = RcType.small11_5.fontSize * 1.04f),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).shimmer(active),
            )
            DeltaText(t.added, t.removed)
        }
        if (open && t.output != null) {
            val lines = t.output.lines()
            val shown = if (all) lines else lines.take(Constants.TOOL_OUTPUT_PREVIEW_LINES)
            Column(Modifier.padding(start = 22.dp, top = 4.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Rc.sunken).padding(10.dp)) {
                Text(shown.joinToString("\n"), style = RcType.mono10.copy(color = Rc.soft))
                if (!all && lines.size > shown.size) Text("Show all ${lines.size} lines", style = RcType.small11_5.copy(color = Rc.accentHi), modifier = Modifier.padding(top = 6.dp).clickable { all = true })
            }
        }
    }
}
