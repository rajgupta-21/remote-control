package dev.remotecontrol.ui.screens.session.git

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.RepoFile
import dev.remotecontrol.model.RepoStatus
import dev.remotecontrol.net.RcException
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.ActionBar
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

const val SUBJECT_LIMIT = 72

/** Staged and unstaged files, then the commit box pinned below the list (never inside the scroll). */
@Composable
fun GitStatusPane(sessionId: String, st: RepoStatus, agent: String, source: GitSource, actions: GitActions, onOpenDiff: (String) -> Unit, modifier: Modifier) {
    val staged = st.files.filter { it.staged }
    val work = st.files.filter { !it.staged }
    val ui = dev.remotecontrol.state.gitUi(sessionId)
    var message by ui::message
    var amend by ui::amend
    var canSuggest by rememberSaveable { mutableStateOf(true) }
    var suggesting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(modifier) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            if (st.files.isEmpty()) item { EmptyState("Nothing to commit — the working tree is clean.") }
            if (staged.isNotEmpty()) item {
                Section("Staged · ${staged.size}", "Unstage all") { actions.run("Couldn't unstage") { source.unstage(emptyList()) } }
                Group { staged.forEachIndexed { i, f -> FileRow(f, i > 0, { onOpenDiff(f.path) }) { actions.run("Couldn't unstage") { source.unstage(listOf(f.path)) } } } }
            }
            if (work.isNotEmpty()) item {
                Section("Changes · ${work.size}", "Stage all") { actions.run("Couldn't stage") { source.stage(emptyList()) } }
                Group { work.forEachIndexed { i, f -> FileRow(f, i > 0, { onOpenDiff(f.path) }) { actions.run("Couldn't stage") { source.stage(listOf(f.path)) } } } }
            }
        }
        if (staged.isEmpty() && work.isEmpty() && !st.hasCommits) return@Column
        val subject = message.lineSequence().firstOrNull().orEmpty().length
        val canCommit = message.isNotBlank() && (staged.isNotEmpty() || (amend && st.hasCommits))
        Column(Modifier.fillMaxWidth().background(Rc.raised).padding(horizontal = Rc.gutter, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Message", style = RcType.small11_5, modifier = Modifier.weight(1f))
                if (canSuggest && staged.isNotEmpty()) LinkText(if (suggesting) "Writing…" else "Write with $agent") {
                    if (suggesting) return@LinkText
                    suggesting = true
                    scope.launch {
                        try { message = source.suggest() } catch (e: RcException) {
                            if (e.code == "unsupported") canSuggest = false
                            Store.fail("Couldn't write the message", e)
                        } catch (e: Exception) { Store.fail("Couldn't write the message", e) }
                        suggesting = false
                    }
                }
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp, max = 120.dp).background(Rc.sunken, RoundedCornerShape(Rc.controlRadius)).padding(10.dp)) {
                if (message.isEmpty()) Text("Describe the change", style = RcType.body13.copy(color = Rc.faint))
                BasicTextField(message, { message = it }, textStyle = RcType.body13.copy(color = Rc.text), cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth().testTag("commit-message"))
            }
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (st.hasCommits) Row(Modifier.clickable { amend = !amend }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(16.dp).background(if (amend) Rc.accent else Rc.raised2, RoundedCornerShape(4.dp)).border(1.dp, if (amend) Rc.accent else Rc.faint, RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
                        if (amend) RcIcon(R.drawable.ic_check, tint = Rc.base, size = 11.dp)
                    }
                    Text("Amend last commit", style = RcType.small11_5, modifier = Modifier.padding(start = 8.dp))
                }
                Spacer(Modifier.weight(1f))
                Text("$subject / $SUBJECT_LIMIT", style = RcType.mono10.copy(color = if (subject > SUBJECT_LIMIT) Rc.amber else Rc.faint))
            }
        }
        ActionBar {
            fun commit(push: Boolean) {
                val m = message; val a = amend
                actions.run("Couldn't commit") { source.commit(m, a, push); message = ""; amend = false }
            }
            RcButton("Commit", if (st.hasRemote && !st.detached) ButtonKind.Ghost else ButtonKind.Primary, Modifier.weight(1f), enabled = canCommit) { commit(false) }
            if (st.hasRemote && !st.detached) RcButton("Commit & push", ButtonKind.Primary, Modifier.weight(1.3f), enabled = canCommit, icon = R.drawable.ic_push) { commit(true) }
        }
    }
}

@Composable
private fun Section(title: String, action: String, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = Rc.gutter + 4.dp, end = Rc.gutter, top = 10.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.weight(1f))
        LinkText(action, onClick = onAction)
    }
}

@Composable
private fun FileRow(f: RepoFile, divider: Boolean, onOpen: () -> Unit, onToggle: () -> Unit) {
    val name = f.path.substringAfterLast('/')
    Column {
        if (divider) Box(Modifier.fillMaxWidth().padding(start = 12.dp).height(1.dp).background(Rc.hair))
        Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val (letter, color) = when (f.status) { "A", "?" -> "A" to Rc.mint; "D" -> "D" to Rc.coral; "R" -> "R" to Rc.sky; else -> "M" to Rc.amber }
            Text(letter, style = RcType.mono11.copy(color = color))
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(name, style = RcType.mono11.copy(color = Rc.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                f.path.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let { Text(it, style = RcType.small11_5, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            Text("+${f.added} −${f.removed}", style = RcType.mono10.copy(color = Rc.faint))
            IconBtn(if (f.staged) R.drawable.ic_minus else R.drawable.ic_plus, if (f.staged) "Unstage $name" else "Stage $name", onToggle)
        }
    }
}
