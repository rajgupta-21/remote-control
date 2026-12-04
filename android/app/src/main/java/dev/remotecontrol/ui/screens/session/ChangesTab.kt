package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.DiffReply
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.net.RcException
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.DiffView
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RatioBar
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

@Composable
fun ChangesTab(s: SessionUi, onAsk: (String) -> Unit) {
    val id = s.summary.id
    var otherHere by remember { mutableStateOf(false) }
    val open = remember { mutableStateMapOf<String, DiffReply?>() }
    var confirmDiscard by remember { mutableStateOf(false) }
    var priorPaths by remember { mutableStateOf<List<String>?>(null) }
    var committing by remember { mutableStateOf(false) }
    var message by remember(s.summary.title) { mutableStateOf(s.summary.title) }
    LaunchedEffect(id, s.lastSeq / 20) { Store.launch { otherHere = Store.getChanges(id).otherSessionInRepo } }

    val mine = s.changes.filter { it.fromSession }
    val others = s.changes.filter { !it.fromSession }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 10.dp)) {
            item {
                val add = mine.sumOf { it.added }; val rem = mine.sumOf { it.removed }
                Text("${mine.size} files · +$add −$rem", style = RcType.small11_5, modifier = Modifier.padding(horizontal = Rc.gutter, vertical = 4.dp))
                if (otherHere) Text("Another session is working in this folder.", style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.padding(horizontal = Rc.gutter, vertical = 4.dp))
            }
            if (s.changes.isEmpty()) item { EmptyState("No changes yet.") }
            item {
                if (s.changes.isNotEmpty()) Group {
                    (mine + others).forEachIndexed { i, f ->
                        val isOpen = f.path in open
                        GroupItem(
                            f.path, mono = true, divider = i > 0,
                            subtitle = if (!f.fromSession) "Not from this session" else null,
                            titleColor = if (f.fromSession) Rc.text else Rc.faint,
                            leading = { RcIcon(if (isOpen) R.drawable.ic_down else R.drawable.ic_chev) },
                            trailing = { RatioBar(f.added, f.removed) },
                            onClick = {
                                if (isOpen) open.remove(f.path) else {
                                    open[f.path] = null
                                    Store.launch { open[f.path] = Store.getDiff(id, f.path) }
                                }
                            },
                        )
                        if (isOpen) {
                            val d = open[f.path]
                            if (d == null) Text("Loading…", style = RcType.small11_5, modifier = Modifier.padding(12.dp))
                            else DiffView(d.diff, f.path, d.truncated) { line -> onAsk("In ${f.path} line $line: ") }
                        }
                    }
                }
            }
        }
        if (mine.isNotEmpty()) Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RcButton("Discard", ButtonKind.Ghost, Modifier.weight(1f)) { confirmDiscard = true }
            RcButton("Commit changes", ButtonKind.Primary, Modifier.weight(1.4f)) { committing = true }
        }
    }

    val paths = mine.map { it.path }
    fun discard(confirmPrior: Boolean) = Store.launch {
        try {
            Store.discard(id, paths, confirmPrior); Store.getChanges(id); Store.errors.value = "Discarded ${paths.size} files"
        } catch (e: RcException) {
            if (e.code == "conflict" && e.paths != null) priorPaths = e.paths else throw e
        }
    }
    if (confirmDiscard) AlertDialog(
        onDismissRequest = { confirmDiscard = false }, containerColor = Rc.raised,
        title = { Text("Discard this session's changes?", style = RcType.sheet16) },
        text = { Text(paths.joinToString("\n"), style = RcType.mono11.copy(color = Rc.soft)) },
        confirmButton = { TextButton({ confirmDiscard = false; discard(false) }) { Text("Discard", style = RcType.label13.copy(color = Rc.coral)) } },
        dismissButton = { TextButton({ confirmDiscard = false }) { Text("Keep", style = RcType.label13) } },
    )
    priorPaths?.let { pp ->
        AlertDialog(
            onDismissRequest = { priorPaths = null }, containerColor = Rc.raised,
            title = { Text("Your own edits will be lost too", style = RcType.sheet16) },
            text = { Text("These files also had your own uncommitted edits, which will be lost:\n\n" + pp.joinToString("\n"), style = RcType.body12_5.copy(color = Rc.soft)) },
            confirmButton = { TextButton({ priorPaths = null; discard(true) }) { Text("Discard anyway", style = RcType.label13.copy(color = Rc.coral)) } },
            dismissButton = { TextButton({ priorPaths = null }) { Text("Keep", style = RcType.label13) } },
        )
    }
    if (committing) RcSheet({ committing = false }) {
        Text("Commit changes", style = RcType.sheet16)
        Text("${paths.size} files from this session", style = RcType.small11_5, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
        BasicTextField(
            message, { message = it }, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent),
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.sunken).padding(12.dp),
        )
        RcButton("Commit changes", modifier = Modifier.fillMaxWidth().padding(top = 14.dp), enabled = message.isNotBlank()) {
            committing = false
            Store.launch { val sha = Store.commit(id, message); Store.getChanges(id); Store.errors.value = "Committed $sha" }
        }
    }
}
