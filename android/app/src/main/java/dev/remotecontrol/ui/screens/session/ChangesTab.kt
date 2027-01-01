package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import dev.remotecontrol.model.ChangeFile
import dev.remotecontrol.state.reviewPrompt
import dev.remotecontrol.ui.components.ActionBar
import dev.remotecontrol.ui.components.Segmented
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import androidx.compose.ui.platform.testTag
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.net.RcException
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.RatioBar
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/** Folder of a path ("./" for the root). Session files come first; folders sorted; files by name inside. */
fun groupByFolder(files: List<ChangeFile>): List<Pair<String, List<ChangeFile>>> {
    fun folder(p: String) = p.substringBeforeLast('/', "").ifEmpty { "./" }
    fun groups(fs: List<ChangeFile>) = fs.groupBy { folder(it.path) }.toSortedMap().map { (k, v) -> k to v.sortedBy { it.path.substringAfterLast('/') } }
    val (mine, others) = files.partition { it.fromSession }
    return groups(mine) + groups(others)
}

@Composable
fun ChangesTab(
    s: SessionUi, onAsk: (String) -> Unit, onOpen: (String) -> Unit = {}, onSendReview: (String) -> Unit = {},
    /** The branch row opens the full repository (Status · History · Branches · Stashes). */
    onOpenRepository: () -> Unit = {},
    loadStatus: suspend () -> dev.remotecontrol.model.RepoStatus = { Store.gitStatus(s.summary.id) },
) {
    val id = s.summary.id
    var repo by remember { mutableStateOf<dev.remotecontrol.model.RepoStatus?>(null) }
    LaunchedEffect(id, s.lastSeq / 20) {
        repo = try { loadStatus() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null } // no row when git can't answer
    }
    var otherHere by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var priorPaths by remember { mutableStateOf<List<String>?>(null) }
    var committing by remember { mutableStateOf(false) }
    var message by remember(s.summary.title) { mutableStateOf(s.summary.title) }
    var scope by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(id, s.lastSeq / 20) { Store.launch("Couldn't load the changes") { otherHere = Store.getChanges(id).otherSessionInRepo } }
    val reviewed = Store.reviewed.collectAsState().value[id].orEmpty()
    val comments = Store.comments.collectAsState().value[id].orEmpty()

    val mine = s.changes.filter { it.fromSession }
    val others = s.changes.filter { !it.fromSession }
    val shown = if (scope == 0) mine else s.changes
    val done = mine.count { it.path in reviewed }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 10.dp)) {
            repo?.let { r ->
                item {
                    Group(Modifier.padding(bottom = 8.dp)) {
                        dev.remotecontrol.ui.components.GroupItem(
                            r.branch ?: "Repository", subtitle = dev.remotecontrol.ui.screens.session.git.branchLine(r),
                            leading = { dev.remotecontrol.ui.components.RcIcon(R.drawable.ic_branch, tint = Rc.faint) },
                            trailing = { dev.remotecontrol.ui.components.RcIcon(R.drawable.ic_right, tint = Rc.faint, size = 14.dp) },
                            modifier = Modifier.testTag("repo-row"), onClick = onOpenRepository,
                        )
                    }
                }
            }
            item {
                val add = shown.sumOf { it.added }; val rem = shown.sumOf { it.removed }
                Row(Modifier.fillMaxWidth().padding(horizontal = Rc.gutter, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(files(shown.size), style = RcType.label13, modifier = Modifier.padding(end = 8.dp))
                    Text("+$add", style = RcType.mono11.copy(color = Rc.mint)); Text(" −$rem", style = RcType.mono11.copy(color = Rc.coral))
                    Spacer(Modifier.weight(1f))
                    if (others.isNotEmpty()) Segmented(listOf("This session", "All"), scope, Modifier.width(170.dp)) { scope = it }
                }
                if (mine.isNotEmpty()) Column(Modifier.padding(horizontal = Rc.gutter, vertical = 6.dp)) {
                    Text("$done of ${mine.size} reviewed", style = RcType.small11_5)
                    Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(3.dp)).background(Rc.hair)) {
                        Box(Modifier.fillMaxWidth(done / mine.size.toFloat()).height(3.dp).background(Rc.accent))
                    }
                }
                if (otherHere) Text("Another session is working in this folder.", style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.padding(horizontal = Rc.gutter, vertical = 4.dp))
            }
            if (comments.isNotEmpty()) item {
                Text("Review comments", style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(start = Rc.gutter, top = 12.dp, bottom = 4.dp))
                Group {
                    comments.forEachIndexed { i, c ->
                        val where = "${c.path.substringAfterLast('/')}:${c.line}"
                        if (i > 0) Box(Modifier.fillMaxWidth().padding(start = 12.dp).height(1.dp).background(Rc.hair))
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                Text(where, style = RcType.mono10.copy(color = Rc.faint))
                                Text(c.text, style = RcType.body12_5, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            dev.remotecontrol.ui.components.IconBtn(R.drawable.ic_x, "Remove comment on $where", { Store.removeComment(id, c) }, tint = Rc.faint)
                        }
                    }
                }
            }
            if (shown.isEmpty()) item { EmptyState("No changes yet. Files the agent edits appear here to review.", icon = R.drawable.ic_diff) }
            groupByFolder(shown).forEach { (folder, fs) ->
                item {
                    Text(folder, style = RcType.mono10.copy(color = Rc.faint), modifier = Modifier.padding(start = Rc.gutter, top = 12.dp, bottom = 4.dp))
                    Group {
                        fs.forEachIndexed { i, f ->
                            ChangeRow(f, f.path in reviewed, comments.count { it.path == f.path }, divider = i > 0,
                                onToggle = { Store.toggleReviewed(id, f.path) }, onOpen = { onOpen(f.path) })
                        }
                    }
                }
            }
        }
        if (mine.isNotEmpty() || comments.isNotEmpty()) ActionBar {
            if (mine.isNotEmpty()) RcButton("Discard", ButtonKind.Ghost, Modifier.weight(1f)) { confirmDiscard = true }
            if (comments.isEmpty()) RcButton("Commit ${files(mine.size)}", ButtonKind.Primary, Modifier.weight(1.4f)) { committing = true }
            else {
                if (mine.isNotEmpty()) RcButton("Commit", ButtonKind.Ghost, Modifier.weight(1f)) { committing = true }
                RcButton("Send review (${comments.size})", ButtonKind.Primary, Modifier.weight(1.6f)) { onSendReview(reviewPrompt(comments)) }
            }
        }
    }

    val paths = mine.map { it.path }
    fun discard(confirmPrior: Boolean) = Store.launch("Couldn't discard the changes") {
        try {
            Store.discard(id, paths, confirmPrior); Store.getChanges(id); Store.errors.value = "Discarded ${files(paths.size)}"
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
        Text("${files(paths.size)} from this session", style = RcType.small11_5, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
        BasicTextField(
            message, { message = it }, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent),
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.sunken).padding(12.dp),
        )
        RcButton("Commit changes", modifier = Modifier.fillMaxWidth().padding(top = 14.dp), enabled = message.isNotBlank()) {
            committing = false
            Store.launch("Couldn't commit the changes") { val sha = Store.commit(id, message); Store.getChanges(id); Store.errors.value = "Committed $sha" }
        }
    }
}

private fun files(n: Int) = "$n ${if (n == 1) "file" else "files"}"

@Composable
private fun ChangeRow(f: ChangeFile, reviewed: Boolean, comments: Int, divider: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    val name = f.path.substringAfterLast('/')
    Column {
        if (divider) Box(Modifier.fillMaxWidth().padding(start = 44.dp).height(1.dp).background(Rc.hair))
        Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(end = Rc.itemPadH), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clickable(onClick = onToggle)
                    .semantics { contentDescription = if (reviewed) "$name reviewed" else "Mark $name reviewed" },
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    Modifier.padding(start = Rc.itemPadH).size(16.dp).clip(CircleShape).background(if (reviewed) Rc.accent else Rc.raised)
                        .border(1.5.dp, if (reviewed) Rc.accent else Rc.faint, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { if (reviewed) RcIcon(R.drawable.ic_check, tint = Rc.base, size = 11.dp) }
            }
            Column(Modifier.weight(1f).padding(vertical = 9.dp)) {
                Text(name, style = RcType.mono11.copy(color = if (f.fromSession) Rc.text else Rc.faint), maxLines = 1, overflow = TextOverflow.Ellipsis)
                val caption = listOfNotNull(
                    when (f.status) { "A", "?" -> "new file"; "D" -> "deleted"; else -> null },
                    if (!f.fromSession) "not from this session" else null,
                    if (comments > 0) "$comments comment${if (comments == 1) "" else "s"}" else null,
                ).joinToString(" · ")
                if (caption.isNotEmpty()) Text(caption, style = RcType.small11_5.copy(color = when (f.status) { "A", "?" -> Rc.mint; "D" -> Rc.coral; else -> Rc.faint }))
            }
            RatioBar(f.added, f.removed)
            // one width for every row, so the bars and the numbers stand in columns
            Box(Modifier.widthIn(min = 76.dp), contentAlignment = Alignment.CenterEnd) { dev.remotecontrol.ui.components.DeltaText(f.added, f.removed) }
        }
    }
}
