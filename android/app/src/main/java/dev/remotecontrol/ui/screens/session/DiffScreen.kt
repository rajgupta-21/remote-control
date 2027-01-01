package dev.remotecontrol.ui.screens.session

import dev.remotecontrol.net.errorText
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.ChangeFile
import dev.remotecontrol.model.DiffReply
import dev.remotecontrol.net.RcException
import dev.remotecontrol.state.ReviewComment
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.DiffActions
import dev.remotecontrol.ui.HunkUi
import dev.remotecontrol.ui.components.ActionBar
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.Segmented
import dev.remotecontrol.ui.diffItems
import dev.remotecontrol.ui.prepareDiff
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private sealed interface DiffLoad {
    data object Loading : DiffLoad
    data class Ready(val hunks: List<HunkUi>, val truncated: Boolean) : DiffLoad
    data class Failed(val message: String) : DiffLoad
}

/** Header subtitle: "src/lib · 1 of 2 · +2 −1". */
fun diffSubtitle(f: ChangeFile, i: Int, n: Int): String {
    val dir = f.path.substringBeforeLast('/', "")
    return listOfNotNull(dir.ifEmpty { null }, "${i + 1} of $n", "+${f.added} −${f.removed}").joinToString(" · ")
}

/** One changed file at a time, full screen. Paging through files, review marks, hunk revert, ask and comment. */
@Composable
fun DiffScreen(
    id: String,
    files: List<ChangeFile>,
    startPath: String,
    onClose: () -> Unit,
    onAsk: (String) -> Unit,
    loadDiff: suspend (String) -> DiffReply = { Store.getDiff(id, it) },
    /** The session's approval dock, while an approval is waiting; it takes the place of the bottom bar. */
    dock: (@Composable () -> Unit)? = null,
    /** Where parsing and word diff run; tests may pass a direct dispatcher. */
    parseOn: kotlin.coroutines.CoroutineContext = Dispatchers.Default,
) {
    var index by rememberSaveable { mutableIntStateOf(files.indexOfFirst { it.path == startPath }.coerceAtLeast(0)) }
    var split by rememberSaveable { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }
    var reverting by remember { mutableStateOf<HunkUi?>(null) }
    var commenting by remember { mutableStateOf<Int?>(null) }
    if (files.isEmpty()) { RcScreen(header = { BackRow("No changes", null, onClose) }) { EmptyState("No changes.") }; return }
    val i = index.coerceIn(0, files.lastIndex)
    val f = files[i]
    val reviewed = Store.reviewed.collectAsState().value[id].orEmpty()
    val isReviewed = f.path in reviewed
    val clip = LocalClipboardManager.current
    val load by produceState<DiffLoad>(DiffLoad.Loading, f.path, reload) {
        value = DiffLoad.Loading
        value = try {
            val r = loadDiff(f.path)
            DiffLoad.Ready(withContext(parseOn) { prepareDiff(r.diff) }, r.truncated)
        } catch (e: Exception) { DiffLoad.Failed(errorText("Couldn't load the diff", e)) }
    }
    val list = rememberLazyListState()
    LaunchedEffect(f.path) { list.scrollToItem(0) }
    val ext = f.path.substringAfterLast('.', "")
    val actions = remember(f.path) {
        DiffActions(
            onRevert = { reverting = it },
            onAskHunk = { h -> onAsk("In ${f.path} around line ${h.firstNew}: ") },
            onAskLine = { n -> onAsk("In ${f.path} line $n: ") },
            onComment = { n -> commenting = n },
            onCopy = { clip.setText(AnnotatedString(it)) },
        )
    }

    RcScreen(
        maxBottomFraction = if (dock != null) APPROVAL_BOTTOM_FRACTION else 0.45f,
        header = {
            Column {
                BackRow(f.path.substringAfterLast('/'), diffSubtitle(f, i, files.size), onClose)
                Segmented(listOf("Unified", "Split"), split, Modifier.padding(horizontal = Rc.gutter, vertical = 4.dp)) { split = it }
            }
        },
        bottom = dock ?: {
            ActionBar {
                IconBtn(R.drawable.ic_left, "Previous file", { if (i > 0) index = i - 1 }, tint = if (i > 0) Rc.soft else Rc.faint)
                RcButton(if (isReviewed) "Reviewed" else "Mark reviewed", ButtonKind.Ghost, Modifier.weight(1f), icon = if (isReviewed) R.drawable.ic_check else null) { Store.toggleReviewed(id, f.path) }
                RcButton("Next file", ButtonKind.Primary, Modifier.weight(1f), enabled = i < files.lastIndex, icon = R.drawable.ic_right) { index = i + 1 }
            }
        },
    ) {
        when (val l = load) {
            DiffLoad.Loading -> Text("Loading…", style = RcType.small11_5, modifier = Modifier.padding(Rc.gutter))
            is DiffLoad.Failed -> EmptyState(l.message)
            is DiffLoad.Ready -> if (l.hunks.isEmpty()) EmptyState("No textual changes.") else LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list) {
                diffItems(l.hunks, ext, split == 1, actions)
                if (l.truncated) item { Text("Diff too large — showing the first 256 KB", style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.padding(Rc.gutter)) }
            }
        }
    }

    reverting?.let { h ->
        AlertDialog(
            onDismissRequest = { reverting = null }, containerColor = Rc.raised,
            title = { Text("Revert this hunk?", style = RcType.sheet16) },
            text = { Text("${f.path}  ${h.header}", style = RcType.mono11.copy(color = Rc.soft)) },
            confirmButton = {
                TextButton({
                    reverting = null
                    Store.launch("Couldn't reload the changes") {
                        try { Store.revertHunk(id, f.path, h.index, h.hash) } catch (e: RcException) { Store.fail("Couldn't revert this change", e) }
                        reload++
                        Store.getChanges(id)
                    }
                }) { Text("Revert", style = RcType.label13.copy(color = Rc.coral)) }
            },
            dismissButton = { TextButton({ reverting = null }) { Text("Cancel", style = RcType.label13) } },
        )
    }
    commenting?.let { line ->
        var text by remember(line) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { commenting = null }, containerColor = Rc.raised,
            title = { Text("Comment on line $line", style = RcType.sheet16) },
            text = { BasicTextField(text, { text = it }, textStyle = RcType.body13.copy(color = Rc.text), cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth().background(Rc.raised2, RoundedCornerShape(10.dp)).padding(10.dp)) },
            confirmButton = {
                TextButton({ if (text.isNotBlank()) Store.addComment(id, ReviewComment(f.path, line, text.trim())); commenting = null }) { Text("Add", style = RcType.label13.copy(color = Rc.accent)) }
            },
            dismissButton = { TextButton({ commenting = null }) { Text("Cancel", style = RcType.label13) } },
        )
    }
}

@Composable
private fun BackRow(title: String, subtitle: String?, onBack: () -> Unit) =
    dev.remotecontrol.ui.components.TopBar(title, subtitle, onBack)

