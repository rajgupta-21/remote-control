package dev.remotecontrol.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.UpdateInfo
import dev.remotecontrol.model.UpdateStarted
import dev.remotecontrol.state.StepRow
import dev.remotecontrol.state.StepStatus
import dev.remotecontrol.state.Store
import dev.remotecontrol.state.UpdateRun
import dev.remotecontrol.state.UpdateStage
import dev.remotecontrol.state.updateStage
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.ErrorAction
import dev.remotecontrol.ui.components.ErrorState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** What the sheet is doing before (or instead of) showing an update run. */
internal sealed interface UpdatePhase {
    data object Checking : UpdatePhase
    data class CheckFailed(val message: String) : UpdatePhase
    data class Ready(val info: UpdateInfo) : UpdatePhase
    /** The `updateApply` request is on its way. */
    data object Starting : UpdatePhase
    data class StartFailed(val message: String) : UpdatePhase
    /** Showing the run from [Store.update]. */
    data object Progress : UpdatePhase
}

/**
 * Settings → Computer software → Check for updates. Checks first, lists what changed, then follows the update's steps
 * live, through the expected restart, until the computer is back on the new commit (or says why it isn't).
 */
@Composable
fun UpdateSheet(
    onDismiss: () -> Unit,
    check: suspend () -> UpdateInfo = { Store.updateCheck() },
    apply: suspend (force: Boolean) -> UpdateStarted = { Store.updateApply(it) },
    runs: StateFlow<UpdateRun?> = Store.update,
    now: () -> Long = System::currentTimeMillis,
) {
    val run by runs.collectAsState()
    val openedAt = remember { now() }
    // A run already going (or just finished) when the sheet opens is shown instead of a new check.
    var phase by remember { mutableStateOf(if (run?.live(openedAt) == true) UpdatePhase.Progress else UpdatePhase.Checking) }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(attempt) {
        if (phase != UpdatePhase.Checking) return@LaunchedEffect
        phase = try { UpdatePhase.Ready(check()) } catch (e: CancellationException) { throw e } catch (e: Exception) { UpdatePhase.CheckFailed(e.message ?: "Something went wrong") }
    }
    fun recheck() { phase = UpdatePhase.Checking; attempt++ }
    fun start(force: Boolean) {
        phase = UpdatePhase.Starting
        scope.launch {
            phase = try { apply(force); UpdatePhase.Progress } catch (e: CancellationException) { throw e } catch (e: Exception) { UpdatePhase.StartFailed(e.message ?: "Something went wrong") }
        }
    }
    val r = run
    // An update started while the sheet is open (from here, `rc update` on the computer, or another phone) takes over.
    val stage = when {
        r == null -> null
        phase == UpdatePhase.Progress || phase == UpdatePhase.Starting -> updateStage(r)
        phase is UpdatePhase.Ready && r.startedAt > openedAt -> updateStage(r)
        else -> null
    }
    // The run was forgotten (another computer was chosen): there is nothing to follow, so check again.
    LaunchedEffect(r == null && phase == UpdatePhase.Progress) { if (r == null && phase == UpdatePhase.Progress) recheck() }

    RcSheet(
        onDismiss = onDismiss, title = "Update rc",
        actions = when {
            stage != null -> stageActions(stage, onDismiss, ::recheck)
            else -> when (val p = phase) {
                is UpdatePhase.Ready -> readyActions(p.info, onDismiss, ::start, ::recheck)
                else -> null
            }
        },
    ) {
        if (stage != null) StageBody(stage)
        else when (val p = phase) {
            UpdatePhase.Checking -> Loading("Checking for updates…", "rc asks its branch for new changes.", Modifier.testTag("update-checking"))
            is UpdatePhase.CheckFailed -> ErrorState("Couldn't check for updates", p.message, icon = R.drawable.ic_refresh, primary = ErrorAction("Try again", ::recheck))
            is UpdatePhase.Ready -> ReadyBody(p.info)
            UpdatePhase.Starting, UpdatePhase.Progress -> Loading("Starting the update…", null)
            is UpdatePhase.StartFailed -> ErrorState(
                "Couldn't start the update", p.message, icon = R.drawable.ic_refresh,
                primary = ErrorAction("Check again", ::recheck), secondary = ErrorAction("Close", onDismiss),
            )
        }
    }
}

private fun readyActions(info: UpdateInfo, onDismiss: () -> Unit, start: (Boolean) -> Unit, recheck: () -> Unit): @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
    if (info.behind == 0) {
        RcButton("Close", ButtonKind.Ghost, Modifier.weight(1f), onClick = onDismiss)
        RcButton("Check again", modifier = Modifier.weight(1f), onClick = recheck)
    } else {
        RcButton("Not now", ButtonKind.Ghost, Modifier.weight(1f), onClick = onDismiss)
        val blocked = info.dirty || info.ahead > 0
        if (info.busy && !blocked) RcButton("Update anyway", ButtonKind.Danger, Modifier.weight(1f).testTag("update-anyway")) { start(true) }
        else RcButton("Update now", modifier = Modifier.weight(1f).testTag("update-now"), enabled = !blocked) { start(false) }
    }
}

private fun stageActions(stage: UpdateStage, onDismiss: () -> Unit, recheck: () -> Unit): (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = when (stage) {
    is UpdateStage.Running, is UpdateStage.Restarting -> null
    is UpdateStage.Failed -> ({
        RcButton("Close", ButtonKind.Ghost, Modifier.weight(1f), onClick = onDismiss)
        RcButton("Check again", modifier = Modifier.weight(1f), onClick = recheck)
    })
    else -> ({ RcButton("Done", modifier = Modifier.weight(1f), onClick = onDismiss) })
}

@Composable
private fun ReadyBody(info: UpdateInfo) {
    val where = listOfNotNull(info.branch?.let { "on $it" }).joinToString("")
    if (info.behind == 0) {
        Status(R.drawable.ic_check, Rc.mint, "rc is up to date", listOf("Version ${info.current}", where).filter { it.isNotBlank() }.joinToString(" "), Modifier.testTag("update-uptodate"))
        Warnings(info, Modifier.padding(top = 12.dp))
        return
    }
    val n = info.behind
    Status(R.drawable.ic_down, Rc.accentHi, "$n new ${if (n == 1) "change" else "changes"}",
        listOfNotNull(info.current.ifBlank { null }?.let { c -> info.latest?.let { "$c → $it" } ?: c }, where.ifBlank { null }).joinToString(" "),
        Modifier.testTag("update-available"))
    Warnings(info, Modifier.padding(top = 12.dp))
    Text("What changed", style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
    if (info.commits.isEmpty()) EmptyState("No details for these changes.", Modifier.padding(horizontal = 0.dp))
    else Group(Modifier.padding(horizontal = 0.dp)) {
        info.commits.forEachIndexed { i, c -> GroupItem(c.subject.ifBlank { "(no message)" }, subtitle = c.sha, subtitleMono = true, divider = i > 0) }
    }
    if (n > info.commits.size && info.commits.isNotEmpty())
        Text("and ${n - info.commits.size} more", style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(top = 6.dp))
}

/** Why an update can't (or shouldn't) run right now, in plain words. */
@Composable
private fun Warnings(info: UpdateInfo, modifier: Modifier = Modifier) {
    val lines = buildList {
        if (info.dirty) add("The rc folder on your computer has local changes. Commit or undo them first, then update.")
        if (info.ahead > 0) add("The rc folder has ${info.ahead} ${if (info.ahead == 1) "commit" else "commits"} that ${if (info.ahead == 1) "isn't" else "aren't"} on ${info.branch ?: "its branch"}, so it can't be updated safely.")
        if (info.busy && info.behind > 0) add("An agent is working right now. Updating restarts rc, which stops it.")
        if (!info.restartable && info.behind > 0) add("rc was started by hand, so you'll need to restart it on your computer after the update.")
    }
    if (lines.isEmpty()) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        lines.forEach { l ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Rc.amberWash).padding(horizontal = 12.dp, vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.padding(top = 6.dp).size(6.dp).clip(CircleShape).background(Rc.amber))
                Text(l, style = RcType.small11_5.copy(color = Rc.text))
            }
        }
    }
}

@Composable
private fun StageBody(stage: UpdateStage) {
    when (stage) {
        is UpdateStage.Running ->
            if (stage.rows.isEmpty()) Loading("Starting the update…", null)
            else {
                Loading("Updating rc…", "You can close this. The update keeps going on your computer.", Modifier.testTag("update-running"))
                Steps(stage.rows)
            }
        is UpdateStage.Restarting -> {
            Loading(
                if (stage.reconnecting) "Restarting… reconnecting" else "Restarting rc on the new version…",
                "This usually takes under a minute. If it doesn't come back, start rc on your computer.",
                Modifier.testTag("update-restarting"),
            )
            Steps(stage.rows)
        }
        is UpdateStage.Done -> Status(R.drawable.ic_check, Rc.mint, stage.to?.let { "Updated to $it" } ?: "Updated", "rc is running the new version.", Modifier.testTag("update-done"))
        is UpdateStage.RestartToFinish -> Status(R.drawable.ic_refresh, Rc.amber, stage.to?.let { "Updated to $it" } ?: "Updated", stage.message.trimEnd('.') + ".", Modifier.testTag("update-restart-to-finish"))
        is UpdateStage.StillOld -> Status(
            R.drawable.ic_refresh, Rc.amber, "Back, but still on ${stage.commit ?: "the old version"}",
            "The update to ${stage.to} is installed, but rc started the old code. Restart rc on your computer to finish.", Modifier.testTag("update-still-old"),
        )
        is UpdateStage.Failed -> {
            Status(R.drawable.ic_x, Rc.coral, "The update didn't finish", stage.message, Modifier.testTag("update-failed"))
            when (stage.rolledBack) {
                true -> Note("rc went back to the version it had before, so nothing changed.", Rc.mintWash)
                false -> Note("Going back to the previous version failed too${stage.rollbackError?.let { ": $it" } ?: ""}. Open the rc folder on your computer and run git status.", Rc.coralWash)
                null -> Unit
            }
            Steps(stage.rows)
        }
    }
}

@Composable
private fun Steps(rows: List<StepRow>) {
    if (rows.isEmpty()) return
    Group(Modifier.padding(horizontal = 0.dp).padding(top = 12.dp)) {
        rows.forEachIndexed { i, s ->
            GroupItem(
                s.label, subtitle = s.message, subtitleLines = 3, divider = i > 0,
                titleColor = when (s.status) { StepStatus.Failed -> Rc.coral; StepStatus.Active -> Rc.text; StepStatus.Done -> Rc.soft },
                modifier = Modifier.testTag("step-${s.step}-${s.status.name.lowercase()}"),
                leading = {
                    when (s.status) {
                        StepStatus.Done -> RcIcon(R.drawable.ic_check, tint = Rc.mint, size = 16.dp)
                        StepStatus.Active -> CircularProgressIndicator(Modifier.size(16.dp), color = Rc.accentHi, strokeWidth = 2.dp)
                        StepStatus.Failed -> RcIcon(R.drawable.ic_x, tint = Rc.coral, size = 16.dp)
                    }
                },
            )
        }
    }
}

/** Icon in a circle, a title and one or two lines under it. */
@Composable
private fun Status(icon: Int, tint: Color, title: String, text: String?, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(Rc.raised2), contentAlignment = Alignment.Center) { RcIcon(icon, tint = tint, size = 18.dp) }
        Column(Modifier.weight(1f)) {
            Text(title, style = RcType.sheet16)
            text?.takeIf { it.isNotBlank() }?.let { Text(it, style = RcType.body13.copy(color = Rc.soft)) }
        }
    }
}

@Composable
private fun Loading(title: String, text: String?, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), color = Rc.accentHi, strokeWidth = 2.dp) }
        Column(Modifier.weight(1f)) {
            Text(title, style = RcType.sheet16)
            text?.let { Text(it, style = RcType.body13.copy(color = Rc.soft)) }
        }
    }
}

@Composable
private fun Note(text: String, bg: Color) =
    Text(text, style = RcType.small11_5.copy(color = Rc.text), modifier = Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(bg).padding(horizontal = 12.dp, vertical = 9.dp))
