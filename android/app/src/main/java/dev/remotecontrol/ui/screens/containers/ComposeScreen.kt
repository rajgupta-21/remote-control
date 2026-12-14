package dev.remotecontrol.ui.screens.containers

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.ComposeInfoReply
import dev.remotecontrol.model.ComposeProblem
import dev.remotecontrol.model.Feature
import dev.remotecontrol.state.Store
import dev.remotecontrol.state.composeSummary
import dev.remotecontrol.state.fixPrompt
import dev.remotecontrol.state.servicesOf
import dev.remotecontrol.state.tildePath
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

/**
 * A compose project: Up · Down · Restart · Pull (jobs), its services, a warning card for each failing service (Open logs,
 * Ask a session to fix it) and the combined live logs of all services.
 */
@Composable
fun ComposeScreen(
    state: AppState,
    project: String,
    onBack: () -> Unit,
    onOpenContainer: (String) -> Unit,
    /** Starts the usual new-session flow in [cwd] with [prompt] filled in. */
    onAskFix: (cwd: String, prompt: String) -> Unit,
    source: ContainersSource = StoreContainers,
) {
    val machineId = state.machine?.id
    if (state.machine?.has(Feature.CONTAINERS) != true) {
        RcScreen(header = { TopBar(project, onBack = onBack) }) { EmptyState("Update rc on this computer to manage Docker containers from here.") }
        return
    }
    var list by remember(machineId) { mutableStateOf(ContainersCache.get(machineId)) }
    var info by remember(project) { mutableStateOf<ComposeInfoReply?>(null) }
    var jobId by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    PollWhileVisible(project, 5_000) { source.list().also { list = it; ContainersCache.put(machineId, it) } }
    // Problems read a few log lines per failing service: every 10 s is plenty.
    PollWhileVisible(project, 10_000) { info = source.composeInfo(project) }
    val job = rememberJob(source, jobId)
    androidx.compose.runtime.LaunchedEffect(job?.state) {
        if (job != null && !job.running) runCatching { list = source.list(); info = source.composeInfo(project) }
    }
    val p = info?.project ?: list?.projects?.firstOrNull { it.name == project }
    val services = list?.let { servicesOf(project, it.containers) }.orEmpty()
    fun run(action: String) = scope.launch {
        busy = true
        try { jobId = source.composeAction(project, action) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Store.errors.value = e.message } finally { busy = false }
    }
    val stillBusy = busy || job?.running == true

    RcScreen(header = { TopBar(project, subtitle = p?.configFiles?.firstOrNull()?.let { tildePath(it) } ?: p?.workingDir?.let { tildePath(it) }, onBack = onBack) }) {
        Row(Modifier.padding(horizontal = 16.dp).padding(bottom = 10.dp)) { PillView(composeSummary(services)) }
        ActRow {
            ActTile("Up", R.drawable.ic_up, Modifier.weight(1f).testTag("compose-up"), enabled = !stillBusy) { run("up") }
            ActTile("Down", R.drawable.ic_down, Modifier.weight(1f), danger = true, enabled = !stillBusy) { run("down") }
            ActTile("Restart", R.drawable.ic_refresh, Modifier.weight(1f), enabled = !stillBusy) { run("restart") }
            ActTile("Pull", R.drawable.ic_pull, Modifier.weight(1f), enabled = !stillBusy) { run("pull") }
        }
        job?.let { JobCard(it, onDismiss = { jobId = null }) }
        val stream = rememberLogStream(source, project = project, active = state.conn is dev.remotecontrol.model.Conn.Online)
        LazyColumn(Modifier.fillMaxSize()) {
            item { SectionTitle("Services") }
            item {
                if (services.isEmpty()) EmptyState("No containers yet. Tap Up to start the project.")
                else Group(Modifier.testTag("services")) {
                    services.forEachIndexed { i, c ->
                        ContainerRow(c.copy(name = c.service ?: c.name), divider = i > 0, showProject = false, onOpen = { onOpenContainer(c.id) },
                            onStart = { scope.launch { runCatching { source.action(c.id, "start") }.onFailure { Store.errors.value = it.message } } })
                    }
                }
            }
            info?.problems?.forEach { pr ->
                item { ProblemCard(pr, onOpenLogs = { onOpenContainer(pr.containerId) }, onAsk = p?.workingDir?.let { cwd -> { onAskFix(cwd, fixPrompt(p, pr)) } }) }
            }
            item { SectionTitle("Recent logs · all services") }
            item {
                Row(Modifier.padding(horizontal = 16.dp).padding(bottom = 6.dp)) { LiveBadge(stream.ended) { stream.generation++ } }
                LogList(stream.lines, Modifier.padding(horizontal = 16.dp).height(260.dp).clip(RoundedCornerShape(12.dp)), showTime = false)
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun ProblemCard(p: ComposeProblem, onOpenLogs: () -> Unit, onAsk: (() -> Unit)?) {
    val what = when { p.state == "restarting" -> "keeps restarting"; (p.exitCode ?: 0) != 0 -> "exited with code ${p.exitCode}"; else -> "is unhealthy" }
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(Rc.groupRadius)).background(Rc.raised)
            .border(1.dp, Rc.amber.copy(alpha = 0.35f), RoundedCornerShape(Rc.groupRadius)).padding(horizontal = 14.dp, vertical = 12.dp).testTag("problem-${p.service}"),
    ) {
        Text("${p.service} $what", style = RcType.head14)
        if (p.lines.isNotEmpty()) Text(
            p.lines.joinToString("\n"), style = RcType.mono10.copy(color = Rc.text.copy(alpha = 0.85f)),
            modifier = Modifier.padding(top = 6.dp, bottom = 10.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Rc.sunken).padding(horizontal = 10.dp, vertical = 8.dp),
        ) else Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MiniButton("Open logs", ghost = true, onClick = onOpenLogs)
            if (onAsk != null) MiniButton("Ask a session to fix it", Modifier.testTag("ask-fix"), onClick = onAsk)
        }
    }
}
