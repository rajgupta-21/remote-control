package dev.remotecontrol.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.state.BoardColumn
import dev.remotecontrol.state.boardColumns
import dev.remotecontrol.ui.components.DeltaText
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/** The dot shown in a column header: the state that column is about. */
private fun columnDot(c: BoardColumn) = when (c) {
    BoardColumn.Working -> SessionState.working
    BoardColumn.NeedsYou -> SessionState.needs_you
    BoardColumn.Review -> SessionState.done
    BoardColumn.Finished -> SessionState.ended
}

private val EMPTY_TEXT = mapOf(
    BoardColumn.Working to "No agent is working.",
    BoardColumn.NeedsYou to "Nothing is waiting for you.",
    BoardColumn.Review to "No changes to review.",
    BoardColumn.Finished to "Nothing finished yet.",
)

/**
 * Sessions as a board: Working · Needs you · Review · Finished ([boardColumn][dev.remotecontrol.state.boardColumn]).
 * Columns scroll sideways on a phone; each column scrolls on its own. Tapping a card opens the session.
 */
@Composable
fun SessionBoard(sessions: List<SessionSummary>, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val cols = boardColumns(sessions)
    LazyRow(
        modifier.fillMaxSize().testTag("session-board"),
        contentPadding = PaddingValues(horizontal = Rc.gutter, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(BoardColumn.entries, key = { it.name }) { c ->
            val list = cols[c].orEmpty()
            Column(
                Modifier.width(248.dp).testTag("board-col-${c.name}").clip(RoundedCornerShape(14.dp)).background(Rc.sunken).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusDot(columnDot(c))
                    Text(c.label, style = RcType.label13, modifier = Modifier.weight(1f))
                    Text("${list.size}", style = RcType.small11_5, modifier = Modifier.testTag("board-count-${c.name}"))
                }
                if (list.isEmpty()) Text(EMPTY_TEXT.getValue(c), style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp))
                else LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(list, key = { it.id }) { s -> BoardCard(s) { onOpen(s.id) } }
                }
            }
        }
    }
}

@Composable
private fun BoardCard(s: SessionSummary, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().testTag("board-card-${s.id}").clip(RoundedCornerShape(12.dp)).background(Rc.raised).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(s.title, style = RcType.label13, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(s.project, s.worktree?.branch).joinToString(" · "), style = RcType.small11_5, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Rc.space.s)) {
            s.schedule?.let { ScheduleTagChip(it.name) }
            Text(dev.remotecontrol.ui.agoText(s.updatedAt).orEmpty(), style = RcType.small11_5.copy(color = Rc.faint), maxLines = 1, modifier = Modifier.weight(1f))
            DeltaText(s.added, s.removed)
        }
    }
}
