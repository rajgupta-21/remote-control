package dev.remotecontrol.ui.screens.containers

import dev.remotecontrol.net.errorText
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Container
import dev.remotecontrol.model.ContainerListReply
import dev.remotecontrol.model.DockerStates
import dev.remotecontrol.model.Feature
import dev.remotecontrol.state.ContainerFilter
import dev.remotecontrol.state.ListRow
import dev.remotecontrol.state.Pill
import dev.remotecontrol.state.PillTone
import dev.remotecontrol.state.Store
import dev.remotecontrol.state.composeSummary
import dev.remotecontrol.state.containerSubtitle
import dev.remotecontrol.state.dockerHeadline
import dev.remotecontrol.state.filterBy
import dev.remotecontrol.state.filterCounts
import dev.remotecontrol.state.listRows
import dev.remotecontrol.state.mainPort
import dev.remotecontrol.state.problemPill
import dev.remotecontrol.state.statePill
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.ErrorAction
import dev.remotecontrol.ui.components.ErrorState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

const val INSTALL_DOCKER_URL = "https://docs.docker.com/get-docker/"

/**
 * Containers (feature `containers`): compose projects and containers in one list with All / Running / Stopped chips, refreshed
 * every 5 s while open, and + for a new container. Docker stopped or missing is an empty state here, not a page of its own.
 */
@Composable
fun ContainersScreen(
    state: AppState,
    onBack: () -> Unit,
    onOpenContainer: (String) -> Unit,
    onOpenProject: (String) -> Unit,
    onOpenTerminal: (String) -> Unit,
    /** The project a new container is labelled with (the one last used for a session). */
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
        catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = dev.remotecontrol.net.reasonOf(e) }
    }
    fun act(key: String, failed: String, block: suspend () -> Unit) = scope.launch {
        busy = key
        try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Store.fail(failed, e) } finally { busy = null }
    }
    if (has && online) PollWhileVisible(machineId, 5_000) { refresh() }
    val job = rememberJob(source, watched)
    // A finished job changes the list (new container, compose up): refresh at once, and open a new container.
    LaunchedEffect(job?.state) {
        val j = job ?: return@LaunchedEffect
        if (j.running) return@LaunchedEffect
        refresh()
        if (j.kind == "create" && j.state == "done" && j.containerId != null) { watched = null; onOpenContainer(j.containerId) }
    }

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
            l == null && error != null -> ErrorState("Couldn't load the containers", error!!, icon = R.drawable.ic_box, primary = ErrorAction("Try again") { error = null; scope.launch { refresh() } })
            l == null -> dev.remotecontrol.ui.components.SkeletonRows(Modifier.padding(top = Rc.space.s))
            !l.docker.ok -> DockerOff(l, source, onOpenTerminal, refresh = { refresh() })
            else -> {
                val rows = listRows(l)
                val counts = filterCounts(rows)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Rc.gutter).padding(top = 4.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ContainerFilter.entries.forEach { f -> Chip("${f.label} ${counts[f] ?: 0}", Modifier.testTag("filter-${f.name}"), selected = f == filter) { filter = f } }
                }
                job?.let { JobCard(it, onDismiss = { watched = null }) }
                val shown = rows.filterBy(filter)
                LazyColumn(Modifier.fillMaxSize()) {
                    item {
                        if (shown.isEmpty()) EmptyState(if (rows.isEmpty()) "No containers on this computer yet. Tap + to start one." else "Nothing ${filter.label.lowercase()}.", icon = R.drawable.ic_box)
                        else Group(Modifier.testTag("containers")) {
                            shown.forEachIndexed { i, r ->
                                when (r) {
                                    is ListRow.Project -> ProjectRow(r, divider = i > 0, busy = busy == "up:${r.p.name}", onOpen = { onOpenProject(r.p.name) },
                                        onUp = { act("up:${r.p.name}", "Couldn't start ${r.p.name}") { watched = source.composeAction(r.p.name, "up") } })
                                    is ListRow.Box -> ContainerRow(r.c, divider = i > 0, busy = busy == "start:${r.c.id}", onOpen = { onOpenContainer(r.c.id) },
                                        onStart = { act("start:${r.c.id}", "Couldn't start the container") { list = source.action(r.c.id, "start").also { ContainersCache.put(machineId, it) } } })
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(16.dp)) }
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
}

/** A container row: state dot, name, "image · up 3 h", then a problem pill, its port, or Start. */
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

/** A compose project row: name, "Compose · 2 running · 1 restarting", then Up when nothing runs. */
@Composable
private fun ProjectRow(r: ListRow.Project, divider: Boolean, busy: Boolean, onOpen: () -> Unit, onUp: () -> Unit) {
    val summary = composeSummary(r.services)
    GroupItem(
        r.p.name, subtitle = "Compose · ${summary.text}", divider = divider, leading = { ToneDot(summary.tone) },
        trailing = { if (!r.up) MiniButton(if (busy) "Starting…" else "Up", enabled = !busy, onClick = onUp) else if (summary.tone != PillTone.Run) PillView(Pill(summary.text.substringAfter(" · ", summary.text), summary.tone)) },
        onClick = onOpen,
    )
}

/** Docker isn't running (Start Docker) or isn't installed (a link to install it): the list's empty state. */
@Composable
private fun DockerOff(l: ContainerListReply, source: ContainersSource, onOpenTerminal: (String) -> Unit, refresh: suspend () -> Unit) {
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var starting by remember { mutableStateOf(false) }
    val installed = l.docker.state == DockerStates.NOT_RUNNING
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp).testTag("docker-off"), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(56.dp))
        Text(if (installed) "Docker isn't running" else "Docker isn't installed", style = RcType.sheet16, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            if (installed) "Start it to see and manage your containers. On Linux this opens a terminal that may ask for your password."
            else "Install Docker on this computer, then come back here.",
            style = RcType.body13.copy(color = Rc.soft), textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        if (installed) RcButton(if (starting) "Starting Docker…" else "Start Docker", modifier = Modifier.fillMaxWidth().testTag("start-docker"), enabled = !starting) {
            starting = true
            scope.launch {
                try {
                    source.dockerStart()?.let { onOpenTerminal(it.termId) }
                    // Docker takes a while to come up: ask again a few times so the list appears by itself.
                    repeat(12) { kotlinx.coroutines.delay(5_000); refresh() }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Store.fail("Couldn't start Docker", e) } finally { starting = false }
            }
        } else RcButton("How to install Docker", modifier = Modifier.fillMaxWidth()) { runCatching { uri.openUri(INSTALL_DOCKER_URL) } }
    }
}
