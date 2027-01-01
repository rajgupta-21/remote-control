package dev.remotecontrol.ui.screens.session

import dev.remotecontrol.net.errorText
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.diff.highlight
import dev.remotecontrol.model.BlameLine
import dev.remotecontrol.model.FileCommit
import dev.remotecontrol.model.ReadReply
import dev.remotecontrol.ui.DiffActions
import dev.remotecontrol.ui.HunkUi
import dev.remotecontrol.ui.age
import dev.remotecontrol.ui.components.ActionBar
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.Segmented
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.diffItems
import dev.remotecontrol.ui.prepareDiff
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lines a..b as the ask prefix and the selection-bar label. */
fun linesLabel(r: IntRange) = if (r.first == r.last) "line ${r.first}" else "lines ${r.first}–${r.last}"

private fun ageOf(unixSeconds: Long) = age(System.currentTimeMillis() - unixSeconds * 1000)

/** One file, full screen: Code (with line selection) · Changes · Blame · History. */
@Composable
fun FileViewScreen(
    id: String,
    path: String,
    highlightLine: Int?,
    onClose: () -> Unit,
    onAsk: (String) -> Unit,
    onAttach: (String) -> Unit,
    source: FileSource = remember(id) { StoreFiles(id) },
    /** The session's approval dock, while an approval is waiting; it takes the place of the selection bar. */
    dock: (@Composable () -> Unit)? = null,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var anchor by rememberSaveable(path) { mutableStateOf<Int?>(null) }
    var end by rememberSaveable(path) { mutableStateOf<Int?>(null) }
    val sel: IntRange? = anchor?.let { a -> val b = end ?: a; minOf(a, b)..maxOf(a, b) }
    val clip = LocalClipboardManager.current
    val ext = path.substringAfterLast('.', "")
    val read by produceState<Result<ReadReply>?>(null, path) { value = runCatching { source.read(path) } }
    val lines = remember(read) { read?.getOrNull()?.text?.lines().orEmpty() }

    RcScreen(
        maxBottomFraction = if (dock != null) APPROVAL_BOTTOM_FRACTION else 0.45f,
        header = {
            Column {
                TopBar(path.substringAfterLast('/'), subtitle = path, onBack = onClose)
                Segmented(listOf("Code", "Changes", "Blame", "History"), tab, Modifier.padding(horizontal = Rc.gutter, vertical = 4.dp)) { tab = it }
            }
        },
        bottom = dock ?: if (tab == 0 && sel != null) ({
            ActionBar {
                RcButton("Ask about ${linesLabel(sel)}", ButtonKind.Primary, Modifier.weight(1f)) { onAsk("In $path ${linesLabel(sel)}: ") }
                RcButton("@ in chat", ButtonKind.Ghost) { onAttach("$path:${sel.first}-${sel.last}") }
                IconBtn(R.drawable.ic_copy, "Copy lines", { clip.setText(AnnotatedString(lines.subList((sel.first - 1).coerceAtLeast(0), sel.last.coerceAtMost(lines.size)).joinToString("\n"))) })
                IconBtn(R.drawable.ic_x, "Clear selection", { anchor = null; end = null })
            }
        }) else null,
    ) {
        when (tab) {
            0 -> CodeView(read, lines, ext, highlightLine, sel) { n -> if (anchor == null || end != null) { anchor = n; end = null } else end = n }
            1 -> ChangesView(path, ext, source, onAsk)
            2 -> BlameView(path, lines, ext, source)
            else -> HistoryView(path, source)
        }
    }
}

@Composable
private fun CodeView(read: Result<ReadReply>?, lines: List<String>, ext: String, highlightLine: Int?, sel: IntRange?, onTap: (Int) -> Unit) {
    val r = read ?: return EmptyState("Loading…")
    val res = r.getOrElse { return EmptyState(errorText("Couldn't open the file", it)) }
    if (res.binary) return EmptyState("Binary file — can't preview")
    val list = rememberLazyListState()
    LaunchedEffect(lines, highlightLine) { if (highlightLine != null && lines.isNotEmpty()) list.scrollToItem((highlightLine - 4).coerceIn(0, lines.lastIndex)) }
    LazyColumn(Modifier.fillMaxWidth(), state = list, contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
        if (res.truncated) item { Text("File too large — showing the first 256 KB", style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.padding(horizontal = Rc.gutter, vertical = 6.dp)) }
        itemsIndexed(lines) { i, l ->
            val n = i + 1
            val bg = when { sel != null && n in sel -> Rc.accent.copy(alpha = 0.18f); n == highlightLine -> Rc.amberWash; else -> Rc.base }
            Row(Modifier.fillMaxWidth().background(bg).clickable { onTap(n) }.padding(end = 10.dp)) {
                Text("$n", style = RcType.mono10.copy(color = Rc.faint), textAlign = TextAlign.End, modifier = Modifier.width(40.dp).padding(end = 8.dp))
                Text(highlight(l, ext), style = RcType.mono10.copy(color = Rc.soft), modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ChangesView(path: String, ext: String, source: FileSource, onAsk: (String) -> Unit) {
    val hunks by produceState<Result<List<HunkUi>>?>(null, path) {
        value = runCatching { val d = source.diff(path); withContext(Dispatchers.Default) { prepareDiff(d.diff) } }
    }
    val clip = LocalClipboardManager.current
    val h = hunks ?: return EmptyState("Loading…")
    val list = h.getOrElse { return EmptyState(errorText("Couldn't load the diff", it)) }
    if (list.isEmpty()) return EmptyState("No uncommitted changes in this file.")
    val actions = remember(path) {
        DiffActions(
            onRevert = null,
            onAskHunk = { onAsk("In $path around line ${it.firstNew}: ") },
            onAskLine = { onAsk("In $path line $it: ") },
            onComment = { },
            onCopy = { clip.setText(AnnotatedString(it)) },
        )
    }
    LazyColumn(Modifier.fillMaxWidth()) { diffItems(list, ext, split = false, actions) }
}

@Composable
private fun BlameView(path: String, lines: List<String>, ext: String, source: FileSource) {
    val blame by produceState<Result<List<BlameLine>>?>(null, path) { value = runCatching { source.blame(path) } }
    val b = blame ?: return EmptyState("Loading…")
    val rows = b.getOrElse { return EmptyState(errorText("Couldn't load blame", it)) }
    if (rows.isEmpty()) return EmptyState("No history for this file yet.")
    LazyColumn(Modifier.fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
        itemsIndexed(rows) { i, bl ->
            val first = i == 0 || rows[i - 1].sha != bl.sha
            Row(Modifier.fillMaxWidth().padding(end = 10.dp)) {
                Column(Modifier.width(92.dp).padding(start = 10.dp, end = 6.dp)) {
                    if (first) {
                        Text(bl.author, style = RcType.small11_5.copy(color = Rc.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${bl.sha.take(7)} · ${ageOf(bl.time)}", style = RcType.mono10.copy(color = Rc.faint), maxLines = 1)
                    }
                }
                Text("${bl.line}", style = RcType.mono10.copy(color = Rc.faint), textAlign = TextAlign.End, modifier = Modifier.width(28.dp).padding(end = 6.dp))
                Text(highlight(lines.getOrElse(bl.line - 1) { "" }, ext), style = RcType.mono10.copy(color = Rc.soft), modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun HistoryView(path: String, source: FileSource) {
    val log by produceState<Result<List<FileCommit>>?>(null, path) { value = runCatching { source.log(path) } }
    val l = log ?: return EmptyState("Loading…")
    val commits = l.getOrElse { return EmptyState(errorText("Couldn't load history", it)) }
    if (commits.isEmpty()) return EmptyState("Not committed yet.")
    LazyColumn(Modifier.fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
        item {
            dev.remotecontrol.ui.components.Group {
                commits.forEachIndexed { i, c ->
                    dev.remotecontrol.ui.components.GroupItem(c.subject, divider = i > 0, subtitle = "${c.sha.take(7)} · ${c.author} · ${ageOf(c.time)}", subtitleMono = true)
                }
            }
        }
    }
}
