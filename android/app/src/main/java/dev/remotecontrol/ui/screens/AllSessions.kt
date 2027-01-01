package dev.remotecontrol.ui.screens

import dev.remotecontrol.net.isCancelled
import dev.remotecontrol.net.errorText
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import dev.remotecontrol.model.AllSessionsReply
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.SessionRow
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

/** Where the combined list comes from. Tests pass a fake. */
interface AllSessionsSource {
    val online: Boolean
    suspend fun page(cursor: String?, cli: String?, state: String?): AllSessionsReply
    suspend fun resume(savedId: String): String
    suspend fun rename(sessionId: String, title: String)
}

object StoreAllSessions : AllSessionsSource {
    override val online get() = Store.state.value.conn is Conn.Online
    override suspend fun page(cursor: String?, cli: String?, state: String?) = Store.listAllSessions(cursor, cli, state)
    override suspend fun resume(savedId: String) = Store.resume(savedId).id
    override suspend fun rename(sessionId: String, title: String) { Store.renameSession(sessionId, title) }
}

/** Last list shown, so it appears instantly (and offline) next time. */
private var cache: List<SessionRow> = emptyList()

private val TOOLS = listOf(null to "All tools", "claude" to "Claude Code", "kiro" to "kiro-cli")
private val STATES = listOf(null to "Any state", "working" to "Running", "needs_you" to "Needs you", "idle" to "Idle", "ended" to "Ended", "saved" to "Saved")

fun rowState(r: SessionRow): SessionState = runCatching { SessionState.valueOf(r.state) }.getOrDefault(SessionState.idle)

/** Every session on the computer — live, ended, and saved by kiro-cli or Claude Code — with filters and endless scroll. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AllSessionsPane(query: String, onOpen: (String) -> Unit, source: AllSessionsSource = StoreAllSessions) {
    var tool by rememberSaveable { mutableStateOf(0) }
    var st by rememberSaveable { mutableStateOf(0) }
    var showHidden by rememberSaveable { mutableStateOf(false) }
    val rows = remember { mutableStateListOf<SessionRow>().apply { addAll(cache) } }
    var next by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<SessionRow?>(null) }
    val hidden by Store.prefs.hidden.collectAsState(initial = emptySet())
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()

    suspend fun load(reset: Boolean) {
        if (loading || !source.online) return
        loading = true
        try {
            val r = source.page(if (reset) null else next, TOOLS[tool].first, STATES[st].first)
            if (reset) rows.clear()
            rows.addAll(r.sessions); next = r.next; error = null
            if (reset) cache = rows.toList()
        } catch (e: Exception) { if (!isCancelled(e)) error = errorText("Couldn't load the sessions", e) } finally { loading = false }
    }
    LaunchedEffect(tool, st, source.online) { load(reset = true) }
    val nearEnd by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 5 } == true } }
    LaunchedEffect(nearEnd, next) { if (nearEnd && next != null) load(reset = false) }

    val q = query.trim()
    val shown = rows.filter { r ->
        val key = r.sessionId ?: r.savedId ?: ""
        (showHidden || key !in hidden) && (q.isEmpty() || r.title.contains(q, true) || r.project.contains(q, true))
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Rc.gutter, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip(TOOLS[tool].second, dropdown = true, selected = tool != 0) { tool = (tool + 1) % TOOLS.size }
            Chip(STATES[st].second, dropdown = true, selected = st != 0) { st = (st + 1) % STATES.size }
            if (hidden.isNotEmpty()) Chip(if (showHidden) "Hide hidden" else "Show hidden (${hidden.size})", selected = showHidden) { showHidden = !showHidden }
        }
        if (!source.online) Text("offline — showing the last list", style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.padding(horizontal = Rc.gutter + 4.dp, vertical = 2.dp))
        LazyColumn(Modifier.fillMaxSize(), state = list) {
            if (shown.isEmpty()) item { EmptyState(error ?: if (loading) "Loading…" else if (q.isNotEmpty()) "Nothing matches “$q”." else "No sessions yet.") }
            itemsIndexed(shown, key = { _, r -> r.sessionId ?: ("s:" + r.savedId) }) { i, r ->
                val key = r.sessionId ?: r.savedId ?: ""
                var menu by remember { mutableStateOf(false) }
                Box(Modifier.animateItem()) {
                    GroupItem(
                        r.title,
                        modifier = Modifier.combinedClickable(onClick = {
                            val id = r.sessionId
                            if (id != null) onOpen(id) else r.savedId?.let { sid -> scope.launch { runCatching { onOpen(source.resume(sid)) }.onFailure { Store.fail("Couldn't resume the session", it) } } }
                        }, onLongClick = { menu = true }),
                        subtitle = listOfNotNull(r.project, r.branch, if (r.cli == "claude") "Claude Code" else if (r.cli == "kiro") "kiro-cli" else null, dev.remotecontrol.ui.agoText(r.updatedAt)).joinToString(" · "),
                        divider = i > 0,
                        leading = { if (r.state == "saved") StatusDot(SessionState.idle, pulse = false) else StatusDot(rowState(r)) },
                        trailing = { if (r.state == "saved") Text("Resume", style = RcType.tiny11.copy(color = Rc.accentHi)) else if (r.needsYou) Text("Review", style = RcType.tiny11.copy(color = Rc.accentHi)) },
                    )
                    DropdownMenu(menu, { menu = false }, containerColor = Rc.raised2) {
                        if (r.sessionId != null) DropdownMenuItem({ Text("Rename", style = RcType.body13) }, { menu = false; renaming = r })
                        DropdownMenuItem({ Text(if (key in hidden) "Unhide" else "Hide from list", style = RcType.body13) }, { menu = false; Store.launch { Store.prefs.setHidden(key, key !in hidden) } })
                    }
                }
            }
            if (loading && shown.isNotEmpty()) item { EmptyState("Loading more…") }
        }
    }
    renaming?.let { r ->
        var t by remember(r) { mutableStateOf(r.title) }
        RcSheet(onDismiss = { renaming = null }, title = "Rename session", actions = {
            RcButton("Save", modifier = Modifier.weight(1f), enabled = t.isNotBlank()) {
                val id = r.sessionId ?: return@RcButton
                renaming = null
                scope.launch { runCatching { source.rename(id, t) }.onSuccess { val i = rows.indexOf(r); if (i >= 0) rows[i] = r.copy(title = t.trim()) }.onFailure { Store.fail("Couldn't rename the session", it) } }
            }
        }) {
            BasicTextField(t, { t = it }, singleLine = true, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent),
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).background(Rc.sunken, RoundedCornerShape(10.dp)).padding(12.dp))
        }
    }
}

/** Sheet opened from a session's title: recent sessions (needs-you first) to jump between without going back. */
@Composable
fun SessionSwitcherSheet(current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val state by Store.state.collectAsState()
    val recentIds by Store.recent.collectAsState()
    val all = state.sessions.values.map { it.summary }
    val recent = (recentIds.mapNotNull { id -> all.firstOrNull { it.id == id } } + all.sortedByDescending { it.updatedAt })
        .distinctBy { it.id }.filter { it.id != current }
        .sortedByDescending { it.state == SessionState.needs_you }.take(8)
    RcSheet(onDismiss = onDismiss, title = "Switch session") {
        if (recent.isEmpty()) EmptyState("No other sessions yet.")
        recent.forEachIndexed { i, s ->
            GroupItem(s.title, subtitle = "${s.project} · ${s.state.name.replace('_', ' ')}", divider = i > 0, leading = { StatusDot(s.state) }, onClick = { onPick(s.id) })
        }
    }
}
