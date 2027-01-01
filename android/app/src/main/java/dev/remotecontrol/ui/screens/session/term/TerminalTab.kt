package dev.remotecontrol.ui.screens.session.term

import androidx.compose.foundation.clickable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.ScriptsReply
import dev.remotecontrol.model.TermInfo
import dev.remotecontrol.state.Store
import dev.remotecontrol.term.TermLine
import dev.remotecontrol.term.TermUi
import dev.remotecontrol.term.Terminals
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

/** What the Terminal tab needs from the computer. Tests pass a fake. */
interface TermSource {
    val terminals: Terminals
    suspend fun scripts(): ScriptsReply
    suspend fun open(cmd: String?): TermInfo
    suspend fun input(termId: String, data: String)
    suspend fun kill(termId: String)
}

class StoreTerm(private val sessionId: String) : TermSource {
    override val terminals get() = Store.terminals
    override suspend fun scripts() = Store.listScripts(sessionId)
    override suspend fun open(cmd: String?) = Store.termOpen(null, sessionId, cmd, 80, 30)
    override suspend fun input(termId: String, data: String) = Store.termInput(termId, data)
    override suspend fun kill(termId: String) = Store.termKill(termId)
}

private val FILE_LINE = Regex("""([\w@./-]+\.[A-Za-z]\w*):(\d+)""")

/** "src/a.ts:12" in a line, if any. */
fun fileRef(line: String): Pair<String, Int>? = FILE_LINE.find(line)?.let { it.groupValues[1].removePrefix("./") to it.groupValues[2].toInt() }

private val KEYS = listOf("Esc" to "\u001b", "Tab" to "\t", "⌃C" to "\u0003", "↑" to "\u001b[A", "↓" to "\u001b[B", "←" to "\u001b[D", "→" to "\u001b[C", "|" to "|", "~" to "~")

@Composable
fun TerminalTab(
    sessionId: String,
    onAsk: (String) -> Unit,
    onOpenFile: (String, Int) -> Unit = { _, _ -> },
    source: TermSource = remember(sessionId) { StoreTerm(sessionId) },
    /** Show only this terminal (one the daemon opened for us, e.g. a container shell): no session, scripts or New shell. */
    pinned: String? = null,
) {
    val scope = rememberCoroutineScope()
    val mine = if (pinned != null) source.terminals.all().filter { it.info.termId == pinned } else source.terminals.all().filter { it.info.sessionId == sessionId }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = mine.firstOrNull { it.info.termId == selectedId } ?: mine.lastOrNull()
    var scripts by remember { mutableStateOf<ScriptsReply?>(null) }
    var line by rememberSaveable { mutableStateOf("") }
    var ctrl by remember { mutableStateOf(false) }
    LaunchedEffect(sessionId) { if (pinned == null) scripts = runCatching { source.scripts() }.getOrNull() }
    fun act(failed: String, block: suspend () -> Unit) = scope.launch { try { block() } catch (e: Exception) { Store.fail(failed, e) } }
    var searching by remember { mutableStateOf(false) }
    var find by remember { mutableStateOf("") }
    var hit by remember { mutableIntStateOf(0) }
    var jump by remember { mutableStateOf<Int?>(null) }
    var scale by rememberSaveable { mutableFloatStateOf(1f) }
    val clipAll = LocalClipboardManager.current
    val sent = remember { mutableStateListOf<String>() }
    fun send(data: String) { val t = selected ?: return; if (data.endsWith("\r") && data.length > 1) sent += data.dropLast(1); act("Couldn't send that to the terminal") { source.input(t.info.termId, data) } }
    fun open(cmd: String?) = act("Couldn't open a terminal") { selectedId = source.open(cmd).termId }

    Column(Modifier.fillMaxSize()) {
        if (pinned == null) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Rc.gutter, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            mine.forEach { t -> Chip(t.info.title, selected = t === selected) { selectedId = t.info.termId } }
            Chip("New shell", icon = R.drawable.ic_plus) { open(null) }
            scripts?.let { s -> s.scripts.take(8).forEach { sc -> Chip("▶ ${sc.name}") { open("${s.manager} run ${sc.name}") } } }
        }
        if (selected == null) { Box(Modifier.weight(1f)) { EmptyState(if (pinned != null) "This terminal has closed." else "No terminal yet. Start a shell or a script above.") } }
        else {
            Row(Modifier.fillMaxWidth().padding(horizontal = Rc.gutter), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.padding(end = 2.dp).background(if (selected.running) Rc.mint else Rc.faint, androidx.compose.foundation.shape.CircleShape).padding(3.dp))
                Text(
                    listOfNotNull(if (selected.running) "running" else "exited ${selected.exitCode ?: ""}".trim(), if (selected.info.basic) "basic terminal (no PTY)" else null).joinToString(" · "),
                    style = RcType.small11_5, modifier = Modifier.weight(1f).padding(start = 6.dp),
                )
                IconBtn(R.drawable.ic_search, "Search output", { searching = !searching; if (!searching) find = "" })
                Text("A−", style = RcType.small11_5.copy(color = Rc.soft), modifier = Modifier.clickable { scale = (scale - 0.1f).coerceAtLeast(0.7f) }.padding(6.dp))
                Text("A+", style = RcType.small11_5.copy(color = Rc.soft), modifier = Modifier.clickable { scale = (scale + 0.1f).coerceAtMost(1.6f) }.padding(6.dp))
                IconBtn(R.drawable.ic_copy, "Copy all output", { clipAll.setText(AnnotatedString((0 until selected.buffer.size).joinToString("\n") { selected.buffer.line(it).text })) })
                IconBtn(R.drawable.ic_x, "Close terminal", { val id = selected.info.termId; act("Couldn't close the terminal") { source.kill(id) } })
            }
            if (searching) Row(Modifier.fillMaxWidth().padding(horizontal = Rc.gutter, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).background(Rc.sunken, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 6.dp)) {
                    if (find.isEmpty()) Text("Find in output", style = RcType.mono10.copy(color = Rc.faint))
                    BasicTextField(find, { find = it; hit = 0 }, singleLine = true, textStyle = RcType.mono10, cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth())
                }
                val matches = remember(find, selected.version) { if (find.isBlank()) emptyList() else (0 until selected.buffer.size).filter { selected.buffer.line(it).text.contains(find, true) } }
                Text(if (matches.isEmpty()) "0" else "${hit + 1}/${matches.size}", style = RcType.small11_5, modifier = Modifier.padding(horizontal = 6.dp))
                IconBtn(R.drawable.ic_chev_up, "Previous match", { if (matches.isNotEmpty()) { hit = (hit - 1 + matches.size) % matches.size; jump = matches[hit] } })
                IconBtn(R.drawable.ic_down, "Next match", { if (matches.isNotEmpty()) { hit = (hit + 1) % matches.size; jump = matches[hit] } })
            }
            Output(selected, Modifier.weight(1f), onAsk.takeIf { pinned == null }, onOpenFile, scale, find, jump)
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Rc.gutter, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Chip("Ctrl", selected = ctrl) { ctrl = !ctrl }
            KEYS.forEach { (label, seq) -> Chip(label) { send(seq) } }
        }
        Row(Modifier.fillMaxWidth().padding(start = Rc.gutter, end = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).background(Rc.sunken, RoundedCornerShape(Rc.controlRadius)).padding(horizontal = 10.dp, vertical = 9.dp)) {
                if (line.isEmpty()) Text(if (ctrl) "Ctrl + key…" else "Type a command", style = RcType.mono11.copy(color = Rc.faint))
                BasicTextField(
                    line,
                    { v ->
                        if (ctrl && v.length == line.length + 1) {
                            val c = v.last().lowercaseChar()
                            if (c in 'a'..'z' || c in "[\\]^_") { send((c.code and 0x1f).toChar().toString()); ctrl = false; return@BasicTextField }
                        }
                        line = v
                    },
                    singleLine = true, textStyle = RcType.mono11.copy(color = Rc.text), cursorBrush = SolidColor(Rc.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onSend = { send(line + "\r"); line = "" }),
                    modifier = Modifier.fillMaxWidth().testTag("term-input"),
                )
            }
            if (sent.isNotEmpty() && line.isEmpty()) IconBtn(R.drawable.ic_history, "Last command", { line = sent.last() }, tint = Rc.faint)
            IconBtn(R.drawable.ic_send, "Send to terminal", { send(line + "\r"); line = "" }, tint = Rc.accent)
        }
    }
}

@Composable
private fun Output(t: TermUi, modifier: Modifier, onAsk: ((String) -> Unit)?, onOpenFile: (String, Int) -> Unit, scale: Float = 1f, find: String = "", jump: Int? = null) {
    val v = t.version
    val count = remember(v) { t.buffer.size }
    val list = rememberLazyListState()
    val atEnd = !list.canScrollForward
    LaunchedEffect(v) { if (atEnd && count > 0 && jump == null) list.scrollToItem(count - 1) }
    LaunchedEffect(jump) { jump?.let { list.animateScrollToItem(it.coerceIn(0, (count - 1).coerceAtLeast(0))) } }
    LazyColumn(modifier.fillMaxWidth().background(Rc.sunken).padding(horizontal = 8.dp), state = list) {
        items(count) { i ->
            val l = remember(v, i) { t.buffer.line(i) }
            TermRow(l, t.info.title, onAsk, onOpenFile, scale, find.isNotBlank() && l.text.contains(find, true))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TermRow(l: TermLine, title: String, onAsk: ((String) -> Unit)?, onOpenFile: (String, Int) -> Unit, scale: Float = 1f, match: Boolean = false) {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    val link = remember(l) { Regex("https?://[^\\s'\")>]+").find(l.text)?.value }
    var menu by remember { mutableStateOf(false) }
    val clip = LocalClipboardManager.current
    val text = remember(l) {
        buildAnnotatedString { l.spans.forEach { s -> withStyle(SpanStyle(color = s.fg?.let { Color(it) } ?: Color.Unspecified, fontWeight = if (s.bold) FontWeight.Bold else null)) { append(s.text) } } }
    }
    Box {
        Text(text, style = RcType.mono10.copy(color = Rc.soft, fontSize = RcType.mono10.fontSize * scale, lineHeight = RcType.mono10.lineHeight * scale),
            modifier = Modifier.fillMaxWidth().background(if (match) Rc.accentWash else Color.Transparent).combinedClickable(onClick = { link?.let { runCatching { uri.openUri(it) } } }, onLongClick = { menu = true }))
        DropdownMenu(menu, { menu = false }, containerColor = Rc.raised2) {
            onAsk?.let { ask -> DropdownMenuItem({ Text("Ask", style = RcType.body13) }, { menu = false; ask("In the terminal ($title):\n```\n${l.text}\n```\n") }) }
            DropdownMenuItem({ Text("Copy", style = RcType.body13) }, { menu = false; clip.setText(AnnotatedString(l.text)) })
            link?.let { u -> DropdownMenuItem({ Text("Open link", style = RcType.body13) }, { menu = false; runCatching { uri.openUri(u) } }) }
            fileRef(l.text)?.let { (p, n) -> DropdownMenuItem({ Text("Open $p:$n", style = RcType.body13) }, { menu = false; onOpenFile(p, n) }) }
        }
    }
}

