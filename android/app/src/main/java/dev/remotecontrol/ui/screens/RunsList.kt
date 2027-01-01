package dev.remotecontrol.ui.screens

import dev.remotecontrol.net.plainText
import dev.remotecontrol.net.reasonOf
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.ScheduleRun
import dev.remotecontrol.state.Store
import dev.remotecontrol.state.formatWhen
import dev.remotecontrol.state.triggerText
import dev.remotecontrol.state.withRun
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.ErrorAction
import dev.remotecontrol.ui.components.ErrorState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.util.Locale

/** Runs of one schedule ([scheduleId]) or of all, newest first, updated live from `schedule_run` events. */
@Composable
fun RunsSheet(title: String, scheduleId: String?, zone: ZoneId, source: SchedulesSource, onDismiss: () -> Unit, onOpenSession: (String) -> Unit) {
    var runs by remember { mutableStateOf<List<ScheduleRun>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(attempt) {
        try { runs = source.listRuns(scheduleId); error = null } catch (e: CancellationException) { throw e } catch (e: Exception) { error = reasonOf(e) }
    }
    LaunchedEffect(source, scheduleId) { source.runs.collect { r -> runs = runs?.withRun(r, scheduleId) } }
    RcSheet(onDismiss = onDismiss, title = title) {
        val list = runs
        when {
            error != null -> ErrorState("Couldn't load runs", error!!, icon = R.drawable.ic_history, primary = ErrorAction("Try again") { error = null; runs = null; attempt++ })
            list == null -> Text("Loading runs…", style = RcType.body13.copy(color = Rc.soft), modifier = Modifier.testTag("runs-loading"))
            list.isEmpty() -> EmptyState(if (scheduleId == null) "No runs yet." else "This schedule hasn't run yet. Use Run now to try it.", Modifier.testTag("runs-empty"))
            else -> Group(Modifier.padding(horizontal = 0.dp).testTag("runs-list")) {
                list.forEachIndexed { i, r ->
                    RunRow(r, zone, showName = scheduleId == null, divider = i > 0, onOpenSession = onOpenSession, onStop = {
                        scope.launch {
                            try { source.cancelRun(r.id) } catch (e: CancellationException) { throw e } catch (e: Exception) { Store.fail("Couldn't stop the run", e) }
                        }
                    })
                }
            }
        }
    }
}

private val STEP_WORDS = mapOf("pending" to "waiting", "running" to "running", "done" to "done", "failed" to "failed", "skipped" to "skipped")

/** One run: state, trigger, times, steps, cost, files, the reason when it stopped; taps open its session. */
@Composable
internal fun RunRow(r: ScheduleRun, zone: ZoneId, showName: Boolean, divider: Boolean, onOpenSession: (String) -> Unit, onStop: (() -> Unit)?) {
    val hair = Rc.hair
    Column(
        Modifier.fillMaxWidth().testTag("run-${r.id}")
            .then(if (r.sessionId != null) Modifier.clickable { onOpenSession(r.sessionId) } else Modifier)
            .drawBehind { if (divider) drawLine(hair, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .padding(horizontal = Rc.itemPadH, vertical = Rc.itemPadV),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(if (showName) r.scheduleName.ifBlank { "Schedule" } else triggerText(r.trigger), style = RcType.label13, maxLines = 1)
                val times = listOfNotNull(formatWhen(r.startedAt, zone), r.endedAt?.let { formatWhen(it, zone) }?.let { "ended $it" }).joinToString(" · ")
                Text(listOfNotNull(if (showName) triggerText(r.trigger) else null, times.ifBlank { null }).joinToString(" · "), style = RcType.small11_5, maxLines = 1)
            }
            RunStateChip(r.state, Modifier.testTag("run-state-${r.id}"))
            if (r.running && onStop != null) Chip("Stop", Modifier.testTag("stop-${r.id}"), icon = R.drawable.ic_stop, onClick = onStop)
        }
        if (r.steps.size > 1) Text(
            r.steps.mapIndexed { i, s -> "${i + 1} ${STEP_WORDS[s.state] ?: s.state}" }.joinToString(" · ", prefix = "Steps: "),
            style = RcType.small11_5.copy(color = Rc.soft), maxLines = 2,
        )
        val facts = listOfNotNull(
            r.filesChanged.takeIf { it > 0 }?.let { "$it file${if (it == 1) "" else "s"} changed" },
            r.costUsd?.let { "$" + String.format(Locale.ROOT, "%.2f", it) },
            if (r.sessionId != null) "Open session" else null,
        )
        if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = RcType.small11_5.copy(color = Rc.faint))
        r.message?.takeIf { it.isNotBlank() }?.let { if (r.state == "failed") plainText(it) else it }?.let {
            Text(it, style = RcType.small11_5.copy(color = if (r.state == "failed" || r.state == "needs_you") Rc.coral else Rc.soft), maxLines = 3, modifier = Modifier.testTag("run-message-${r.id}"))
        }
        if (r.state != "running" && r.steps.isNotEmpty()) r.steps.lastOrNull { !it.summary.isNullOrBlank() }?.summary?.let {
            Text(it, style = RcType.small11_5.copy(color = Rc.soft), maxLines = 2)
        }
    }
}
