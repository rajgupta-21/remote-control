package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.ChangeFile
import dev.remotecontrol.model.FileEntry
import dev.remotecontrol.model.GrepMatch
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.Segmented
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.delay

private fun size(b: Long?) = when { b == null -> null; b < 1024 -> "$b B"; b < 1024 * 1024 -> "${b / 1024} KB"; else -> "${b / (1024 * 1024)} MB" }

/** Git marker letter and colour for a change status. */
@Composable
private fun marker(status: String?): Pair<String, Color>? = when (status) {
    null -> null
    "A", "?" -> "A" to Rc.mint
    "D" -> "D" to Rc.coral
    "R" -> "R" to Rc.amber
    else -> "M" to Rc.amber
}

/**
 * Project browser: search (file names and code), a folder tree with git markers, and the changed files.
 * Opening a file goes through [onOpenFile] so the viewer can take the whole screen.
 */
@Composable
fun FilesTab(
    id: String,
    changes: List<ChangeFile>,
    onOpenFile: (path: String, line: Int?) -> Unit = { _, _ -> },
    onAsk: (String) -> Unit = {},
    onAttach: (String) -> Unit = {},
    source: FileSource = remember(id) { StoreFiles(id) },
) {
    var query by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableIntStateOf(0) }
    var path by rememberSaveable { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<FileEntry>?>(null) }
    var fileHits by remember { mutableStateOf<List<String>?>(null) }
    var codeHits by remember { mutableStateOf<List<GrepMatch>?>(null) }
    val q = query.trim()
    val searching = q.length >= 2
    var failed by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(path, attempt) {
        entries = null; failed = null
        try { entries = source.list(path) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { failed = dev.remotecontrol.net.reasonOf(e) }
    }
    LaunchedEffect(q) { fileHits = null; if (q.length >= 2) { delay(250); fileHits = runCatching { source.files(q) }.getOrDefault(emptyList()) } }
    LaunchedEffect(q) { codeHits = null; if (q.length >= 2) { delay(400); codeHits = runCatching { source.code(q) }.getOrDefault(emptyList()) } }
    val status = remember(changes) { changes.associate { it.path to it.status } }
    val fileMenu: @Composable (String, () -> Unit) -> Unit = { p, dismiss -> FileMenuItems(p, onAsk, onAttach, dismiss) }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = Rc.gutter, vertical = 8.dp).fillMaxWidth().background(Rc.raised, RoundedCornerShape(Rc.controlRadius)).padding(horizontal = 12.dp, vertical = 10.dp)) {
            if (query.isEmpty()) Text("Search files and code", style = RcType.body13.copy(color = Rc.faint))
            BasicTextField(query, { query = it }, textStyle = RcType.body13.copy(color = Rc.text), cursorBrush = SolidColor(Rc.accent), singleLine = true, modifier = Modifier.fillMaxWidth().testTag("files-search"))
        }
        if (searching) {
            LazyColumn(Modifier.weight(1f)) {
                item { Label("Files") }
                item {
                    val hits = fileHits
                    when {
                        hits == null -> EmptyState("Searching…")
                        hits.isEmpty() -> EmptyState("No file names match.")
                        else -> Group {
                            hits.forEachIndexed { i, p ->
                                FileRow(p.substringAfterLast('/'), p.substringBeforeLast('/', "").ifEmpty { null }, marker(status[p]), i > 0, { onOpenFile(p, null) }) { d -> fileMenu(p, d) }
                            }
                        }
                    }
                }
                item { Label("Code") }
                item {
                    val hits = codeHits
                    when {
                        hits == null -> EmptyState("Searching…")
                        hits.isEmpty() -> EmptyState("No code matches.")
                        else -> Group {
                            hits.forEachIndexed { i, m ->
                                GroupItem("${m.path}:${m.line}", mono = true, divider = i > 0, subtitle = m.text.trim(), subtitleMono = true, onClick = { onOpenFile(m.path, m.line) })
                            }
                        }
                    }
                }
            }
            return@Column
        }
        Segmented(listOf("Tree", "Changed ${changes.size}".trimEnd()), mode, Modifier.padding(horizontal = Rc.gutter, vertical = 4.dp)) { mode = it }
        if (mode == 1) {
            LazyColumn(Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
                item {
                    if (changes.isEmpty()) EmptyState("No changed files.", icon = R.drawable.ic_diff)
                    else Group {
                        changes.forEachIndexed { i, f ->
                            FileRow(f.path.substringAfterLast('/'), f.path.substringBeforeLast('/', "").ifEmpty { null }, marker(f.status), i > 0, { onOpenFile(f.path, null) }) { d -> fileMenu(f.path, d) }
                        }
                    }
                }
            }
            return@Column
        }
        if (path.isNotEmpty()) TopBar(path, onBack = { path = path.substringBeforeLast('/', "") })
        LazyColumn(Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
            item {
                val list = entries
                when {
                    failed != null -> dev.remotecontrol.ui.components.ErrorState("Couldn't load this folder", failed!!, icon = R.drawable.ic_folder, primary = dev.remotecontrol.ui.components.ErrorAction("Try again") { attempt++ })
                    list == null -> dev.remotecontrol.ui.components.SkeletonRows()
                    list.isEmpty() -> EmptyState("This folder is empty.", icon = R.drawable.ic_folder)
                    else -> Group {
                        list.forEachIndexed { i, e ->
                            if (e.dir) {
                                val changedInside = changes.any { it.path.startsWith(e.path + "/") }
                                GroupItem(
                                    e.name, divider = i > 0,
                                    leading = { RcIcon(R.drawable.ic_folder) },
                                    trailing = {
                                        if (changedInside) Box(Modifier.size(6.dp).background(Rc.amber, androidx.compose.foundation.shape.CircleShape))
                                        RcIcon(R.drawable.ic_chev, tint = Rc.faint)
                                    },
                                    onClick = { path = e.path },
                                )
                            } else FileRow(e.name, size(e.size), marker(status[e.path]), i > 0, { onOpenFile(e.path, null) }) { d -> fileMenu(e.path, d) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Label(text: String) =
    Text(text, style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(start = Rc.gutter, top = 12.dp, bottom = 6.dp))

@Composable
private fun FileMenuItems(path: String, onAsk: (String) -> Unit, onAttach: (String) -> Unit, dismiss: () -> Unit) {
    val clip = LocalClipboardManager.current
    DropdownMenuItem({ Text("Ask about this file", style = RcType.body13) }, { dismiss(); onAsk("About $path: ") })
    DropdownMenuItem({ Text("Add to chat (@)", style = RcType.body13) }, { dismiss(); onAttach(path) })
    DropdownMenuItem({ Text("Copy path", style = RcType.body13) }, { dismiss(); clip.setText(AnnotatedString(path)) })
}

/** A file in a list: icon, mono name, optional caption, git marker. Long-press for the file menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(name: String, caption: String?, mark: Pair<String, Color>?, divider: Boolean, onClick: () -> Unit, menu: @Composable (dismiss: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        if (divider) Box(Modifier.fillMaxWidth().padding(start = 44.dp).height(1.dp).background(Rc.hair))
        Box {
            Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = { open = true }).padding(horizontal = Rc.itemPadH, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                RcIcon(R.drawable.ic_file)
                Column(Modifier.weight(1f).padding(horizontal = Rc.space.m)) {
                    Text(name, style = RcType.mono11.copy(color = Rc.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    caption?.let { Text(it, style = RcType.small11_5, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                mark?.let { (l, c) -> Text(l, style = RcType.mono11.copy(color = c), textAlign = TextAlign.Center, modifier = Modifier.width(16.dp)) }
            }
            DropdownMenu(open, { open = false }, containerColor = Rc.raised2) { menu { open = false } }
        }
    }
}
