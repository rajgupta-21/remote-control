package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.diff.highlight
import dev.remotecontrol.model.FileEntry
import dev.remotecontrol.model.ReadReply
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

private fun size(b: Long?) = when { b == null -> null; b < 1024 -> "$b B"; b < 1024 * 1024 -> "${b / 1024} KB"; else -> "${b / (1024 * 1024)} MB" }

/** Read-only project browser: folders first, tap a file to view it. */
@Composable
fun FilesTab(id: String) {
    var path by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<FileEntry>?>(null) }
    var file by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(path) { entries = null; Store.launch { entries = Store.listFiles(id, path) } }
    file?.let { FileViewer(id, it) { file = null }; return }
    Column(Modifier.fillMaxSize()) {
        if (path.isNotEmpty()) TopBar(path, onBack = { path = path.substringBeforeLast('/', "") })
        LazyColumn(Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 10.dp)) {
            item {
                val list = entries
                when {
                    list == null -> EmptyState("Loading…")
                    list.isEmpty() -> EmptyState("This folder is empty.")
                    else -> Group {
                        list.forEachIndexed { i, e ->
                            GroupItem(
                                e.name, divider = i > 0, mono = !e.dir, subtitle = if (e.dir) null else size(e.size),
                                leading = { RcIcon(if (e.dir) R.drawable.ic_folder else R.drawable.ic_file) },
                                trailing = { if (e.dir) RcIcon(R.drawable.ic_chev, tint = Rc.faint) },
                                onClick = { if (e.dir) path = e.path else file = e.path },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FileViewer(id: String, path: String, onBack: () -> Unit) {
    var r by remember { mutableStateOf<ReadReply?>(null) }
    LaunchedEffect(path) { Store.launch { r = Store.readFile(id, path) } }
    val ext = path.substringAfterLast('.', "")
    Column(Modifier.fillMaxSize().background(Rc.base)) {
        TopBar(path.substringAfterLast('/'), subtitle = path, onBack = onBack)
        val res = r
        when {
            res == null -> EmptyState("Loading…")
            res.binary -> EmptyState("Binary file — can't preview")
            else -> {
                val lines = remember(res.text) { res.text.lines() }
                val h = rememberScrollState()
                LazyColumn(Modifier.weight(1f).horizontalScroll(h), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
                    if (res.truncated) item { Text("File too large — showing first 256 KB", style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.padding(horizontal = Rc.gutter, vertical = 6.dp)) }
                    itemsIndexed(lines) { i, l ->
                        Row {
                            Text("${i + 1}", style = RcType.mono10.copy(color = Rc.faint), textAlign = TextAlign.End, modifier = Modifier.width(40.dp).padding(end = 10.dp))
                            Text(highlight(l, ext), style = RcType.mono10.copy(color = Rc.soft), softWrap = false, modifier = Modifier.padding(end = 16.dp))
                        }
                    }
                }
            }
        }
    }
}
