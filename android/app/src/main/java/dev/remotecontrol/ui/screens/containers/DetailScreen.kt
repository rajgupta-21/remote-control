package dev.remotecontrol.ui.screens.containers

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.ComposeInfoReply
import dev.remotecontrol.model.ComposeProblem
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Container
import dev.remotecontrol.model.ContainerInfo
import dev.remotecontrol.model.ContainerStats
import dev.remotecontrol.model.Feature
import dev.remotecontrol.state.Store
import dev.remotecontrol.state.ago
import dev.remotecontrol.state.composeSummary
import dev.remotecontrol.state.fixPrompt
import dev.remotecontrol.state.formatBytes
import dev.remotecontrol.state.hostAddress
import dev.remotecontrol.state.logText
import dev.remotecontrol.state.matching
import dev.remotecontrol.state.portText
import dev.remotecontrol.state.servicesOf
import dev.remotecontrol.state.statePill
import dev.remotecontrol.state.statsLine
import dev.remotecontrol.state.tildePath
import dev.remotecontrol.state.up
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

/** Which thing the detail screen shows: one container, or one compose project. */
sealed interface DetailTarget {
    data class Box(val containerId: String) : DetailTarget
    data class Project(val name: String) : DetailTarget
}

/**
 * One screen for a container and for a compose project. Live logs fill it; above them the few things used every day
 * (Start/Stop, Restart, Shell for a container; Up, Down, Restart and its services for a project). Everything else is in ⋮,
 * and a container's details (image, ports, data, env, CPU and memory) are one folded "Details" section.
 */
@Composable
fun DetailScreen(
    state: AppState,
    target: DetailTarget,
    onBack: () -> Unit,
    onOpenContainer: (String) -> Unit,
    onOpenTerminal: (String) -> Unit,
    /** Starts the usual new-session flow in [cwd] with [prompt] filled in. */
    onAskFix: (cwd: String, prompt: String) -> Unit,
    source: ContainersSource = StoreContainers,
) {
    val title = when (target) { is DetailTarget.Box -> target.containerId; is DetailTarget.Project -> target.name }
    if (state.machine?.has(Feature.CONTAINERS) != true) {
        RcScreen(header = { TopBar(title, onBack = onBack) }) { EmptyState("Update rc on this computer to manage Docker containers from here.") }
        return
    }
    when (target) {
        is DetailTarget.Box -> ContainerDetail(state, target.containerId, onBack, onOpenTerminal, source)
        is DetailTarget.Project -> ProjectDetail(state, target.name, onBack, onOpenContainer, onAskFix, source)
    }
}

/** What each button on this page is called when it fails. */
private val FAILED = mapOf(
    "connect" to "Couldn't connect to the container", "conn" to "Couldn't copy the connection string", "pull" to "Couldn't pull the newer image",
    "stop" to "Couldn't stop the container", "start" to "Couldn't start the container", "restart" to "Couldn't restart the container", "shell" to "Couldn't open a shell",
)

@Composable
private fun ContainerDetail(state: AppState, containerId: String, onBack: () -> Unit, onOpenTerminal: (String) -> Unit, source: ContainersSource) {
    val machineId = state.machine?.id
    val cached = remember(containerId) { ContainersCache.get(machineId)?.containers?.firstOrNull { it.id == containerId || it.name == containerId } }
    var info by remember(containerId) { mutableStateOf<ContainerInfo?>(null) }
    var gone by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
    var pullJob by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val clip = LocalClipboardManager.current
    suspend fun reload() {
        try { info = source.inspect(containerId); gone = null }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: dev.remotecontrol.net.RcException) { if (e.code == "not_found") gone = "This container no longer exists." else Store.fail("Couldn't load the container", e) }
        catch (e: Exception) { Store.fail("Couldn't load the container", e) }
    }
    fun act(key: String, block: suspend () -> Unit) = scope.launch {
        busy = key
        try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Store.fail(FAILED.getValue(key), e) } finally { busy = null }
    }
    // Its state (running, restarting, …) changes on its own: re-read it every 5 s while the screen shows.
    PollWhileVisible(containerId, 5_000) { reload() }
    val c: Container? = info?.asContainer() ?: cached
    val pull = rememberJob(source, pullJob)

    RcScreen(header = {
        TopBar(c?.name ?: containerId, subtitle = c?.image, onBack = onBack) {
            Box {
                IconBtn(R.drawable.ic_more, "More actions", { menu = true })
                DropdownMenu(menu, { menu = false }, containerColor = Rc.raised2) {
                    if (c?.kind != null) {
                        DropdownMenuItem({ Text("Connect", style = RcType.body13) }, { menu = false; act("connect") { onOpenTerminal(source.shell(containerId, connect = true).termId) } },
                            enabled = c.running, modifier = Modifier.testTag("menu-connect"))
                        DropdownMenuItem({ Text("Copy connection string", style = RcType.body13) }, {
                            menu = false
                            act("conn") { clip.setText(AnnotatedString(source.connection(containerId))); Store.errors.value = "Connection string copied" }
                        })
                    }
                    DropdownMenuItem({ Text("Pull newer image", style = RcType.body13) }, { menu = false; act("pull") { pullJob = source.pull(containerId) } })
                    DropdownMenuItem({ Text("Remove…", style = RcType.body13.copy(color = Rc.coral)) }, { menu = false; removing = true }, modifier = Modifier.testTag("menu-remove"))
                }
            }
        }
    }) {
        if (gone != null) { EmptyState(gone!!); return@RcScreen }
        if (c == null) { EmptyState("Loading…"); return@RcScreen }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            PillView(statePill(c))
            if (c.running) ago(c.startedAt)?.let { Text("up $it", style = RcType.small11_5) }
            c.ports.firstOrNull { it.hostPort > 0 }?.let { PortTag(hostAddress(it)) }
        }
        ActRow {
            val upNow = c.up()
            if (upNow) ActTile(if (busy == "stop") "Stopping…" else "Stop", R.drawable.ic_stop, Modifier.weight(1f).testTag("act-stop"), danger = true, enabled = busy == null) {
                act("stop") { source.action(containerId, "stop"); reload() }
            } else ActTile(if (busy == "start") "Starting…" else "Start", R.drawable.ic_play, Modifier.weight(1f).testTag("act-start"), enabled = busy == null) {
                act("start") { source.action(containerId, "start"); reload() }
            }
            ActTile(if (busy == "restart") "Restarting…" else "Restart", R.drawable.ic_refresh, Modifier.weight(1f), enabled = busy == null) {
                act("restart") { source.action(containerId, "restart"); reload() }
            }
            ActTile("Shell", R.drawable.ic_term, Modifier.weight(1f).testTag("act-shell"), enabled = c.running && busy == null) {
                act("shell") { onOpenTerminal(source.shell(containerId, connect = false).termId) }
            }
        }
        pull?.let { JobCard(it, onDismiss = { pullJob = null }) }
        DetailsSection(details, { details = it }, info, containerId, c.running, source)
        LogsPanel(source, containerId = containerId, online = state.conn is Conn.Online, modifier = Modifier.weight(1f))
    }
    val i = info
    if (removing && i != null) RemoveDialog(i, source, onDismiss = { removing = false }, onRemoved = { removing = false; onBack() })
}

/** "Details", folded by default: image, ports, data, restart policy, env (secrets behind the eye) and live CPU / memory. */
@Composable
private fun DetailsSection(open: Boolean, onOpen: (Boolean) -> Unit, info: ContainerInfo?, containerId: String, running: Boolean, source: ContainersSource) {
    Row(Modifier.fillMaxWidth().clickable { onOpen(!open) }.padding(horizontal = 18.dp, vertical = 8.dp).testTag("details-toggle"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        RcIcon(if (open) R.drawable.ic_down else R.drawable.ic_right, tint = Rc.soft, size = 13.dp)
        Text("Details", style = RcType.label13.copy(color = Rc.soft))
    }
    if (!open) return
    var stats by remember { mutableStateOf<ContainerStats?>(null) }
    // docker stats takes about a second on the computer: asked only while Details is open
    if (running) PollWhileVisible(containerId, 5_000) { runCatching { source.stats(containerId) }.onSuccess { stats = it } }
    val revealed = remember(containerId) { mutableStateMapOf<String, String>() }
    val scope = rememberCoroutineScope()
    Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).testTag("details")) {
        if (info == null) { EmptyState("Loading…"); return@Column }
        Group {
            if (running) KvRow("Usage", stats?.let { statsLine(it) } ?: "Reading…", divider = false)
            KvRow("Image", info.image, mono = true, divider = running)
            info.ports.forEach { p -> KvRow("Port", portText(p), mono = true) }
            info.mounts.forEach { m ->
                val what = when (m.type) { "volume" -> "volume ${m.name ?: ""}".trim() + (m.sizeBytes?.let { " · ${formatBytes(it)}" } ?: ""); "bind" -> m.source ?: "folder"; else -> m.type }
                KvRow("Data", "$what → ${m.destination}", mono = true)
            }
            KvRow("Restart", info.restartPolicy)
            ago(info.createdAt)?.let { KvRow("Created", if (it == "just now") it else "$it ago") }
            info.env.forEach { e ->
                val shown = revealed[e.name] ?: e.value
                KvRow(e.name, if (e.masked && shown == null) "••••••••" else shown.orEmpty(), labelMono = true, trailing = if (e.masked) { {
                    IconBtn(R.drawable.ic_eye, if (revealed.containsKey(e.name)) "Hide ${e.name}" else "Show ${e.name}", {
                        if (revealed.containsKey(e.name)) revealed.remove(e.name)
                        else scope.launch { runCatching { source.reveal(containerId, e.name) }.onSuccess { revealed[e.name] = it }.onFailure { Store.fail("Couldn't show the value", it) } }
                    }, tint = Rc.faint)
                } } else null)
            }
        }
        Spacer(Modifier.heightIn(min = 6.dp))
    }
}

/** Live logs with a filter and copy; [containerId] or [project] (all services). Restarts after a reconnect. */
@Composable
private fun LogsPanel(source: ContainersSource, containerId: String? = null, project: String? = null, online: Boolean, modifier: Modifier) {
    // the computer stops a phone's streams when it disconnects: a new one starts when it is back
    val stream = rememberLogStream(source, containerId = containerId, project = project, active = online)
    var filter by remember { mutableStateOf("") }
    val clip = LocalClipboardManager.current
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiveBadge(stream.ended) { stream.generation++ }
            Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Rc.raised).padding(horizontal = 10.dp, vertical = 8.dp)) {
                if (filter.isEmpty()) Text("Filter logs", style = RcType.body12_5.copy(color = Rc.faint))
                BasicTextField(filter, { filter = it }, singleLine = true, textStyle = RcType.body12_5.copy(color = Rc.text), cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth().testTag("log-filter"))
            }
            IconBtn(R.drawable.ic_copy, "Copy logs", { clip.setText(AnnotatedString(logText(stream.lines.matching(filter)))) })
        }
        LogList(stream.lines.matching(filter), Modifier.weight(1f), showTime = project == null, empty = if (filter.isBlank()) "No log lines yet." else "No lines match.")
    }
}

@Composable
private fun ProjectDetail(state: AppState, project: String, onBack: () -> Unit, onOpenContainer: (String) -> Unit, onAskFix: (String, String) -> Unit, source: ContainersSource) {
    val machineId = state.machine?.id
    var list by remember(machineId) { mutableStateOf(ContainersCache.get(machineId)) }
    var info by remember(project) { mutableStateOf<ComposeInfoReply?>(null) }
    var jobId by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    PollWhileVisible(project, 5_000) { source.list().also { list = it; ContainersCache.put(machineId, it) } }
    // Problems read a few log lines per failing service: every 10 s is plenty.
    PollWhileVisible(project, 10_000) { info = source.composeInfo(project) }
    val job = rememberJob(source, jobId)
    LaunchedEffect(job?.state) { if (job != null && !job.running) runCatching { list = source.list(); info = source.composeInfo(project) } }
    val p = info?.project ?: list?.projects?.firstOrNull { it.name == project }
    val services = list?.let { servicesOf(project, it.containers) }.orEmpty()
    fun run(action: String) = scope.launch {
        busy = true
        try { jobId = source.composeAction(project, action) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Store.fail("Couldn't ${when (action) { "up" -> "start the project"; "down" -> "stop the project"; "pull" -> "pull the project's images"; else -> "restart the project" }}", e) } finally { busy = false }
    }
    val stillBusy = busy || job?.running == true

    RcScreen(header = {
        TopBar(project, subtitle = p?.configFiles?.firstOrNull()?.let { tildePath(it) } ?: p?.workingDir?.let { tildePath(it) }, onBack = onBack) {
            Box {
                IconBtn(R.drawable.ic_more, "More actions", { menu = true })
                DropdownMenu(menu, { menu = false }, containerColor = Rc.raised2) {
                    DropdownMenuItem({ Text("Pull newer images", style = RcType.body13) }, { menu = false; run("pull") }, enabled = !stillBusy)
                }
            }
        }
    }) {
        Row(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) { PillView(composeSummary(services)) }
        ActRow {
            ActTile("Up", R.drawable.ic_up, Modifier.weight(1f).testTag("compose-up"), enabled = !stillBusy) { run("up") }
            ActTile("Down", R.drawable.ic_down, Modifier.weight(1f), danger = true, enabled = !stillBusy) { run("down") }
            ActTile("Restart", R.drawable.ic_refresh, Modifier.weight(1f), enabled = !stillBusy) { run("restart") }
        }
        job?.let { JobCard(it, onDismiss = { jobId = null }) }
        Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
            info?.problems?.forEach { pr ->
                ProblemCard(pr, onOpenLogs = { onOpenContainer(pr.containerId) }, onAsk = p?.let { pp -> composeFolder(pp)?.let { cwd -> { onAskFix(cwd, fixPrompt(pp, pr)) } } })
            }
            if (services.isEmpty()) EmptyState("No containers yet. Tap Up to start the project.")
            else Group(Modifier.testTag("services")) {
                services.forEachIndexed { i, c ->
                    ContainerRow(c.copy(name = c.service ?: c.name), divider = i > 0, showProject = false, onOpen = { onOpenContainer(c.id) },
                        onStart = { scope.launch { runCatching { source.action(c.id, "start") }.onFailure { Store.fail("Couldn't start the container", it) } } })
                }
            }
        }
        LogsPanel(source, project = project, online = state.conn is Conn.Online, modifier = Modifier.weight(1f).padding(top = 6.dp))
    }
}

/** The folder a fix-it session runs in: the project's working folder, else its first compose file's folder. */
fun composeFolder(p: dev.remotecontrol.model.ComposeProject): String? =
    p.workingDir ?: p.configFiles.firstOrNull()?.let { f -> f.substring(0, maxOf(f.lastIndexOf('/'), f.lastIndexOf('\\')).coerceAtLeast(0)).ifEmpty { null } }

@Composable
private fun ProblemCard(p: ComposeProblem, onOpenLogs: () -> Unit, onAsk: (() -> Unit)?) {
    val what = when { p.state == "restarting" -> "keeps restarting"; (p.exitCode ?: 0) != 0 -> "exited with code ${p.exitCode}"; else -> "is unhealthy" }
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(Rc.groupRadius)).background(Rc.raised)
            .border(1.dp, Rc.amber.copy(alpha = 0.35f), RoundedCornerShape(Rc.groupRadius)).padding(horizontal = 14.dp, vertical = 12.dp).testTag("problem-${p.service}"),
    ) {
        Text("${p.service} $what", style = RcType.head14)
        if (p.lines.isNotEmpty()) Text(
            p.lines.joinToString("\n"), style = RcType.mono10.copy(color = Rc.text.copy(alpha = 0.85f)),
            modifier = Modifier.padding(top = 6.dp, bottom = 10.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Rc.sunken).padding(horizontal = 10.dp, vertical = 8.dp),
        ) else Spacer(Modifier.heightIn(min = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MiniButton("Open logs", ghost = true, onClick = onOpenLogs)
            if (onAsk != null) MiniButton("Ask a session to fix it", Modifier.testTag("ask-fix"), onClick = onAsk)
        }
    }
}

/** "Remove <name>?" — the image stays; "Also delete its data" is off by default. The daemon wants the name as confirmation. */
@Composable
fun RemoveDialog(info: ContainerInfo, source: ContainersSource, onDismiss: () -> Unit, onRemoved: () -> Unit) {
    var deleteData by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Rc.raised,
        title = { Text("Remove ${info.name}?", style = RcType.sheet16) },
        text = {
            Column {
                Text("The container is stopped and deleted. Its image stays on this computer.", style = RcType.body13.copy(color = Rc.soft))
                if (info.volumes.isNotEmpty()) Row(
                    Modifier.padding(top = 10.dp).clickable { deleteData = !deleteData }.testTag("delete-data"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(deleteData, { deleteData = it }, colors = CheckboxDefaults.colors(checkedColor = Rc.coral, uncheckedColor = Rc.soft))
                    Spacer(Modifier.width(2.dp))
                    Text("Also delete its data", style = RcType.body13)
                }
            }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel", style = RcType.label13.copy(color = Rc.soft)) } },
        confirmButton = {
            TextButton({
                working = true
                scope.launch {
                    try {
                        val r = source.remove(info.id, info.name, deleteData)
                        if (r.volumesKept.isNotEmpty()) Store.errors.value = "Removed. Kept " + r.volumesKept.joinToString { "${it.name} (${it.reason})" }
                        onRemoved()
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Store.fail("Couldn't remove it", e) } finally { working = false }
                }
            }, enabled = !working, modifier = Modifier.testTag("confirm-remove")) { Text(if (working) "Removing…" else "Remove", style = RcType.label13.copy(color = Rc.coral)) }
        },
    )
}
