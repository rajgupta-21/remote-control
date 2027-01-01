package dev.remotecontrol.ui.screens.session.preview

import dev.remotecontrol.ui.components.ErrorAction
import dev.remotecontrol.ui.components.ErrorState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.DevServer
import dev.remotecontrol.model.NetRecord
import dev.remotecontrol.model.OutAttachment
import dev.remotecontrol.model.PreviewInfo
import dev.remotecontrol.preview.BridgeMsg
import dev.remotecontrol.preview.ConsoleEntry
import dev.remotecontrol.preview.InspectResult
import dev.remotecontrol.preview.PreviewState
import dev.remotecontrol.preview.askConsole
import dev.remotecontrol.preview.askElement
import dev.remotecontrol.preview.askNetwork
import dev.remotecontrol.preview.parseBridge
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.AttachmentPreview
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.Segmented
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

/** What the Preview tab needs from the computer. Tests pass a fake. */
interface PreviewSource {
    val state: PreviewState
    suspend fun open(port: Int): PreviewInfo
    suspend fun detail(previewId: String, requestId: String): NetRecord
    suspend fun replay(previewId: String, requestId: String): NetRecord
    fun terminalLines(termId: String): List<String>
}

object StorePreview : PreviewSource {
    override val state get() = Store.previews
    override suspend fun open(port: Int) = Store.previewOpen(port)
    override suspend fun detail(previewId: String, requestId: String) = Store.previewNetDetail(previewId, requestId)
    override suspend fun replay(previewId: String, requestId: String) = Store.previewReplay(previewId, requestId)
    override fun terminalLines(termId: String): List<String> {
        val t = Store.terminals.get(termId) ?: return emptyList()
        @Suppress("UNUSED_VARIABLE") val v = t.version
        return (maxOf(0, t.buffer.size - 300) until t.buffer.size).map { t.buffer.line(it).text }
    }
}

/** The latest preview info per dev port (its cookie rotates on every open), and which port each session shows. */
private val byPort = androidx.compose.runtime.mutableStateMapOf<Int, PreviewInfo>()
private val sessionPort = androidx.compose.runtime.mutableStateMapOf<String, Int>()

private val WIDTHS = listOf<Pair<String, Int?>>("Phone" to null, "Tablet" to 768, "Desktop" to 1280)

/** A dev server on the laptop in a WebView, with Console · Network · Server below. */
@Composable
fun PreviewTab(
    sessionId: String,
    agent: String,
    devServers: List<DevServer>,
    onAsk: (String) -> Unit,
    onScreenshot: (AttachmentPreview, OutAttachment) -> Unit,
    source: PreviewSource = StorePreview,
    webContent: @Composable (PreviewInfo, WebHooks) -> Unit = { p, h -> PreviewWeb(p, h, Modifier.fillMaxSize()) },
    /** The session's project when the computer has boards ([dev.remotecontrol.model.Feature.BOARDS]); null hides "Add to board". */
    boardCwd: String? = null,
    boards: dev.remotecontrol.ui.screens.board.BoardsSource? = null,
    /** The screen is wide right now: the page gets all of it, with the buttons beside it. */
    wide: Boolean = false,
    /** The landscape button is on. */
    turned: Boolean = false,
    onTurn: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val preview = sessionPort[sessionId]?.let { byPort[it] }
    fun setPreview(v: PreviewInfo?) {
        if (v == null) { sessionPort.remove(sessionId); return }
        source.state.clear(v.previewId)
        byPort[v.port] = v
        sessionPort[sessionId] = v.port
    }
    var opening by remember { mutableStateOf<Int?>(null) }
    var failed by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var drawer by rememberSaveable { mutableIntStateOf(0) }
    var drawerOpen by rememberSaveable { mutableStateOf(true) }
    var full by rememberSaveable { mutableStateOf(false) }
    var widthIdx by rememberSaveable { mutableIntStateOf(0) }
    var inspecting by remember { mutableStateOf(false) }
    var inspected by remember { mutableStateOf<InspectResult?>(null) }
    var detail by remember { mutableStateOf<NetRecord?>(null) }
    val hooks = remember { WebHooks() }
    /** "Add to board" sheet: the captured page as a data URL (null = the capture failed). */
    var boardCapture by remember { mutableStateOf<Pair<String?, Int>?>(null) }
    val p = preview
    hooks.onMessage = { json ->
        when (val m = parseBridge(json)) {
            is BridgeMsg.Console -> p?.let { source.state.addConsole(it.previewId, m.entry) }
            is BridgeMsg.Inspect -> inspected = m.result
            null -> Unit
        }
    }

    if (p == null) {
        androidx.compose.runtime.LaunchedEffect(Unit) { onTurn(false) }
        failed?.let { (port, msg) ->
            val noTunnel = "cloudflared" in msg
            ErrorState(
                "Couldn't open :$port",
                when {
                    noTunnel -> "The secure-link tool isn't installed on your computer."
                    "timeout" in msg.lowercase() || "no tunnel address" in msg -> "The secure link took too long to start. Cloudflare may be slow right now — try again."
                    "not listening" in msg || "bad_request" in msg -> "Nothing is answering on :$port anymore. Start the dev server again from the Terminal tab."
                    else -> "Something went wrong while starting the preview."
                },
                icon = R.drawable.ic_globe,
                command = if (noTunnel) "rc install" else null,
                primary = ErrorAction("Try again") {
                    failed = null; opening = port
                    scope.launch { try { setPreview(source.open(port)) } catch (e: Exception) { failed = port to (e.message ?: "unknown error") }; opening = null }
                },
                secondary = ErrorAction("Back") { failed = null },
            )
            return
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (devServers.isEmpty()) item { EmptyState("Nothing is running on your laptop. Start the dev server in the Terminal tab (▶ dev), then come back.") }
            else item {
                Text("Open a dev server", style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(start = Rc.gutter + 4.dp, top = 12.dp, bottom = 4.dp))
                Group {
                    devServers.forEachIndexed { i, d ->
                        GroupItem(
                            listOfNotNull(":${d.port}", d.framework).joinToString(" · "), mono = true, divider = i > 0,
                            subtitle = if (opening == d.port) "Opening a secure link…" else listOfNotNull(d.project?.substringAfterLast('/'), if (d.fromTerminal) "from terminal" else null).joinToString(" · ").ifEmpty { null },
                            onClick = {
                                if (opening != null) return@GroupItem
                                opening = d.port
                                scope.launch {
                                    try { setPreview(source.open(d.port)); failed = null } catch (e: Exception) { failed = d.port to (e.message ?: "unknown error") }
                                    opening = null
                                }
                            },
                        )
                    }
                }
            }
        }
        return
    }
    val server = devServers.firstOrNull { it.port == p.port }
    val consoles = source.state.console(p.previewId)
    val nets = source.state.net(p.previewId)

    // Moved, not built again, when the phone is turned: the page keeps its login, scroll position and open forms.
    // A new cookie (another session reopened this port) does need a fresh WebView with that cookie set.
    val web = remember(p.cookie) { androidx.compose.runtime.movableContentOf { webContent(p, hooks) } }
    val turn: @Composable () -> Unit = { IconBtn(R.drawable.ic_rotate, if (turned) "Turn back" else "Landscape", { onTurn(!turned) }, Modifier.testTag("landscape"), tint = if (turned) Rc.accentHi else Rc.soft) }
    val shoot = {
        hooks.capture()?.let { bmp ->
            val bytes = java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            dev.remotecontrol.ui.screens.session.encodeImageForPrompt(bytes, "preview.jpg")?.let { onScreenshot(AttachmentPreview("preview :${p.port}", true), it) }
        }
        Unit
    }
    if (wide) Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
        Column(Modifier.fillMaxHeight().width(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            turn()
            IconBtn(R.drawable.ic_refresh, "Reload", { hooks.reload() })
            IconBtn(R.drawable.ic_camera, "Screenshot to chat", shoot)
        }
        Box(Modifier.weight(1f).fillMaxHeight()) { web() }
    } else Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconBtn(R.drawable.ic_back, "Close preview", { setPreview(null); inspecting = false })
            Text(":${p.port}", style = RcType.mono11.copy(color = Rc.text))
            IconBtn(R.drawable.ic_refresh, "Reload", { hooks.reload() })
            turn()
            Chip(WIDTHS[widthIdx].first, dropdown = true) { widthIdx = (widthIdx + 1) % WIDTHS.size; hooks.width(WIDTHS[widthIdx].second) }
            Chip("Inspect", icon = R.drawable.ic_cursor, selected = inspecting) { inspecting = !inspecting; hooks.inspect(inspecting) }
            IconBtn(R.drawable.ic_camera, "Screenshot to chat", shoot)
            if (boardCwd != null) IconBtn(R.drawable.ic_image, "Add to board", {
                val bmp = hooks.capture()
                scope.launch {
                    val url = bmp?.let { b -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { captureDataUrl(b) }.getOrNull() } }
                    boardCapture = url to p.port
                }
            }, Modifier.testTag("add-to-board"))
            IconBtn(R.drawable.ic_expand, if (full) "Exit full screen" else "Full screen", { full = !full })
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { web() }
        if (!full) Column(Modifier.fillMaxWidth().background(Rc.raised)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Segmented(listOf("Console ${consoles.size}", "Network ${nets.size}", "Server"), drawer, Modifier.weight(1f)) { drawer = it; drawerOpen = true }
                IconBtn(if (drawerOpen) R.drawable.ic_down else R.drawable.ic_chev_up, if (drawerOpen) "Hide tools" else "Show tools", { drawerOpen = !drawerOpen })
            }
            if (drawerOpen) Box(Modifier.fillMaxWidth().height(300.dp)) {
                when (drawer) {
                    0 -> ConsolePane(consoles, agent, onAsk, onClear = { consoles.clear() }, onEval = { code, done -> hooks.eval(code, done) })
                    1 -> NetworkPane(nets, onOpen = { n -> scope.launch { detail = runCatching { source.detail(p.previewId, n.id) }.getOrElse { Store.fail("Couldn't open the request", it); null } } }, onClear = { nets.clear() })
                    else -> {
                        val tid = server?.termId
                        if (tid == null) EmptyState("Started outside Remote Control — output not available.")
                        else LazyColumn(Modifier.fillMaxSize().padding(horizontal = 10.dp)) { items(source.terminalLines(tid)) { l -> Text(l, style = RcType.mono10.copy(color = Rc.soft)) } }
                    }
                }
            }
        }
    }

    boardCapture?.let { (url, port) ->
        if (boardCwd != null) AddToBoardSheet(boardCwd, url, "Screen from :$port", boards ?: dev.remotecontrol.ui.screens.board.StoreBoards, onDismiss = { boardCapture = null })
    }
    detail?.let { r ->
        RcSheet(onDismiss = { detail = null }, title = "${r.method} ${r.url}", maxHeightFraction = 0.85f, actions = {
            RcButton("Replay", dev.remotecontrol.ui.components.ButtonKind.Ghost, Modifier.weight(1f)) { scope.launch { runCatching { source.replay(p.previewId, r.id) }.onSuccess { detail = it }.onFailure { Store.fail("Couldn't replay the request", it) } } }
            RcButton("Ask $agent", modifier = Modifier.weight(1f)) { detail = null; onAsk(askNetwork(r)) }
        }) {
            NetDetailBody(r)
        }
    }
    inspected?.let { i ->
        RcSheet(onDismiss = { inspected = null }, title = i.selector, actions = { RcButton("Ask $agent", modifier = Modifier.weight(1f)) { inspected = null; onAsk(askElement(i)) } }) {
            Text("${i.width} × ${i.height}", style = RcType.small11_5)
            Section("Styles", i.styles.entries.joinToString("\n") { "${it.key}: ${it.value}" })
            Section("HTML", i.html)
        }
    }
}

@Composable
private fun Section(title: String, body: String) {
    Text(title, style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
    Text(body, style = RcType.mono10.copy(color = Rc.soft))
}
