package dev.remotecontrol.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.remotecontrol.diff.highlight
import dev.remotecontrol.diff.parseDiff
import dev.remotecontrol.model.LineType
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/** Unified diff with gutter marks and light syntax colour. Long-press a line to ask about it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DiffView(diff: String, path: String, truncated: Boolean, onLongPress: (Int) -> Unit) {
    val ext = path.substringAfterLast('.', "")
    val hunks = remember(diff) { parseDiff(diff) }
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        if (hunks.isEmpty()) Text("No textual changes.", style = RcType.small11_5, modifier = Modifier.padding(10.dp))
        Column(Modifier.horizontalScroll(scroll)) {
            hunks.forEach { h ->
                Text(h.header.substringAfter("@@ ").substringAfter("@@").trim().ifEmpty { h.header }, style = RcType.mono10.copy(color = Rc.faint), modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                h.lines.forEach { l ->
                    val (bg, mark, markColor) = when (l.type) {
                        LineType.Add -> Triple(Rc.mintWash, "+", Rc.mint)
                        LineType.Del -> Triple(Rc.coralWash, "−", Rc.coral)
                        LineType.Ctx -> Triple(Rc.raised, " ", Rc.faint)
                    }
                    val no = l.newNo ?: l.oldNo ?: 0
                    Row(Modifier.background(bg).combinedClickable(onClick = {}, onLongClick = { onLongPress(no) }).padding(end = 12.dp)) {
                        Text("$no", style = RcType.mono10.copy(color = Rc.faint), textAlign = TextAlign.End, modifier = Modifier.width(34.dp).padding(end = 6.dp))
                        Text(mark, style = RcType.mono10.copy(color = markColor), modifier = Modifier.width(12.dp))
                        Text(if (l.type == LineType.Ctx) highlight(l.text, ext) else highlight(l.text, ext), style = RcType.mono10.copy(color = if (l.type == LineType.Ctx) Rc.soft else Rc.text), softWrap = false)
                    }
                }
            }
        }
        if (truncated) Text("Diff too large — showing first 256 KB", style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.padding(10.dp))
    }
}
