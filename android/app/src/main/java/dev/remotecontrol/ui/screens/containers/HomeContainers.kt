package dev.remotecontrol.ui.screens.containers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.DockerStates
import dev.remotecontrol.model.Feature
import dev.remotecontrol.state.HomeRow
import dev.remotecontrol.state.Pill
import dev.remotecontrol.state.PillTone
import dev.remotecontrol.state.Store
import dev.remotecontrol.state.containerSubtitle
import dev.remotecontrol.state.homeRows
import dev.remotecontrol.state.mainPort
import dev.remotecontrol.state.problemPill
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

/**
 * Home's Containers section: up to 3 running or recently used containers (a compose project is one row) and "See all".
 * Asked for once each time Home shows. Hidden when the computer lacks feature `containers` or Docker isn't installed.
 */
@Composable
fun HomeContainers(
    state: AppState,
    onSeeAll: () -> Unit,
    onOpenContainer: (String) -> Unit,
    onOpenProject: (String) -> Unit,
    source: ContainersSource = StoreContainers,
) {
    val machineId = state.machine?.id
    if (state.machine?.has(Feature.CONTAINERS) != true) return
    val cache by ContainersCache.last.collectAsState()
    val list = cache?.takeIf { it.first == machineId }?.second
    val online = state.conn is Conn.Online
    LaunchedEffect(machineId, online) { if (online) runCatching { source.list() }.onSuccess { ContainersCache.put(machineId, it) } }
    var starting by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val l = list ?: return
    if (l.docker.state == DockerStates.NOT_INSTALLED) return
    val rows = if (l.docker.ok) homeRows(l) else emptyList()
    // One column: a lazy list item lays out its children on top of each other otherwise.
    Column {
        Row(Modifier.fillMaxWidth().padding(start = Rc.gutter, end = Rc.gutter, top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Containers", style = RcType.section13)
            Spacer(Modifier.weight(1f))
            Text("See all", style = RcType.body12_5.copy(color = Rc.accentHi), modifier = Modifier.testTag("containers-see-all").clickable(onClick = onSeeAll).padding(4.dp))
        }
        Group(Modifier.testTag("home-containers")) {
            when {
                !l.docker.ok -> GroupItem("Docker isn't running", subtitle = "Start it to see your containers", leading = { IcoBox(R.drawable.ic_box) },
                    trailing = { MiniButton("Start", onClick = onSeeAll) }, onClick = onSeeAll)
                rows.isEmpty() -> GroupItem("No containers yet", subtitle = "Start a database or a compose project", leading = { IcoBox(R.drawable.ic_box) },
                    trailing = { MiniButton("New", onClick = onSeeAll) }, onClick = onSeeAll)
                else -> rows.forEachIndexed { i, r ->
                    when (r) {
                        is HomeRow.Box -> {
                            val c = r.c
                            val pill = problemPill(c)
                            GroupItem(c.name, subtitle = containerSubtitle(c.copy(project = null)), divider = i > 0, leading = { IcoBox(R.drawable.ic_box) },
                                trailing = {
                                    when {
                                        pill != null -> PillView(pill)
                                        c.running -> mainPort(c)?.let { PortTag(it) }
                                        else -> MiniButton(if (starting == c.id) "Starting…" else "Start", enabled = starting == null) {
                                            starting = c.id
                                            scope.launch {
                                                try { ContainersCache.put(machineId, source.action(c.id, "start")) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                                catch (e: Exception) { Store.errors.value = e.message } finally { starting = null }
                                            }
                                        }
                                    }
                                },
                                onClick = { onOpenContainer(c.id) })
                        }
                        is HomeRow.Project -> {
                            val p = r.p
                            GroupItem(p.name, subtitle = "Compose · ${p.running} of ${p.total.coerceAtLeast(p.running)} running", divider = i > 0, leading = { IcoBox(R.drawable.ic_box) },
                                trailing = { if (p.running > 0) PillView(Pill("Up", PillTone.Run)) else PillView(Pill("Down", PillTone.Off)) },
                                onClick = { onOpenProject(p.name) })
                        }
                    }
                }
            }
        }
    }
}
