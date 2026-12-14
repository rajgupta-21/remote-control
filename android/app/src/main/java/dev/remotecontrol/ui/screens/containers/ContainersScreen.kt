package dev.remotecontrol.ui.screens.containers

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.ComposeProject
import dev.remotecontrol.model.Container
import dev.remotecontrol.model.ContainerListReply
import dev.remotecontrol.model.DockerStates
import dev.remotecontrol.model.Feature
import dev.remotecontrol.state.ContainerFilter
import dev.remotecontrol.state.PillTone
import dev.remotecontrol.state.Store
import dev.remotecontrol.state.containerSubtitle
import dev.remotecontrol.state.dockerHeadline
import dev.remotecontrol.state.filterBy
import dev.remotecontrol.state.filterCounts
import dev.remotecontrol.state.mainPort
import dev.remotecontrol.state.problemPill
import dev.remotecontrol.state.projectUpText
import dev.remotecontrol.state.servicesOf
import dev.remotecontrol.state.statePill
import dev.remotecontrol.state.tildePath
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

const val INSTALL_DOCKER_URL = "https://docs.docker.com/get-docker/"

/**
 * The Containers page (feature `containers`): compose projects and containers with filter chips, refreshed every 5 s while
 * open; New container; and the "Docker isn't running / installed" states. Reached from Home's "See all".
 */
@Composable
fun ContainersScreen(
    state: AppState,
    onBack: () -> Unit,
    onOpenContainer: (String) -> Unit,
    onOpenProject: (String) -> Unit,
    onOpenTerminal: (String) -> Unit,
    /** The project the New container sheet starts in (the one last used for a session). */
    lastProject: String? = null,
    source: ContainersSource = StoreContainers,
) {
    val machineId = state.machine?.id
    val has = state.machine?.has(Feature.CONTAINERS) == true
    var list by remember(machineId) { mutableStateOf(ContainersCache.get(machineId)) }
    var error by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf(ContainerFilter.All) }
    var newSheet by remember { mutableStateOf(false) }
    var watched by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val online = state.conn is dev.remotecontrol.model.Conn.Online
    suspend fun refresh() {
        try { source.list().also { list = it; error = null; ContainersCache.put(machineId, it) } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "Couldn't read the containers" }
    }
    fun act(key: String, block: suspend () -> Unit) = scope.launch {
        busy = key
        try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Store.errors.value = e.message ?: "Something went wrong" } finally { busy = null }
    }
    if (has && online) PollWhileVisible(machineId, 5_000) { refresh() }
    val job = rememberJob(source, watched)
    // A finished job changes the list (new container, compose up): refresh at once instead of waiting for the next poll.
    androidx.compose.runtime.LaunchedEffect(job?.state) { if (job != null && !job.running) refresh() }

    RcScreen(
        onRefresh = if (has && online) ({ refresh() }) else null,
        header = {
            TopBar("Containers", subtitle = list?.takeIf { it.docker.ok }?.let { dockerHeadline(it) } ?: "This computer", onBack = onBack) {
                if (has && list?.docker?.ok == true) IconBtn(R.drawable.ic_plus, "New container", { newSheet = true }, tint = Rc.accent)
            }
        },
    ) {
        val l = list
        when {
            !has -> EmptyState("Update rc on this computer to manage Docker containers from here.")
            l == null && error != null -> EmptyState(error!!)
            l == null -> EmptyState("Loading containers…")
            !l.docker.ok -> DockerOff(l, onStarted = { t -> if (t != null) onOpenTerminal(t) }, source = source, refresh = { refresh() })
            else -> {
                val counts = filterCounts(l.containers)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ContainerFilter.entries.forEach { f -> Chip("${f.label} ${counts[f] ?: 0}", Modifier.testTag("filter-${f.name}"), selected = f == filter) { filter = f } }
                }
                job?.let { JobCard(it, onDismiss = { watched = null }) }
                LazyColumn(Modifier.fillMaxSize()) {
                    if (l.projects.isNotEmpty() && filter == ContainerFilter.All) {
                        item { SectionTitle("Compose projects") }
                        item {
                            Group(Modifier.testTag("compose-projects")) {
                                l.projects.forEachIndexed { i, p ->
                                    ProjectRow(p, l, divider = i > 0, busy = busy == "up:${p.name}", onOpen = { onOpenProject(p.name) },
                                        onUp = { act("up:${p.name}") { watched = source.composeAction(p.name, "up") } })
                                }
                            }
                        }
                    }
                    val shown = l.containers.filterBy(filter)
                    item { SectionTitle("Containers") }
                    item {
                        if (shown.isEmpty()) EmptyState(if (l.containers.isEmpty()) "No containers on this computer yet. Tap + to start one." else "Nothing ${filter.label.lowercase()}.")
                        else Group(Modifier.testTag("containers")) {
                            shown.forEachIndexed { i, c ->
                                ContainerRow(c, divider = i > 0, busy = busy == "start:${c.id}", onOpen = { onOpenContainer(c.id) },
                                    onStart = { act("start:${c.id}") { list = source.action(c.id, "start").also { ContainersCache.put(machineId, it) } } })
                            }
                        }
                    }
                    item { Note("Tap a row for logs and actions. Containers started by a compose file are grouped under their project above as well.") }
                }
            }
        }
    }
    if (newSheet) NewContainerSheet(
        source = source,
        initialProject = lastProject,
        onDismiss = { newSheet = false },
        onStarted = { jobId -> newSheet = false; watched = jobId },
    )
    // The new container is ready: open it.
    androidx.compose.runtime.LaunchedEffect(job?.state, job?.containerId) {
        val j = job ?: return@LaunchedEffect
        if (j.kind == "create" && j.state == "done" && j.containerId != null) { watched = null; onOpenContainer(j.containerId) }
    }
}

@Composable
fun ContainerRow(c: Container, divider: Boolean, busy: Boolean = false, showProject: Boolean = true, onOpen: () -> Unit, onStart: () -> Unit) {
    val pill = problemPill(c)
    GroupItem(
        c.name, subtitle = containerSubtitle(if (showProject) c else c.copy(project = null)), divider = divider,
        leading = { ToneDot(pill?.tone ?: statePill(c).tone) },
        trailing = {
            when {
                pill != null -> PillView(pill)
                c.running -> mainPort(c)?.let { PortTag(it) }
                else -> MiniButton(if (busy) "Starting…" else "Start", enabled = !busy, onClick = onStart)
            }
        },
        onClick = onOpen,
    )
}

@Composable
private fun ProjectRow(p: ComposeProject, l: ContainerListReply, divider: Boolean, busy: Boolean, onOpen: () -> Unit, onUp: () -> Unit) {
    val services = servicesOf(p.name, l.containers).mapNotNull { it.service }.distinct()
    GroupItem(
        p.name, subtitle = listOfNotNull(p.workingDir?.let { tildePath(it) }, services.joinToString(", ").ifEmpty { null }).joinToString(" · ").ifEmpty { p.status },
        divider = divider, leading = { IcoBox(R.drawable.ic_box) },
        trailing = { projectUpText(p)?.let { PillView(dev.remotecontrol.state.Pill(it, PillTone.Run)) } ?: MiniButton(if (busy) "Starting…" else "Up", enabled = !busy, onClick = onUp) },
        onClick = onOpen,
    )
}

/** Docker isn't running (Start Docker) or isn't installed (how to install it). */
@Composable
private fun DockerOff(l: ContainerListReply, onStarted: (String?) -> Unit, source: ContainersSource, refresh: suspend () -> Unit) {
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var starting by remember { mutableStateOf(false) }
    val running = l.docker.state == DockerStates.NOT_RUNNING
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(48.dp))
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)).background(Rc.raised2), contentAlignment = Alignment.Center) { RcIcon(R.drawable.ic_box, tint = Rc.soft, size = 30.dp) }
        Spacer(Modifier.height(16.dp))
        Text(if (running) "Docker isn't running" else "Docker isn't installed", style = RcType.sheet16, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            if (running) "rc found Docker on this computer, but its engine isn't answering. Start it to see and manage containers here."
            else "rc couldn't find Docker on this computer. Install Docker Desktop (macOS, Windows) or Docker Engine (Linux), then come back here.",
            style = RcType.body13.copy(color = Rc.soft), textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        if (running) {
            RcButton(if (starting) "Starting Docker…" else "Start Docker", modifier = Modifier.fillMaxWidth().testTag("start-docker"), enabled = !starting) {
                starting = true
                scope.launch {
                    try {
                        val t = source.dockerStart()
                        onStarted(t?.termId)
                        // Docker Desktop takes a while; ask again a few times so the page turns into the list by itself.
                        repeat(12) { kotlinx.coroutines.delay(5_000); refresh() }
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Store.errors.value = e.message ?: "Couldn't start Docker" } finally { starting = false }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("On Linux this runs sudo systemctl start docker in a terminal here, which may ask for your password on the computer. On macOS and Windows it opens Docker Desktop.",
                style = RcType.body12_5.copy(color = Rc.soft), textAlign = TextAlign.Center)
            Spacer(Modifier.height(18.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Rc.groupRadius)).background(Rc.raised).padding(horizontal = 14.dp, vertical = 12.dp)) {
                Text("Docker isn't installed?", style = RcType.head14)
                Text("Then the Containers section stays hidden on Home, and this page explains how to install it.", style = RcType.body12_5.copy(color = Rc.soft), modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
                MiniButton("How to install Docker", ghost = true) { runCatching { uri.openUri(INSTALL_DOCKER_URL) } }
            }
        } else RcButton("How to install Docker", modifier = Modifier.fillMaxWidth(), kind = ButtonKind.Primary) { runCatching { uri.openUri(INSTALL_DOCKER_URL) } }
    }
}
