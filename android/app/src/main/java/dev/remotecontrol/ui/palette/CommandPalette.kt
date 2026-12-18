package dev.remotecontrol.ui.palette

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Conn
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

sealed interface PaletteAction {
    data object NewSession : PaletteAction
    data object Sessions : PaletteAction
    data object Settings : PaletteAction
    /** [savedId]: the agent's session id, to resume a session this computer no longer has open. */
    data class OpenSession(val id: String, val savedId: String? = null) : PaletteAction
    data class OpenTab(val sessionId: String, val tab: String) : PaletteAction
    data class OpenFile(val sessionId: String, val path: String) : PaletteAction
}

@Serializable data class SessionHit(val sessionId: String, val title: String, val cwd: String = "", val snippet: String = "", val savedId: String? = null)
@Serializable data class SessionHitsReply(val hits: List<SessionHit> = emptyList())

/** What the palette searches on the computer. Tests pass a fake. */
interface PaletteSource {
    val online: Boolean
    suspend fun sessions(q: String): List<SessionHit>
    suspend fun files(sessionId: String, q: String): List<String>
}

object StorePalette : PaletteSource {
    override val online get() = Store.state.value.conn is Conn.Online
    override suspend fun sessions(q: String) = Store.searchSessions(q)
    override suspend fun files(sessionId: String, q: String) = Store.searchFiles(sessionId, q)
}

private val TABS = listOf("chat" to "Chat", "changes" to "Changes", "files" to "Files", "git" to "Git repository", "preview" to "Preview", "terminal" to "Terminal")

/** Search everything: actions, sessions (on the phone and in past logs) and files in the open session. */
@Composable
fun CommandPalette(state: AppState, sessionId: String?, onDismiss: () -> Unit, onAction: (PaletteAction) -> Unit, source: PaletteSource = StorePalette) {
    var q by remember { mutableStateOf("") }
    var remote by remember { mutableStateOf<List<SessionHit>?>(null) }
    var files by remember { mutableStateOf<List<String>?>(null) }
    val query = q.trim()
    LaunchedEffect(query) {
        remote = null; files = null
        if (query.length < 2 || !source.online) return@LaunchedEffect
        delay(250)
        remote = runCatching { source.sessions(query) }.getOrDefault(emptyList())
        if (sessionId != null) files = runCatching { source.files(sessionId, query) }.getOrDefault(emptyList())
    }
    val actions = buildList {
        add("New session" to PaletteAction.NewSession)
        add("Sessions" to PaletteAction.Sessions)
        add("Settings" to PaletteAction.Settings)
        if (sessionId != null) TABS.forEach { (id, label) -> add("Open $label" to PaletteAction.OpenTab(sessionId, id)) }
    }.filter { query.isEmpty() || it.first.contains(query, ignoreCase = true) }
    val local = state.sessions.values.map { it.summary }.filter { query.isNotEmpty() && it.title.contains(query, ignoreCase = true) }.take(8)
    val remoteHits = remote.orEmpty().filter { h -> local.none { it.id == h.sessionId } }
    fun pick(a: PaletteAction) { onAction(a); onDismiss() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    RcSheet(onDismiss = onDismiss, maxHeightFraction = 0.85f) {
        Box(Modifier.fillMaxWidth().background(Rc.sunken, RoundedCornerShape(Rc.controlRadius)).padding(12.dp)) {
            if (q.isEmpty()) Text("Search actions, sessions and files", style = RcType.body13.copy(color = Rc.faint))
            BasicTextField(q, { q = it }, singleLine = true, textStyle = RcType.body13.copy(color = Rc.text), cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("palette-input"))
        }
        Column {
            if (actions.isNotEmpty()) {
                Label("Actions")
                Group(Modifier.padding(horizontal = 0.dp)) { actions.forEachIndexed { i, (t, a) -> GroupItem(t, divider = i > 0, leading = { RcIcon(R.drawable.ic_zap) }, onClick = { pick(a) }) } }
            }
            if (query.length >= 2) {
                Label("Sessions")
                when {
                    local.isEmpty() && !source.online -> Note("offline — showing only sessions on this phone")
                    local.isEmpty() && remote == null -> Note("Searching…")
                    local.isEmpty() && remoteHits.isEmpty() -> Note("No sessions match.")
                }
                if (local.isNotEmpty() || remoteHits.isNotEmpty()) Group(Modifier.padding(horizontal = 0.dp)) {
                    local.forEachIndexed { i, s -> GroupItem(s.title, subtitle = s.project, divider = i > 0, onClick = { pick(PaletteAction.OpenSession(s.id)) }) }
                    remoteHits.forEachIndexed { i, h ->
                        GroupItem(h.title, subtitle = h.snippet.ifEmpty { h.cwd.substringAfterLast('/') }, divider = local.isNotEmpty() || i > 0, onClick = { pick(PaletteAction.OpenSession(h.sessionId, h.savedId)) })
                    }
                }
                if (sessionId != null) {
                    Label("Files")
                    val f = files
                    when {
                        !source.online -> Note("offline")
                        f == null -> Note("Searching…")
                        f.isEmpty() -> Note("No files match.")
                        else -> Group(Modifier.padding(horizontal = 0.dp)) {
                            f.take(12).forEachIndexed { i, p -> GroupItem(p.substringAfterLast('/'), subtitle = p.substringBeforeLast('/', "").ifEmpty { null }, mono = true, divider = i > 0, leading = { RcIcon(R.drawable.ic_file) }, onClick = { pick(PaletteAction.OpenFile(sessionId, p)) }) }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun Label(t: String) = Text(t, style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
@Composable private fun Note(t: String) = Text(t, style = RcType.small11_5, modifier = Modifier.padding(vertical = 4.dp))
