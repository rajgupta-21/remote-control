package dev.remotecontrol.ui.screens.containers

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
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
import dev.remotecontrol.model.Container
import dev.remotecontrol.model.ContainerInfo
import dev.remotecontrol.model.ContainerStats
import dev.remotecontrol.model.Feature
import dev.remotecontrol.state.Pill
import dev.remotecontrol.state.PillTone
import dev.remotecontrol.state.Store
import dev.remotecontrol.state.ago
import dev.remotecontrol.state.formatBytes
import dev.remotecontrol.state.formatCpu
import dev.remotecontrol.state.hostAddress
import dev.remotecontrol.state.logText
import dev.remotecontrol.state.matching
import dev.remotecontrol.state.portText
import dev.remotecontrol.state.statePill
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.RcSwitch
import dev.remotecontrol.ui.components.ScrollTabs
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.components.TabSpec
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

/**
 * One container: status pills, Restart · Stop/Start · Shell · Connect, a ⋮ menu (copy connection string, pull newer image,
 * remove) and the Logs (live stream) · Info (ports, data, env with hidden secrets) · Stats (every 5 s while open) tabs.
 */
@Composable
fun ContainerScreen(
    state: AppState,
    containerId: String,
    onBack: () -> Unit,
    onOpenTerminal: (String) -> Unit,
    source: ContainersSource = StoreContainers,
) {
    val machineId = state.machine?.id
    if (state.machine?.has(Feature.CONTAINERS) != true) {
        RcScreen(header = { TopBar("Container", onBack = onBack) }) { EmptyState("Update rc on this computer to manage Docker containers from here.") }
        return
    }
    val cached = remember(containerId) { ContainersCache.get(machineId)?.containers?.firstOrNull { it.id == containerId || it.name == containerId } }
    var info by remember(containerId) { mutableStateOf<ContainerInfo?>(null) }
    var gone by remember { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableStateOf("logs") }
    var busy by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var pullJob by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val clip = LocalClipboardManager.current
    suspend fun reload() {
        try { info = source.inspect(containerId); gone = null }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: dev.remotecontrol.net.RcException) { if (e.code == "not_found") gone = "This container no longer exists." else Store.errors.value = e.message }
        catch (e: Exception) { Store.errors.value = e.message }
    }
    fun act(key: String, block: suspend () -> Unit) = scope.launch {
        busy = key
        try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Store.errors.value = e.message ?: "Something went wrong" } finally { busy = null }
    }
    // The state (running, restarting, …) changes on its own: re-read it every 5 s while the screen shows.
    PollWhileVisible(containerId, 5_000) { reload() }
    val c: Container? = info?.asContainer() ?: cached
    val pull = rememberJob(source, pullJob)

    RcScreen(header = {
        TopBar(c?.name ?: containerId, subtitle = c?.image, onBack = onBack) {
            Box {
                IconBtn(R.drawable.ic_more, "More actions", { menu = true })
                DropdownMenu(menu, { menu = false }, containerColor = Rc.raised2) {
                    if (c?.kind != null) DropdownMenuItem({ Text("Copy connection string", style = RcType.body13) }, {
                        menu = false
                        act("conn") { clip.setText(AnnotatedString(source.connection(containerId))); Store.errors.value = "Connection string copied" }
                    })
                    DropdownMenuItem({ Text("Pull newer image", style = RcType.body13) }, { menu = false; act("pull") { pullJob = source.pull(containerId) } })
                    DropdownMenuItem({ Text("Remove container…", style = RcType.body13.copy(color = Rc.coral)) }, { menu = false; removing = true })
                }
            }
        }
    }) {
        if (gone != null) { EmptyState(gone!!); return@RcScreen }
        if (c == null) { EmptyState("Loading…"); return@RcScreen }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            PillView(statePill(c))
            if (c.running) ago(c.startedAt)?.let { PillView(Pill("up $it", PillTone.Off)) }
            c.ports.firstOrNull { it.hostPort > 0 }?.let { PortTag(hostAddress(it)) }
        }
        ActRow {
            ActTile(if (busy == "restart") "Restarting…" else "Restart", R.drawable.ic_refresh, Modifier.weight(1f), enabled = busy == null) {
                act("restart") { source.action(containerId, "restart"); reload() }
            }
            if (c.running || c.state == "restarting") ActTile(if (busy == "stop") "Stopping…" else "Stop", R.drawable.ic_stop, Modifier.weight(1f), danger = true, enabled = busy == null) {
                act("stop") { source.action(containerId, "stop"); reload() }
            } else ActTile(if (busy == "start") "Starting…" else "Start", R.drawable.ic_play, Modifier.weight(1f), enabled = busy == null) {
                act("start") { source.action(containerId, "start"); reload() }
            }
            ActTile("Shell", R.drawable.ic_term, Modifier.weight(1f).testTag("act-shell"), enabled = c.running && busy == null) {
                act("shell") { onOpenTerminal(source.shell(containerId, connect = false).termId) }
            }
            if (c.kind != null) ActTile("Connect", R.drawable.ic_zap, Modifier.weight(1f).testTag("act-connect"), enabled = c.running && busy == null) {
                act("connect") { onOpenTerminal(source.shell(containerId, connect = true).termId) }
            }
        }
        pull?.let { JobCard(it, onDismiss = { pullJob = null }) }
        ScrollTabs(listOf(TabSpec("logs", "Logs"), TabSpec("info", "Info"), TabSpec("stats", "Stats")), tab) { tab = it }
        when (tab) {
            "logs" -> LogsTab(source, containerId, state.conn is dev.remotecontrol.model.Conn.Online, Modifier.weight(1f)) { t -> clip.setText(AnnotatedString(t)) }
            "info" -> InfoTab(info, source, containerId)
            else -> StatsTab(source, containerId)
        }
    }
    val i = info
    if (removing && i != null) RemoveSheet(i, source, onDismiss = { removing = false }, onRemoved = { removing = false; onBack() })
}

@Composable
private fun LogsTab(source: ContainersSource, containerId: String, online: Boolean, modifier: Modifier, onCopy: (String) -> Unit) {
    // a new stream after a reconnect: the computer stops a phone's streams when it disconnects
    val stream = rememberLogStream(source, containerId = containerId, active = online)
    var filter by remember { mutableStateOf("") }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiveBadge(stream.ended) { stream.generation++ }
            Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Rc.raised).padding(horizontal = 10.dp, vertical = 8.dp)) {
                if (filter.isEmpty()) Text("Filter logs", style = RcType.body12_5.copy(color = Rc.faint))
                BasicTextField(filter, { filter = it }, singleLine = true, textStyle = RcType.body12_5.copy(color = Rc.text), cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth().testTag("log-filter"))
            }
            IconBtn(R.drawable.ic_copy, "Copy logs", { onCopy(logText(stream.lines.matching(filter))) })
        }
        LogList(stream.lines.matching(filter), Modifier.weight(1f), empty = if (filter.isBlank()) "No log lines yet." else "No lines match.")
    }
}

@Composable
private fun InfoTab(info: ContainerInfo?, source: ContainersSource, containerId: String) {
    if (info == null) { EmptyState("Loading…"); return }
    val revealed = remember(containerId) { mutableStateMapOf<String, String>() }
    val scope = rememberCoroutineScope()
    LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
        item {
            Group {
                KvRow("Image", info.image, mono = true, divider = false)
                info.ports.forEach { p -> KvRow("Ports", portText(p), mono = true) }
                if (info.ports.isEmpty()) KvRow("Ports", "none published")
                info.mounts.forEach { m ->
                    val what = when (m.type) { "volume" -> "volume ${m.name ?: ""}".trim(); "bind" -> m.source ?: "folder"; else -> m.type }
                    KvRow("Data", "$what → ${m.destination}", mono = true)
                }
                KvRow("Restart", info.restartPolicy)
                ago(info.createdAt)?.let { KvRow("Created", if (it == "just now") it else "$it ago") }
                info.cmd?.takeIf { it.isNotBlank() }?.let { KvRow("Command", it, mono = true) }
                info.rcProject?.let { KvRow("Project", it) }
            }
        }
        if (info.env.isNotEmpty()) {
            item { SectionTitle("Environment") }
            item {
                Group {
                    info.env.forEachIndexed { i, e ->
                        val shown = revealed[e.name] ?: e.value
                        KvRow(e.name, if (e.masked && shown == null) "••••••••" else shown.orEmpty(), labelMono = true, divider = i > 0, trailing = if (e.masked) { {
                            IconBtn(R.drawable.ic_eye, if (revealed.containsKey(e.name)) "Hide ${e.name}" else "Show ${e.name}", {
                                if (revealed.containsKey(e.name)) revealed.remove(e.name)
                                else scope.launch { runCatching { source.reveal(containerId, e.name) }.onSuccess { revealed[e.name] = it }.onFailure { Store.errors.value = it.message } }
                            }, tint = Rc.faint)
                        } } else null)
                    }
                }
            }
            item { Note("Values whose names contain PASSWORD, SECRET, TOKEN or KEY stay hidden until you tap the eye.") }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun StatsTab(source: ContainersSource, containerId: String) {
    var stats by remember { mutableStateOf<ContainerStats?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    // Only while this tab shows (docker stats takes about a second on the computer).
    PollWhileVisible(containerId, 5_000) {
        try { stats = source.stats(containerId); error = null } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message }
    }
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        val s = stats
        if (s == null) { Text(error ?: "Reading stats…", style = RcType.body13.copy(color = Rc.faint)); return@Column }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatBox(formatCpu(s.cpu), "CPU", (s.cpu / 100).toFloat(), Modifier.weight(1f))
            StatBox(formatBytes(s.memBytes), if (s.memLimitBytes > 0) "Memory of ${formatBytes(s.memLimitBytes)}" else "Memory",
                if (s.memLimitBytes > 0) s.memBytes.toFloat() / s.memLimitBytes else null, Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatBox(formatBytes(s.netInBytes), "Network in / ${formatBytes(s.netOutBytes)} out", null, Modifier.weight(1f))
            StatBox(s.volumeBytes?.let { formatBytes(it) } ?: "—", "Volume size", null, Modifier.weight(1f))
        }
        Note("Refreshes every 5 seconds while this tab is open.", Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun StatBox(value: String, label: String, fraction: Float?, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(Rc.raised).border(1.dp, Rc.hair, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(value, style = RcType.head14.copy(fontSize = RcType.head14.fontSize * 1.2f))
        Text(label, style = RcType.small11_5, maxLines = 1)
        if (fraction != null) Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Rc.raised2)) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(4.dp).background(Rc.accent))
        }
    }
}

/** Remove: type the name to confirm; "Also delete its data" is a separate switch, off by default. */
@Composable
fun RemoveSheet(info: ContainerInfo, source: ContainersSource, onDismiss: () -> Unit, onRemoved: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    var deleteData by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val vols = info.volumes
    RcSheet(onDismiss = onDismiss, actions = {
        GhostButton("Keep it", Modifier.weight(1f), onDismiss)
        RcButton(if (working) "Removing…" else "Remove container", ButtonKind.Danger, Modifier.weight(1f).testTag("confirm-remove"), enabled = typed == info.name && !working) {
            working = true; error = null
            scope.launch {
                try {
                    val r = source.remove(info.id, typed, deleteData)
                    if (r.volumesKept.isNotEmpty()) Store.errors.value = "Removed. Kept " + r.volumesKept.joinToString { "${it.name} (${it.reason})" }
                    onRemoved()
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "Couldn't remove it" } finally { working = false }
            }
        }
    }) {
        Text("Remove ${info.name}?", style = RcType.sheet16)
        Text("The container is stopped and deleted. Its image stays on this computer.", style = RcType.body12_5.copy(color = Rc.soft), modifier = Modifier.padding(top = 4.dp))
        if (vols.isNotEmpty()) Row(
            Modifier.padding(top = 14.dp).fillMaxWidth().clip(RoundedCornerShape(Rc.groupRadius)).background(Rc.sunken).border(1.dp, Rc.hair, RoundedCornerShape(Rc.groupRadius)).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Also delete its data", style = RcType.label13)
                val size = vols.mapNotNull { it.sizeBytes }.takeIf { it.isNotEmpty() }?.sum()?.let { " · ${formatBytes(it)}" } ?: ""
                Text("Volume${if (vols.size > 1) "s" else ""} ${vols.joinToString { it.name ?: "?" }}$size. This can't be undone.", style = RcType.small11_5)
            }
            Box(Modifier.testTag("delete-data")) { RcSwitch(deleteData) { deleteData = it } }
        }
        Text("Type ${info.name} to confirm", style = RcType.body12_5.copy(color = Rc.soft), modifier = Modifier.padding(top = 14.dp, bottom = 5.dp, start = 2.dp))
        Input(typed, { typed = it }, mono = true, fieldModifier = Modifier.testTag("confirm-name"))
        error?.let { Text(it, style = RcType.body12_5.copy(color = Rc.coral), modifier = Modifier.padding(top = 8.dp)) }
    }
}
