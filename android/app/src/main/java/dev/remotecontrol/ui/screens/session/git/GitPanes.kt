package dev.remotecontrol.ui.screens.session.git

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.BranchesReply
import dev.remotecontrol.model.LogCommit
import dev.remotecontrol.model.RepoStatus
import dev.remotecontrol.model.StashEntry
import dev.remotecontrol.net.RcException
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.age
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

internal fun ageOf(unixSeconds: Long) = age(System.currentTimeMillis() - unixSeconds * 1000)

private const val MAX_LANES = 6
private val DEFAULT_BRANCHES = setOf("main", "master", "trunk", "develop")

// ---------------- History ----------------

@Composable
fun GitHistoryPane(st: RepoStatus, source: GitSource, actions: GitActions, reload: Int, onAsk: (String) -> Unit, onOpenCommit: (String) -> Unit, onOpenUrl: (String) -> Unit, modifier: Modifier) {
    val commits = remember { mutableStateListOf<LogCommit>() }
    var next by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(reload) {
        more = null
        runCatching { source.log(null) }.onSuccess { commits.clear(); commits += it.commits; next = it.next }.onFailure { Store.fail("Couldn't load the history", it) }
        loaded = true
    }
    LaunchedEffect(more) {
        val c = more ?: return@LaunchedEffect
        // pages are cut by position; a commit landing between loads can repeat one — keep the first copy
        runCatching { source.log(c) }.onSuccess { r -> val seen = commits.mapTo(HashSet()) { it.sha }; commits += r.commits.filter { it.sha !in seen }; next = r.next }
            .onFailure { Store.fail("Couldn't load more history", it); more = null }
    }
    val rows = remember(commits.size) { layoutGraph(commits) }
    val prBranch = st.branch?.takeIf { st.hasRemote && !st.detached && it !in DEFAULT_BRANCHES && (st.upstream == null || st.ahead > 0) }
    LazyColumn(modifier.fillMaxWidth().testTag("history")) {
        if (prBranch != null) item {
            Row(Modifier.padding(horizontal = Rc.gutter, vertical = 6.dp).fillMaxWidth().background(Rc.accentWash, RoundedCornerShape(Rc.groupRadius)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                RcIcon(R.drawable.ic_pr, tint = Rc.accent)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(if (st.upstream == null) "$prBranch isn't on GitHub yet" else "$prBranch is ${st.ahead} commit${if (st.ahead == 1) "" else "s"} ahead", style = RcType.label13, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Push and open a pull request on GitHub", style = RcType.small11_5)
                }
                RcButton(if (busy) "Opening…" else "Create PR", enabled = !busy) {
                    busy = true
                    scope.launch {
                        try { onOpenUrl(source.createPr()) } catch (e: RcException) {
                            val u = e.compareUrl
                            if (e.code == "unsupported" && u != null) onOpenUrl(u) else Store.fail("Couldn't create the pull request", e)
                        } catch (e: Exception) { Store.fail("Couldn't create the pull request", e) }
                        busy = false
                    }
                }
            }
        }
        if (loaded && commits.isEmpty()) item { EmptyState("No commits yet.") }
        itemsIndexed(commits, key = { _, c -> c.sha }) { i, c ->
            CommitRow(c, rows.getOrNull(i), rows.getOrNull(i - 1), actions, source, onAsk, onOpenCommit)
            if (i == commits.lastIndex && next != null && more != next) LaunchedEffect(next) { more = next }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CommitRow(c: LogCommit, row: GraphRow?, prev: GraphRow?, actions: GitActions, source: GitSource, onAsk: (String) -> Unit, onOpen: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val clip = LocalClipboardManager.current
    val lanes = minOf(maxOf(row?.lanes ?: 1, 1), MAX_LANES)
    val accent = Rc.accent; val line = Rc.faint
    Box {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).combinedClickable(onClick = { onOpen(c.sha) }, onLongClick = { menu = true }).padding(end = Rc.gutter)) {
            Canvas(Modifier.width((12 * lanes + 12).dp).fillMaxHeight().heightIn(min = 44.dp)) {
                val step = 12.dp.toPx(); val x0 = 12.dp.toPx(); val cy = size.height / 2
                fun x(l: Int) = x0 + minOf(l, MAX_LANES - 1) * step
                val w = 1.5.dp.toPx()
                val here = row?.lane ?: 0
                prev?.edges?.forEach { (_, b) -> if (row != null && b in row.ends) drawLine(line, Offset(x(b), 0f), Offset(x(here), cy), w) else drawLine(line, Offset(x(b), 0f), Offset(x(b), cy), w) }
                row?.edges?.forEach { (a, b) -> drawLine(line, Offset(x(a), cy), Offset(x(b), size.height), w) }
                drawCircle(if (c.refs.any { it.startsWith("HEAD") }) accent else line, 4.dp.toPx(), Offset(x(row?.lane ?: 0), cy))
            }
            Column(Modifier.weight(1f).padding(vertical = 7.dp)) {
                Text(c.subject, style = RcType.body12_5.copy(color = Rc.text), maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (c.refs.isNotEmpty()) Row(Modifier.padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    c.refs.take(3).forEach { r -> RefChip(r) }
                }
                Text("${c.sha.take(7)} · ${c.author} · ${ageOf(c.time)}", style = RcType.mono10.copy(color = Rc.faint), maxLines = 1, modifier = Modifier.padding(top = 2.dp))
            }
        }
        DropdownMenu(menu, { menu = false }, containerColor = Rc.raised2) {
            DropdownMenuItem({ Text("Explain this commit", style = RcType.body13) }, { menu = false; onAsk("Explain commit ${c.sha.take(7)} (${c.subject}): ") })
            DropdownMenuItem({ Text("Revert commit", style = RcType.body13) }, { menu = false; actions.run("Couldn't revert the commit") { source.revertCommit(c.sha) } })
            DropdownMenuItem({ Text("Cherry-pick", style = RcType.body13) }, { menu = false; actions.run("Couldn't cherry-pick the commit") { source.cherryPick(c.sha) } })
            DropdownMenuItem({ Text("Copy sha", style = RcType.body13) }, { menu = false; clip.setText(AnnotatedString(c.sha)) })
        }
    }
}

@Composable
private fun RefChip(r: String) {
    val (text, color: Color) = when {
        r.startsWith("HEAD -> ") -> r.removePrefix("HEAD -> ") to Rc.accent
        r == "HEAD" -> "HEAD" to Rc.accent
        r.startsWith("tag: ") -> r.removePrefix("tag: ") to Rc.amber
        r.contains('/') -> r to Rc.faint
        else -> r to Rc.soft
    }
    Text(text, style = RcType.mono10.copy(color = color), maxLines = 1, modifier = Modifier.background(Rc.raised2, RoundedCornerShape(6.dp)).padding(horizontal = 5.dp, vertical = 1.dp))
}

// ---------------- Branches ----------------

@Composable
fun GitBranchesPane(source: GitSource, actions: GitActions, reload: Int, modifier: Modifier) {
    var data by remember { mutableStateOf<BranchesReply?>(null) }
    var target by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(reload) { data = runCatching { source.branches() }.getOrElse { Store.fail("Couldn't load the branches", it); BranchesReply() } }
    val d = data ?: return Box(modifier) { EmptyState("Loading…") }
    LazyColumn(modifier.fillMaxWidth()) {
        listOf(false to "Local", true to "Remote").forEach { (remote, label) ->
            val list = d.branches.filter { it.remote == remote }
            if (list.isNotEmpty()) item {
                Text(label, style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(start = Rc.gutter + 4.dp, top = 10.dp, bottom = 4.dp))
                Group {
                    list.forEachIndexed { i, b ->
                        val current = b.name == d.current
                        if (i > 0) Box(Modifier.fillMaxWidth().padding(start = 12.dp).height(1.dp).background(Rc.hair))
                        Row(Modifier.fillMaxWidth().combinedClickableCompat { if (!current) target = b.name }.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(b.name, style = RcType.mono11.copy(color = if (current) Rc.accent else Rc.text), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            val track = listOfNotNull(b.ahead.takeIf { it > 0 }?.let { "↑$it" }, b.behind.takeIf { it > 0 }?.let { "↓$it" }).joinToString(" ")
                            if (track.isNotEmpty()) Text(track, style = RcType.mono10.copy(color = Rc.faint), modifier = Modifier.padding(end = 8.dp))
                            if (current) RcIcon(R.drawable.ic_check, tint = Rc.accent, size = 14.dp) else Text(ageOf(b.time), style = RcType.small11_5)
                        }
                    }
                }
            }
        }
    }
    target?.let { name ->
        RcSheet(onDismiss = { target = null }, title = "Switch branch") {
            Text("Uncommitted changes come along; git refuses if they would be overwritten.", style = RcType.small11_5, modifier = Modifier.padding(bottom = 12.dp))
            RcButton("Switch to $name", modifier = Modifier.fillMaxWidth()) { target = null; actions.run("Couldn't switch the branch") { source.switch(name) } }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit) = this.combinedClickable(onClick = onClick)

// ---------------- Stashes ----------------

@Composable
fun GitStashesPane(source: GitSource, actions: GitActions, reload: Int, modifier: Modifier) {
    var list by remember { mutableStateOf<List<StashEntry>?>(null) }
    var dropping by remember { mutableStateOf<StashEntry?>(null) }
    LaunchedEffect(reload) { list = runCatching { source.stash("list") }.getOrElse { Store.fail("Couldn't load the stashes", it); emptyList() } }
    val l = list ?: return Box(modifier) { EmptyState("Loading…") }
    LazyColumn(modifier.fillMaxWidth()) {
        if (l.isEmpty()) item { EmptyState("No stashes. Stash puts your uncommitted changes aside.") }
        else item {
            Group {
                l.forEachIndexed { i, s ->
                    if (i > 0) Box(Modifier.fillMaxWidth().padding(start = 12.dp).height(1.dp).background(Rc.hair))
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            Text(s.message, style = RcType.body12_5.copy(color = Rc.text), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${s.ref} · ${ageOf(s.time)}", style = RcType.mono10.copy(color = Rc.faint))
                        }
                        LinkText("Pop") { actions.run("Couldn't apply the stash") { source.stash("pop", s.ref) } }
                        LinkText("Drop") { dropping = s }
                    }
                }
            }
        }
    }
    dropping?.let { s ->
        RcSheet(onDismiss = { dropping = null }, title = "Drop this stash?") {
            Text(s.message, style = RcType.body12_5, modifier = Modifier.padding(bottom = 12.dp))
            RcButton("Drop stash", ButtonKind.Danger, Modifier.fillMaxWidth()) { dropping = null; actions.run("Couldn't drop the stash") { source.stash("drop", s.ref) } }
        }
    }
}
