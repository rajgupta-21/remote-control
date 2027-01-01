package dev.remotecontrol.ui.screens.session.git

import dev.remotecontrol.net.errorText
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.remotecontrol.model.ShowReply
import dev.remotecontrol.ui.DiffActions
import dev.remotecontrol.ui.HunkUi
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.diffItems
import dev.remotecontrol.ui.prepareDiff
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One commit: message, files and the whole diff (split per file by the diff headers). */
@Composable
fun CommitScreen(id: String, sha: String, onClose: () -> Unit, onAsk: (String) -> Unit, dock: (@Composable () -> Unit)? = null, source: GitSource = remember(id) { StoreGit(id) }) {
    val data by produceState<Result<Pair<ShowReply, List<Pair<String, List<HunkUi>>>>>?>(null, sha) {
        value = runCatching {
            val r = source.show(sha)
            val perFile = withContext(Dispatchers.Default) {
                r.diff.split(Regex("(?m)^(?=diff --git )")).filter { it.isNotBlank() }.map { part ->
                    (Regex("^diff --git a/(.*?) b/").find(part)?.groupValues?.get(1) ?: "") to prepareDiff(part)
                }
            }
            r to perFile
        }
    }
    val clip = LocalClipboardManager.current
    val d = data?.getOrNull()
    RcScreen(
        maxBottomFraction = if (dock != null) dev.remotecontrol.ui.screens.session.APPROVAL_BOTTOM_FRACTION else 0.45f,
        header = { TopBar(d?.first?.commit?.subject ?: sha.take(7), d?.first?.commit?.let { "${it.sha.take(7)} · ${it.author} · ${ageOf(it.time)}" }, onClose) },
        bottom = dock,
    ) {
        val res = data ?: return@RcScreen EmptyState("Loading…")
        val (show, files) = res.getOrElse { return@RcScreen EmptyState(errorText("Couldn't load the commit", it)) }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            if (show.commit.body.isNotBlank()) item { Text(show.commit.body, style = RcType.body12_5, modifier = Modifier.padding(horizontal = Rc.gutter, vertical = 8.dp)) }
            item {
                Group(Modifier.padding(vertical = 6.dp)) {
                    show.files.forEachIndexed { i, f -> GroupItem(f.path, mono = true, divider = i > 0, subtitle = "${f.status} · +${f.added} −${f.removed}") }
                }
            }
            files.forEach { (path, hunks) ->
                item(key = "f-$path") { Text(path, style = RcType.mono10.copy(color = Rc.soft), modifier = Modifier.padding(start = Rc.gutter, top = 12.dp, bottom = 4.dp)) }
                diffItems(hunks, path.substringAfterLast('.', ""), split = false, DiffActions(
                    onRevert = null,
                    onAskHunk = { h -> onAsk("In commit ${sha.take(7)}, $path around line ${h.firstNew}: ") },
                    onAskLine = { n -> onAsk("In commit ${sha.take(7)}, $path line $n: ") },
                    onComment = {}, onCopy = { clip.setText(AnnotatedString(it)) },
                ))
            }
            if (show.truncated) item { Text("Diff too large — showing the first 256 KB", style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.padding(Rc.gutter)) }
        }
    }
}
