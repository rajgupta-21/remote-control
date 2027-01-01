package dev.remotecontrol.ui.screens.session.git

import dev.remotecontrol.net.errorText
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.RepoStatus
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.Segmented
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

/** "2 ahead · 0 behind origin", or why there's nothing to compare with. */
fun branchLine(s: RepoStatus): String = when {
    !s.hasCommits -> "no commits yet" + if (!s.hasRemote) " · no remote" else ""
    s.detached -> "detached HEAD"
    !s.hasRemote -> "no remote"
    s.upstream == null -> "not pushed yet"
    else -> "${s.ahead} ahead · ${s.behind} behind ${s.upstream.substringBefore('/')}"
}

/** Runs git actions, reports errors, and reloads status afterwards. */
class GitActions(val run: (failed: String, action: suspend () -> Unit) -> Unit)

/**
 * The session's repository: branch header with Pull/Push/Fetch/Stash/Branch, then Status · History · Branches · Stashes.
 * Diffs and commit detail open as overlays through [onOpenDiff] / [onOpenCommit].
 */
@Composable
fun GitTab(
    id: String,
    agent: String,
    onOpenDiff: (String) -> Unit,
    onAsk: (String) -> Unit,
    onOpenCommit: (String) -> Unit = {},
    onOpenUrl: (String) -> Unit = {},
    source: GitSource = remember(id) { StoreGit(id) },
) {
    var status by remember { mutableStateOf<Result<RepoStatus>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val ui = remember(id) { dev.remotecontrol.state.gitUi(id) }
    var pane by ui::pane
    var creating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(reload) { status = runCatching { source.status() } }
    val actions = remember(source) {
        GitActions { failed, block ->
            scope.launch {
                try { block() } catch (e: Exception) { Store.fail(failed, e) }
                reload++
            }
        }
    }
    val st = status?.getOrNull()

    Column(Modifier.fillMaxSize()) {
        if (status == null) { EmptyState("Loading…"); return@Column }
        if (st == null) { EmptyState(status?.exceptionOrNull()?.let { errorText("Couldn't load the Git status", it) } ?: "This folder isn't a Git project."); return@Column }
        Row(Modifier.fillMaxWidth().padding(horizontal = Rc.gutter, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            RcIcon(R.drawable.ic_branch, tint = Rc.faint)
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(st.branch ?: "detached", style = RcType.mono11.copy(color = Rc.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(branchLine(st), style = RcType.small11_5, maxLines = 1)
            }
            Chip("Switch", dropdown = true) { pane = 2 }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Rc.gutter, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (st.hasRemote && st.hasCommits) {
                Chip("Pull", icon = R.drawable.ic_pull) { actions.run("Couldn't pull") { if (!source.pull()) Store.errors.value = "Already up to date" } }
                if (!st.detached) Chip(if (st.ahead > 0) "Push ${st.ahead}" else "Push", icon = R.drawable.ic_push, selected = st.ahead > 0) { actions.run("Couldn't push") { source.push() } }
                Chip("Fetch", icon = R.drawable.ic_refresh) { actions.run("Couldn't fetch") { source.fetch() } }
            }
            if (st.files.isNotEmpty()) Chip("Stash", icon = R.drawable.ic_box) { actions.run("Couldn't stash the changes") { source.stash("push"); pane = 3 } }
            if (st.hasCommits) Chip("Branch", icon = R.drawable.ic_plus) { creating = true }
        }
        Segmented(listOf("Status", "History", "Branches", "Stashes"), pane, Modifier.padding(horizontal = Rc.gutter, vertical = 6.dp)) { pane = it }
        when (pane) {
            0 -> GitStatusPane(id, st, agent, source, actions, onOpenDiff, Modifier.weight(1f))
            1 -> GitHistoryPane(st, source, actions, reload, onAsk, onOpenCommit, onOpenUrl, Modifier.weight(1f))
            2 -> GitBranchesPane(source, actions, reload, Modifier.weight(1f))
            else -> GitStashesPane(source, actions, reload, Modifier.weight(1f))
        }
    }

    if (creating) {
        var name by remember { mutableStateOf("") }
        RcSheet(onDismiss = { creating = false }, title = "New branch") {
            Text("From ${st?.branch ?: "HEAD"}; you'll switch to it.", style = RcType.small11_5, modifier = Modifier.padding(bottom = 10.dp))
            BasicTextField(
                name, { name = it.replace(' ', '-') }, singleLine = true, textStyle = RcType.mono11.copy(color = Rc.text), cursorBrush = SolidColor(Rc.accent),
                modifier = Modifier.fillMaxWidth().background(Rc.sunken, RoundedCornerShape(Rc.controlRadius)).padding(12.dp),
            )
            RcButton("Create and switch", modifier = Modifier.fillMaxWidth().padding(top = 14.dp), enabled = name.isNotBlank()) {
                creating = false
                actions.run("Couldn't create the branch") { source.createBranch(name.trim()) }
            }
        }
    }
}

/** Small accent text link. */
@Composable
internal fun LinkText(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Text(text, style = RcType.small11_5.copy(color = Rc.accent), modifier = modifier.clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 6.dp))
