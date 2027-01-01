package dev.remotecontrol.ui.screens.design

import dev.remotecontrol.net.reasonOf
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import dev.remotecontrol.R
import dev.remotecontrol.design.ArtifactStore
import dev.remotecontrol.design.withViewport
import dev.remotecontrol.design.LocalArtifact
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.ArtifactInfo
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Feature
import androidx.compose.ui.platform.testTag
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.BottomNav
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.ErrorAction
import dev.remotecontrol.ui.components.ErrorState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.RcSwitch
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.components.Segmented
import dev.remotecontrol.ui.components.Tab
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private val KINDS = listOf("screen" to "Screen", "flow" to "Flow", "component" to "Component", "landing" to "Landing page", "logo" to "Logo", "table" to "Data table")
private val DEVICES = listOf("desktop", "tablet", "phone")
/** Viewer widths in CSS px; 0 = fit the phone screen. */
internal val WIDTHS = listOf("Fit" to 0, "Phone" to 390, "Tablet" to 768, "Laptop" to 1024, "Desktop" to 1280)

/**
 * Design tab: pick a project, see its designs (offline copies included), start a new one, open the viewer. With
 * [Feature.BOARDS] a "Designs · Boards" switch shows the project's boards too (the bottom nav stays at four tabs).
 */
@Composable
fun DesignScreen(
    state: AppState, lastProject: String?, onNavigate: (Tab) -> Unit, onOpenSession: (String) -> Unit,
    /** Library → Knowledge. */
    onSection: (dev.remotecontrol.ui.screens.LibrarySection) -> Unit = {},
    boardsSource: dev.remotecontrol.ui.screens.board.BoardsSource? = null,
    /** Open this design or board on arrival (from a knowledge note); [onOpenRequestDone] clears it. */
    openRequest: DesignOpen? = null,
    onOpenRequestDone: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val store = remember { ArtifactStore(ctx) }
    val scope = rememberCoroutineScope()
    val online = state.conn is Conn.Online
    var projects by remember { mutableStateOf((listOfNotNull(lastProject) + store.projects()).distinct()) }
    var cwd by rememberSaveable { mutableStateOf(lastProject ?: store.projects().firstOrNull()) }
    var local by remember { mutableStateOf(store.all()) }
    var creating by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<Pair<String, String>?>(null) } // cwd to artifact id
    var error by remember { mutableStateOf<String?>(null) }
    var loaded by remember(cwd) { mutableStateOf(false) }
    val hasBoards = state.machine?.has(Feature.BOARDS) == true
    // "All projects" (the default when the computer can list across projects): designs and boards from every folder.
    val canListAll = state.machine?.has(Feature.GLOBAL_LISTS) == true
    var allPicked by rememberSaveable { mutableStateOf(true) }
    val all = canListAll && allPicked
    var section by rememberSaveable { mutableIntStateOf(0) } // 0 designs, 1 boards
    val showBoards = hasBoards && section == 1
    var creatingBoard by remember { mutableStateOf(false) }
    var openBoard by remember { mutableStateOf<Pair<String, dev.remotecontrol.model.BoardSummary>?>(null) }

    suspend fun refresh() {
        if (!online) return
        val fetched: Set<String> = if (all) {
            runCatching { Store.designListAll() }.onSuccess { l ->
                l.filter { it.cwd != null }.groupBy { it.cwd!! }.forEach { (c, list) -> store.mergeRemote(c, list) }
                local = store.all(); error = null; loaded = true
            }.onFailure { error = reasonOf(it); return }.getOrNull().orEmpty().mapNotNull { it.cwd }.toSet()
        } else {
            val c = cwd ?: return
            runCatching { Store.designList(c) }.onSuccess { store.mergeRemote(c, it); local = store.all(); error = null; loaded = true }.onFailure { error = reasonOf(it); return }
            setOf(c)
        }
        // Keep every design viewable offline: fetch its latest finished version if the phone lacks it (or has a CDN-only copy).
        store.all().filter { it.cwd in fetched }.forEach { a ->
            val c = a.cwd
            val n = a.info.ready.maxOrNull() ?: return@forEach
            if (store.has(c, a.info.id, n) && !(store.needsRefetch(c, a.info.id, n) && store.claimRefetch(c, a.info.id, n))) return@forEach
            runCatching { Store.designGet(c, a.info.id, n) }.onSuccess { store.save(c, a.info, n, it.files); local = store.all() }
        }
    }
    LaunchedEffect(online) { if (online) runCatching { Store.listProjects() }.onSuccess { l -> projects = (listOfNotNull(lastProject) + l.map { it.path } + store.projects()).distinct(); if (cwd == null) cwd = projects.firstOrNull() } }
    LaunchedEffect(cwd, all, online) { refresh() }
    LaunchedEffect(openRequest) {
        val r = openRequest ?: return@LaunchedEffect
        when {
            r.artifactId != null -> open = r.cwd to r.artifactId
            r.boardId != null -> openBoard = r.cwd to dev.remotecontrol.model.BoardSummary(r.boardId, r.title, cwd = r.cwd)
        }
        onOpenRequestDone()
    }

    open?.let { (c, id) ->
        ArtifactViewer(state, store, c, id, onBack = { open = null; local = store.all() }, onOpenSession = onOpenSession)
        return
    }
    openBoard?.let { (c, b) ->
        dev.remotecontrol.ui.screens.board.BoardScreen(c, b.id, b.title, onBack = { openBoard = null }, source = boardsSource ?: dev.remotecontrol.ui.screens.board.StoreBoards)
        return
    }

    RcScreen(
        onRefresh = { if (!showBoards) refresh() },
        header = {
            dev.remotecontrol.ui.components.TabHeader("Library") {
                    if (showBoards) IconBtn(R.drawable.ic_plus, "New board", { if (cwd != null && online) creatingBoard = true else if (!online) Store.errors.value = "Connect a computer to make a board" }, Modifier.testTag("new-board"))
                    else IconBtn(R.drawable.ic_plus, "New design", { if (cwd != null && online) creating = true else if (!online) Store.errors.value = "Connect a computer to design" })
            }
            Column(Modifier.padding(horizontal = Rc.gutter).padding(top = 8.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                dev.remotecontrol.ui.screens.LibrarySections(dev.remotecontrol.ui.screens.LibrarySection.Boards,
                    dev.remotecontrol.ui.screens.librarySections(state.machine), onSection)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (canListAll) Chip("All projects", selected = all, modifier = Modifier.testTag("design-all")) { allPicked = true }
                    projects.forEach { p -> Chip(File(p).name, icon = R.drawable.ic_folder, selected = !all && p == cwd) { cwd = p; allPicked = false } }
                    if (projects.isEmpty()) Text("Start a session in a project first — designs belong to a project.", style = RcType.small11_5)
                }
                if (all) cwd?.let { Text("Showing every project. New ones go to ${File(it).name}; tap a project to pick another.", style = RcType.small11_5, maxLines = 2) }
                if (hasBoards) Box(Modifier.testTag("design-switch")) { Segmented(listOf("Designs", "Boards"), section) { section = it } }
            }
        },
        bottom = { BottomNav(Tab.Library, onNavigate) },
    ) {
        if (showBoards) {
            dev.remotecontrol.ui.screens.board.BoardsPane(
                cwd, online, onOpen = { b -> (b.cwd ?: cwd)?.let { openBoard = it to b } }, all = all,
                creating = creatingBoard, onCreate = { if (online) creatingBoard = true }, onCreateDone = { creatingBoard = false },
                source = boardsSource ?: dev.remotecontrol.ui.screens.board.StoreBoards,
            )
            return@RcScreen
        }
        val mine = if (all) local else local.filter { it.cwd == cwd }
        LazyColumn(Modifier.fillMaxSize()) {
            // Not loaded is not the same as none: say which of the two it is.
            if (mine.isEmpty() && error != null) item {
                ErrorState("Couldn't load the designs", error!!, icon = R.drawable.ic_spark, primary = ErrorAction("Try again") { scope.launch { refresh() } })
            }
            else if (mine.isEmpty() && online && !loaded && cwd != null) item { dev.remotecontrol.ui.components.SkeletonRows(Modifier.padding(top = Rc.space.s)) }
            else if (mine.isEmpty()) item {
                ErrorState(
                    "No designs yet", if (cwd == null) "Pick a project above." else "Describe a screen or flow and ${agentName(state)} builds it as a clickable prototype. Every version is saved here, offline too.",
                    icon = R.drawable.ic_spark, primary = if (cwd != null && online) ErrorAction("New design") { creating = true } else null,
                )
            }
            if (mine.isNotEmpty()) error?.let { e -> item { Text("Couldn't load the designs. $e", style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.padding(horizontal = Rc.gutter)) } }
            if (mine.isNotEmpty()) {
                item { SectionTitle("Designs") }
                item {
                    Group {
                        mine.forEachIndexed { i, a ->
                            val building = a.info.versions.size > a.info.ready.size
                            GroupItem(
                                a.info.title, divider = i > 0,
                                subtitle = listOfNotNull(
                                    if (all) File(a.cwd).name else null,
                                    KINDS.firstOrNull { it.first == a.info.kind }?.second,
                                    "${a.info.ready.size.coerceAtLeast(a.saved.size)} version${if (a.info.ready.size == 1) "" else "s"}",
                                    if (building) "designing…" else null,
                                    if (a.saved.isNotEmpty()) "offline" else null,
                                    dev.remotecontrol.ui.agoText(a.info.updatedAt),
                                ).joinToString(" · "),
                                leading = { dev.remotecontrol.ui.components.RcIcon(if (a.pinned) R.drawable.ic_lock else R.drawable.ic_image, tint = if (building) Rc.accent else Rc.faint) },
                                onClick = { open = a.cwd to a.info.id },
                            )
                        }
                    }
                }
            }
        }
    }

    if (creating) cwd?.let { c ->
        NewDesignSheet(state, onDismiss = { creating = false }) { req, kind, cli, device, theme, variations ->
            creating = false
            scope.launch {
                runCatching { Store.designStart(c, req, kind, cli, device, theme, variations) }
                    .onSuccess { r -> refresh(); open = c to r.artifactId }
                    .onFailure { Store.fail("Couldn't start the design", it) }
            }
        }
    }
}

/** A design ([artifactId]) or board ([boardId]) in project [cwd] to open, e.g. from a knowledge note. */
data class DesignOpen(val cwd: String, val artifactId: String? = null, val boardId: String? = null, val title: String = "")

private fun agentName(state: AppState) = if (state.machine?.clis?.any { it.id == "claude" && it.installed } == true) "Claude Code" else "the agent"

@Composable
internal fun NewDesignSheet(state: AppState, artifactTitle: String? = null, onDismiss: () -> Unit, onStart: (String, String, String, String, String, Int) -> Unit) {
    var req by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableIntStateOf(0) }
    val tools = state.machine?.clis.orEmpty().filter { it.installed }.ifEmpty { listOf(dev.remotecontrol.model.CliInfo("claude", "Claude Code", installed = true)) }
    var tool by rememberSaveable { mutableIntStateOf(tools.indexOfFirst { it.id == "claude" }.coerceAtLeast(0)) }
    var device by rememberSaveable { mutableIntStateOf(0) }
    var dark by rememberSaveable { mutableStateOf(true) }
    var variations by rememberSaveable { mutableStateOf(false) }
    RcSheet(onDismiss, title = artifactTitle?.let { "Change “$it”" } ?: "New design", actions = {
        RcButton("Design it", modifier = Modifier.weight(1f), enabled = req.isNotBlank()) {
            onStart(req.trim(), KINDS[kind].first, tools[tool].id, DEVICES[device], if (dark) "dark" else "light", if (variations) 3 else 1)
        }
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.fillMaxWidth().heightIn(min = 90.dp).clip(RoundedCornerShape(12.dp)).background(Rc.sunken).padding(12.dp)) {
                if (req.isEmpty()) Text("A checkout screen with a summary card, promo code field and a big pay button…", style = RcType.body13.copy(color = Rc.faint))
                BasicTextField(req, { req = it }, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth())
            }
            if (artifactTitle == null) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                KINDS.forEachIndexed { i, (_, label) -> Chip(label, selected = i == kind) { kind = i } }
            }
            Segmented(tools.map { it.name }, tool) { tool = it }
            Segmented(listOf("Desktop", "Tablet", "Phone"), device) { device = it }
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Dark theme", style = RcType.body13, modifier = Modifier.weight(1f)); RcSwitch(dark) { dark = it } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("3 variations", style = RcType.body13); Text("Off: one design (faster, fewer tokens)", style = RcType.small11_5) }
                RcSwitch(variations) { variations = it }
            }
        }
    }
}

/** Bridge from the prototype page (comment mode) back to the app. */
private class PinBridge(val onPin: (String, String) -> Unit) {
    @JavascriptInterface fun pin(selector: String, text: String) { onPin(selector, text) }
}

private const val PIN_SCRIPT = """
(function(){ if (window.__rcPins) return; window.__rcPins = true; var on = false;
 window.__rcPinMode = function(v){ on = v; document.body.style.cursor = v ? 'crosshair' : ''; };
 function sel(e){ if (e.id) return '#'+e.id; var p=[]; while(e && e.nodeType===1 && p.length<4){ var s=e.tagName.toLowerCase(); if (e.classList.length) s+='.'+[].slice.call(e.classList,0,2).join('.'); p.unshift(s); e=e.parentElement; } return p.join(' > '); }
 document.addEventListener('click', function(ev){ if(!on) return; ev.preventDefault(); ev.stopPropagation(); var t=ev.target; t.style.outline='2px solid #5B8CFF';
   RcPins.pin(sel(t), (t.innerText||t.getAttribute('aria-label')||'').trim().slice(0,60)); }, true);
})();
"""

/** One design: versions timeline, live prototype (offline), compare, pin comments, iterate, export, share, build, delete. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ArtifactViewer(state: AppState, store: ArtifactStore, cwd: String, id: String, onBack: () -> Unit, onOpenSession: (String) -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var a by remember { mutableStateOf(store.all().firstOrNull { it.cwd == cwd && it.info.id == id }) }
    var version by rememberSaveable { mutableIntStateOf(0) }
    var compareWith by remember { mutableStateOf<Int?>(null) }
    var commenting by remember { mutableStateOf(false) }
    val pins = remember { mutableStateListOf<Pair<String, String>>() }
    var feedback by rememberSaveable { mutableStateOf("") }
    var iterating by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmShare by remember { mutableStateOf(false) }
    var share by remember { mutableStateOf<dev.remotecontrol.model.ShareReply?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var network by rememberSaveable { mutableStateOf(false) }
    var width by rememberSaveable(id) { mutableIntStateOf(0) }
    var web by remember { mutableStateOf<WebView?>(null) }
    val online = state.conn is Conn.Online

    suspend fun sync() {
        if (!online) return
        val list = runCatching { Store.designList(cwd) }.getOrNull() ?: return
        store.mergeRemote(cwd, list)
        val info = list.firstOrNull { it.id == id } ?: return
        info.ready.filter { !store.has(cwd, id, it) || (store.needsRefetch(cwd, id, it) && store.claimRefetch(cwd, id, it)) }.forEach { n -> runCatching { Store.designGet(cwd, id, n) }.onSuccess { store.save(cwd, info, n, it.files) } }
        a = store.all().firstOrNull { it.cwd == cwd && it.info.id == id }
    }
    // Keep syncing while the agent is still building a version.
    val building = a?.let { it.info.versions.size > it.info.ready.size } ?: true
    val sessionState = a?.info?.sessionId?.let { state.sessions[it]?.summary?.state }
    LaunchedEffect(id, online, sessionState) { sync(); while (online && (a?.let { it.info.versions.size > it.info.ready.size } != false)) { delay(4_000); sync() } }

    val saved = a?.saved.orEmpty()
    val shown = if (version in saved) version else saved.lastOrNull() ?: 0
    RcScreen(header = {
        TopBar(a?.info?.title ?: "Design", subtitle = if (building) "designing v${a?.info?.versions?.lastOrNull() ?: 1}…" else saved.lastOrNull()?.let { "v$shown of ${saved.size}" }, onBack = onBack) {
            IconBtn(R.drawable.ic_cursor, if (commenting) "Stop commenting" else "Comment on elements", { commenting = !commenting; web?.evaluateJavascript("window.__rcPinMode && window.__rcPinMode($commenting)", null) }, tint = if (commenting) Rc.accent else Rc.soft)
            IconBtn(R.drawable.ic_more, "More", { menu = true })
            androidx.compose.material3.DropdownMenu(menu, { menu = false }, containerColor = Rc.raised2) {
                @Composable fun item(t: String, f: () -> Unit) = androidx.compose.material3.DropdownMenuItem({ Text(t, style = RcType.body13) }, { menu = false; f() })
                if (shown > 0) {
                    item("Compare with another version") { compareWith = saved.lastOrNull { it != shown } }
                    item("Export HTML") { exportFile(ctx, standaloneHtml(ctx, store.indexHtml(cwd, id, shown), "${id}-v$shown"), "text/html") }
                    item("Export zip") { exportFile(ctx, zipOf(ctx, store.dir(cwd, id, shown), "${id}-v$shown"), "application/zip") }
                    item("Export PNG") { web?.let { w -> exportFile(ctx, pngOf(ctx, w, "${id}-v$shown"), "image/png") } }
                    item("Share link…") { confirmShare = true }
                    item("Build this in code") {
                        Store.launch("Couldn't start the session") {
                            val s = Store.newSession(cwd, "Implement the design in .rc/artifacts/$id/v$shown/index.html as real components in this project, using its framework, styles and conventions. Keep behaviour and layout faithful; ask before adding dependencies.", cli = a?.info?.agent ?: "claude")
                            onOpenSession(s.id)
                        }
                    }
                    item(if (network) "Block network in preview" else "Allow network in preview") { network = !network; web?.settings?.blockNetworkLoads = !network; web?.reload() }
                }
                item(if (a?.pinned == true) "Unpin (allow cleanup)" else "Keep forever") { store.setPinned(cwd, id, a?.pinned != true); a = store.all().firstOrNull { it.cwd == cwd && it.info.id == id } }
                item("Delete…") { confirmDelete = true }
            }
        }
    }, bottom = {
        Column(Modifier.fillMaxWidth().background(Rc.raised).padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (saved.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                saved.forEach { n -> Chip("v$n", selected = n == shown) { version = n; compareWith = null } }
            }
            AnimatedVisibility(pins.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    pins.forEachIndexed { i, (s, t) -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}. ${t.ifEmpty { s }}", style = RcType.small11_5, modifier = Modifier.weight(1f), maxLines = 1)
                        IconBtn(R.drawable.ic_x, "Remove pin", { pins.removeAt(i) }, tint = Rc.faint)
                    } }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(Rc.sunken).padding(horizontal = 10.dp, vertical = 9.dp)) {
                    if (feedback.isEmpty()) Text(if (pins.isEmpty()) "What should change? (tap ⌖ to point at elements)" else "Notes for the pinned elements…", style = RcType.body12_5.copy(color = Rc.faint), maxLines = 1)
                    BasicTextField(feedback, { feedback = it }, textStyle = RcType.body12_5, cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth(), maxLines = 4)
                }
                RcButton("Send", enabled = online && !iterating && !building && (feedback.isNotBlank() || pins.isNotEmpty())) {
                    iterating = true
                    val notes = pins.mapIndexed { i, (s, t) -> "${i + 1}. element `$s`" + (if (t.isNotEmpty()) " (\"$t\")" else "") }
                    scope.launch {
                        runCatching { Store.designStart(cwd, feedback.ifBlank { "Apply the pinned feedback." }, a?.info?.kind ?: "screen", a?.info?.agent ?: "claude", "desktop", "dark", 1, artifactId = id, notes = notes) }
                            .onSuccess { feedback = ""; pins.clear(); commenting = false; sync() }.onFailure { Store.fail("Couldn't send your feedback", it) }
                        iterating = false
                    }
                }
            }
        }
    }) {
        Box(Modifier.fillMaxSize()) {
            if (shown == 0) {
                if (building) Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    androidx.compose.material3.CircularProgressIndicator(color = Rc.accent, strokeWidth = 2.dp)
                    Spacer(Modifier.height(12.dp))
                    Text("${a?.info?.agent?.let { if (it == "claude") "Claude Code" else "kiro-cli" } ?: "The agent"} is designing…", style = RcType.body13.copy(color = Rc.soft))
                    a?.info?.sessionId?.let { sid -> Text("Watch the session", style = RcType.small11_5.copy(color = Rc.accentHi), modifier = Modifier.padding(8.dp).clickable { onOpenSession(sid) }) }
                } else ErrorState("Not on this phone yet", if (online) "This design has no finished version yet." else "Connect to your computer to download it.", icon = R.drawable.ic_image)
            } else {
                val other = compareWith
                Column(Modifier.fillMaxSize()) {
                    Segmented(WIDTHS.map { it.first }, WIDTHS.indexOfFirst { it.second == width }.coerceAtLeast(0), Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) { width = WIDTHS[it].second }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        LocalPrototype(store.indexHtml(cwd, id, shown), network, width, onPin = { s, t -> pins += s to t }, onReady = { web = it; it.evaluateJavascript("window.__rcPinMode && window.__rcPinMode($commenting)", null) })
                    }
                    if (other != null) {
                        Row(Modifier.fillMaxWidth().background(Rc.raised).padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("v$shown above · v$other below", style = RcType.small11_5, modifier = Modifier.weight(1f))
                            saved.filter { it != shown }.takeLast(4).forEach { n -> Chip("v$n", selected = n == other) { compareWith = n } }
                            IconBtn(R.drawable.ic_x, "Close compare", { compareWith = null }, tint = Rc.faint)
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) { LocalPrototype(store.indexHtml(cwd, id, other), network, width, onPin = { _, _ -> }, onReady = {}) }
                    }
                }
            }
        }
    }

    if (confirmShare) RcSheet(onDismiss = { confirmShare = false }, title = "Create a share link?", actions = {
        RcButton("Cancel", ButtonKind.Ghost, Modifier.weight(1f)) { confirmShare = false }
        RcButton("Create link", modifier = Modifier.weight(1f)) {
            confirmShare = false
            scope.launch { runCatching { Store.designShare(cwd, id, shown) }.onSuccess { share = it }.onFailure { Store.fail("Couldn't create the link", it) } }
        }
    }) {
        Text("Anyone with the link can view v$shown of this design (read-only) for 24 hours, while your computer is on. You can revoke it any time.", style = RcType.body13.copy(color = Rc.soft))
    }
    share?.let { s ->
        RcSheet(onDismiss = { share = null }, title = "Share link", actions = {
            RcButton("Revoke", ButtonKind.Danger, Modifier.weight(1f)) { share = null; Store.launch("Couldn't revoke the link") { Store.designUnshare(s.shareId) } }
            RcButton("Copy", modifier = Modifier.weight(1f)) { clip.setText(AnnotatedString(s.url)) }
        }) {
            Text(s.url, style = RcType.mono11)
            Text("Expires ${s.expiresAt.take(16).replace('T', ' ')} UTC", style = RcType.small11_5, modifier = Modifier.padding(top = 6.dp))
        }
    }
    if (confirmDelete) RcSheet(onDismiss = { confirmDelete = false }, title = "Delete this design?", actions = {
        RcButton("This phone", ButtonKind.Ghost, Modifier.weight(1f)) { confirmDelete = false; store.delete(cwd, id); onBack() }
        RcButton("Everywhere", ButtonKind.Danger, Modifier.weight(1f), enabled = online) {
            confirmDelete = false
            scope.launch { runCatching { Store.designDelete(cwd, id) }.onSuccess { store.delete(cwd, id); onBack() }.onFailure { Store.fail("Couldn't delete the design", it) } }
        }
    }) {
        Text("“This phone” removes the offline copy. “Everywhere” also deletes it from .rc/artifacts on your computer.", style = RcType.body13.copy(color = Rc.soft))
    }
}

/**
 * The prototype from local files, laid out at [width] CSS px (0 = fit). Network is off unless allowed; comment mode
 * pins elements through [PinBridge]. Loaded as data with the version folder as base, so relative files
 * (e.g. the bundled _rc/tailwind.js) still resolve.
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
private fun LocalPrototype(index: File, network: Boolean, width: Int, onPin: (String, String) -> Unit, onReady: (WebView) -> Unit) {
    val key = "${index.path}@$width"
    fun WebView.show() {
        tag = key
        val base = index.parentFile!!.toURI().toString()
        loadDataWithBaseURL(base, withViewport(index.readText(), width), "text/html", "utf-8", null)
    }
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
        WebView(c).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = false
            settings.blockNetworkLoads = !network
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            addJavascriptInterface(PinBridge { s, t -> post { onPin(s, t) } }, "RcPins")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) { view.evaluateJavascript(PIN_SCRIPT, null); onReady(view) }
            }
            show()
        }
    }, update = { w -> if (w.tag != key) w.show() })
}

private fun shareDir(ctx: android.content.Context) = File(ctx.cacheDir, "exports").apply { mkdirs() }

/** A single .html that works on its own: the bundled Tailwind reference goes back to the (pinned) CDN. */
private fun standaloneHtml(ctx: android.content.Context, index: File, name: String): File =
    File(shareDir(ctx), "$name.html").apply { writeText(index.readText().replace(ArtifactStore.TAILWIND_LOCAL, "https://cdn.tailwindcss.com/3.4.17")) }

private fun zipOf(ctx: android.content.Context, dir: File, name: String): File {
    val out = File(shareDir(ctx), "$name.zip")
    ZipOutputStream(out.outputStream()).use { z -> dir.walkTopDown().filter { it.isFile }.forEach { f -> z.putNextEntry(ZipEntry(f.relativeTo(dir).path)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() } }
    return out
}

private fun pngOf(ctx: android.content.Context, w: WebView, name: String): File {
    val bmp = Bitmap.createBitmap(w.width.coerceAtLeast(1), w.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    w.draw(Canvas(bmp))
    val out = File(shareDir(ctx), "$name.png")
    out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    return out
}

private fun exportFile(ctx: android.content.Context, f: File, mime: String) {
    val copy = if (f.parentFile == shareDir(ctx)) f else File(shareDir(ctx), f.name).also { f.copyTo(it, overwrite = true) }
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", copy)
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Export design").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
