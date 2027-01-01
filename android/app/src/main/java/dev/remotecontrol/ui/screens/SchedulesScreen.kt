package dev.remotecontrol.ui.screens

import dev.remotecontrol.net.reasonOf
import dev.remotecontrol.net.errorText
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import dev.remotecontrol.ui.components.SkeletonRows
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.CliInfo
import dev.remotecontrol.model.LatestReportReply
import dev.remotecontrol.model.MorningReport
import dev.remotecontrol.model.MorningReportReply
import dev.remotecontrol.model.Project
import dev.remotecontrol.model.ProjectsReply
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.model.RunReply
import dev.remotecontrol.model.RunsReply
import dev.remotecontrol.model.Schedule
import dev.remotecontrol.model.ScheduleReply
import dev.remotecontrol.model.ScheduleReport
import dev.remotecontrol.model.ScheduleRun
import dev.remotecontrol.model.SchedulesReply
import dev.remotecontrol.model.defaultTool
import dev.remotecontrol.state.ScheduleBodies
import dev.remotecontrol.state.Store
import dev.remotecontrol.state.formatWhen
import dev.remotecontrol.state.hm
import dev.remotecontrol.state.newSchedule
import dev.remotecontrol.state.parseHm
import dev.remotecontrol.state.ruleText
import dev.remotecontrol.state.runStateText
import dev.remotecontrol.state.withRun
import dev.remotecontrol.state.zoneLabel
import dev.remotecontrol.state.zoneOf
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.ErrorAction
import dev.remotecontrol.ui.components.ErrorState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.RcSwitch
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject

/** Everything the scheduler screens ask the computer (feature `schedules`). Tests pass a fake. */
interface SchedulesSource {
    /** Run changes as they happen (`schedule_run` events). */
    val runs: Flow<ScheduleRun>
    suspend fun list(): SchedulesReply
    suspend fun save(s: Schedule): Schedule
    suspend fun delete(scheduleId: String)
    suspend fun setEnabled(scheduleId: String, enabled: Boolean): Schedule
    suspend fun setPaused(paused: Boolean)
    suspend fun runNow(scheduleId: String): ScheduleRun
    suspend fun cancelRun(runId: String)
    suspend fun listRuns(scheduleId: String?): List<ScheduleRun>
    suspend fun setReport(enabled: Boolean, at: String): MorningReport
    suspend fun latestReport(): ScheduleReport?
    suspend fun projects(): List<Project>
}

/** [SchedulesSource] over raw requests: builds the documented bodies ([ScheduleBodies]) and decodes the replies. */
class RequestSchedules(
    override val runs: Flow<ScheduleRun>,
    private val request: suspend (type: String, body: JsonObject, timeoutMs: Long?) -> JsonObject,
) : SchedulesSource {
    private suspend fun <T> call(type: String, s: KSerializer<T>, body: JsonObject = JsonObject(emptyMap()), timeoutMs: Long? = null): T =
        RcJson.decodeFromJsonElement(s, request(type, body, timeoutMs))
    override suspend fun list() = call("listSchedules", SchedulesReply.serializer())
    override suspend fun save(s: Schedule) = call("saveSchedule", ScheduleReply.serializer(), ScheduleBodies.save(s)).schedule
    override suspend fun delete(scheduleId: String) { request("deleteSchedule", ScheduleBodies.byId(scheduleId), null) }
    override suspend fun setEnabled(scheduleId: String, enabled: Boolean) = call("setScheduleEnabled", ScheduleReply.serializer(), ScheduleBodies.enabled(scheduleId, enabled)).schedule
    override suspend fun setPaused(paused: Boolean) { request("setSchedulesPaused", ScheduleBodies.paused(paused), null) }
    /** Starting a session can take a while on a busy computer. */
    override suspend fun runNow(scheduleId: String) = call("runScheduleNow", RunReply.serializer(), ScheduleBodies.byId(scheduleId), timeoutMs = 60_000).run
    override suspend fun cancelRun(runId: String) { request("cancelRun", ScheduleBodies.cancelRun(runId), null) }
    override suspend fun listRuns(scheduleId: String?) = call("listRuns", RunsReply.serializer(), ScheduleBodies.listRuns(scheduleId)).runs
    override suspend fun setReport(enabled: Boolean, at: String) = call("setMorningReport", MorningReportReply.serializer(), ScheduleBodies.morningReport(enabled, at)).report
    override suspend fun latestReport() = call("getMorningReport", LatestReportReply.serializer()).report
    override suspend fun projects() = call("listProjects", ProjectsReply.serializer()).projects
}

val StoreSchedules: SchedulesSource by lazy { RequestSchedules(Store.scheduleRuns) { t, b, ms -> Store.request(t, b, ms) } }


/**
 * Sessions → Schedules: every schedule with its switch, rule, next run and last result; Pause all; Run now;
 * the morning report; and the runs. Shown only when the computer has [dev.remotecontrol.model.Feature.SCHEDULES].
 */
@Composable
fun SchedulesPane(
    clis: List<CliInfo>,
    onOpenSession: (String) -> Unit,
    source: SchedulesSource = StoreSchedules,
    reload: Int = 0,
    /** The computer has feature `webhooks`; [tunnelUrl] is its control tunnel (webhook addresses). */
    webhooks: Boolean = false,
    tunnelUrl: String? = null,
) {
    var data by remember { mutableStateOf<SchedulesReply?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Schedule?>(null) }
    /** Runs sheet: (scheduleId or null for all, title). */
    var runsOf by remember { mutableStateOf<Pair<String?, String>?>(null) }
    var reportOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(attempt, reload) {
        try { data = source.list(); error = null } catch (e: CancellationException) { throw e } catch (e: Exception) { if (data == null) error = reasonOf(e) else Store.fail("Couldn't refresh the schedules", e) }
    }
    LaunchedEffect(source) {
        source.runs.collect { r ->
            data = data?.let { d -> d.copy(schedules = d.schedules.withRun(r)) }
            // A finished time run moves the next run time: ask again quietly.
            if (!r.running) runCatching { source.list() }.onSuccess { data = it }
        }
    }
    fun retry() { error = null; data = null; attempt++ }
    fun replace(s: Schedule) {
        data = data?.let { d ->
            val i = d.schedules.indexOfFirst { it.id == s.id }
            val old = d.schedules.getOrNull(i)
            val merged = s.copy(lastRun = s.lastRun ?: old?.lastRun, ruleText = s.ruleText ?: old?.ruleText.takeIf { old?.rule == s.rule })
            d.copy(schedules = if (i >= 0) d.schedules.toMutableList().also { it[i] = merged } else d.schedules + merged)
        }
    }

    val d = data
    val zone = zoneOf(d?.timeZone)
    when {
        error != null -> ErrorState("Couldn't load schedules", error!!, Modifier.testTag("schedules-error"), icon = R.drawable.ic_clock, primary = ErrorAction("Try again", ::retry))
        d == null -> SkeletonRows(Modifier.padding(top = 6.dp).testTag("schedules-loading"))
        else -> LazyColumn(Modifier.fillMaxSize().testTag("schedules-list")) {
            if (d.schedules.isNotEmpty() || d.paused) item { Column {
                Group(Modifier.padding(top = 6.dp)) {
                    GroupItem(
                        "Pause all schedules", subtitle = if (d.paused) "Nothing starts until you turn this off" else "Times are in ${zoneLabel(d.timeZone)} (your computer)",
                        subtitleLines = 2,
                        trailing = {
                            Box(Modifier.testTag("pause-all")) {
                                RcSwitch(d.paused) { on ->
                                    data = d.copy(paused = on)
                                    scope.launch { try { source.setPaused(on) } catch (e: CancellationException) { throw e } catch (e: Exception) { data = data?.copy(paused = !on); Store.fail(if (on) "Couldn't pause the schedules" else "Couldn't resume the schedules", e) } }
                                }
                            }
                        },
                    )
                }
                if (d.schedules.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = Rc.gutter).padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RcButton("New schedule", modifier = Modifier.weight(1f).testTag("new-schedule"), icon = R.drawable.ic_plus) {
                        editing = newSchedule("", defaultTool(clis, null)?.id ?: clis.firstOrNull()?.id.orEmpty())
                    }
                    RcButton("All runs", ButtonKind.Ghost, Modifier.weight(1f).testTag("all-runs"), icon = R.drawable.ic_history) { runsOf = null to "All runs" }
                }
            } }
            if (d.schedules.isEmpty()) item {
                ErrorState(
                    "No schedules yet", "A schedule runs an agent prompt at set times or when something changes, like a new commit or failing tests. Each run shows up as a normal session.",
                    Modifier.testTag("schedules-empty"), icon = R.drawable.ic_clock,
                    primary = ErrorAction("New schedule") { editing = newSchedule("", defaultTool(clis, null)?.id ?: clis.firstOrNull()?.id.orEmpty()) },
                    secondary = ErrorAction("All runs") { runsOf = null to "All runs" },
                )
            } else {
                item { SectionTitle("Schedules") }
                itemsIndexed(d.schedules, key = { _, it -> it.id ?: it.name }) { i, s ->
                    ScheduleCard(
                        s, first = i == 0, paused = d.paused, nextText = formatWhen(s.nextRunAt, zone), tunnelUrl = tunnelUrl,
                        onToggle = { on ->
                            val id = s.id ?: return@ScheduleCard
                            replace(s.copy(enabled = on))
                            scope.launch {
                                try { replace(source.setEnabled(id, on)) } catch (e: CancellationException) { throw e } catch (e: Exception) { replace(s); Store.fail(if (on) "Couldn't turn the schedule on" else "Couldn't turn the schedule off", e) }
                            }
                        },
                        onRunNow = {
                            val id = s.id ?: return@ScheduleCard
                            scope.launch {
                                try { val r = source.runNow(id); data = data?.let { x -> x.copy(schedules = x.schedules.withRun(r)) } }
                                catch (e: CancellationException) { throw e } catch (e: Exception) { Store.fail("Couldn't start the run", e) }
                            }
                        },
                        onRuns = { runsOf = s.id to s.name },
                        onEdit = { editing = s },
                    )
                }
            }
            item { MorningReportCard(d.report, source, onChanged = { data = data?.copy(report = it) }, onView = { reportOpen = true }) }
            item { Spacer(Modifier.size(24.dp)) }
        }
    }

    editing?.let { s ->
        ScheduleEditSheet(
            initial = s, clis = clis, zone = zone, source = source,
            onDismiss = { editing = null },
            onSaved = { saved -> editing = null; replace(saved) },
            onDeleted = { id -> editing = null; data = data?.let { x -> x.copy(schedules = x.schedules.filterNot { it.id == id }) } },
            webhooks = webhooks, tunnelUrl = tunnelUrl, onChanged = { saved -> replace(saved) },
        )
    }
    runsOf?.let { (id, title) ->
        RunsSheet(title = title, scheduleId = id, zone = zone, source = source, onDismiss = { runsOf = null },
            onOpenSession = { sid -> runsOf = null; onOpenSession(sid) })
    }
    if (reportOpen) ReportSheet(zone = zone, source = source, onDismiss = { reportOpen = false }, onOpenSession = { sid -> reportOpen = false; onOpenSession(sid) })
}

/** Colours for a run state chip. */
internal fun runColors(state: String): Pair<Color, Color> = when (state) {
    "done" -> Rc.mint to Rc.mintWash
    "failed", "interrupted" -> Rc.coral to Rc.coralWash
    "needs_you" -> Rc.amber to Rc.amberWash
    "running" -> Rc.accentHi to Rc.accentWash
    else -> Rc.soft to Rc.raised2
}

@Composable
internal fun RunStateChip(state: String, modifier: Modifier = Modifier) {
    val (fg, bg) = runColors(state)
    Text(runStateText(state), style = RcType.tiny11.copy(color = fg),
        modifier = modifier.clip(RoundedCornerShape(999.dp)).background(bg).padding(horizontal = 8.dp, vertical = 3.dp))
}

@Composable
private fun ScheduleCard(s: Schedule, first: Boolean, paused: Boolean, nextText: String?, tunnelUrl: String?, onToggle: (Boolean) -> Unit, onRunNow: () -> Unit, onRuns: () -> Unit, onEdit: () -> Unit) {
    val id = s.id.orEmpty()
    Group(Modifier.padding(top = if (first) 0.dp else 10.dp).testTag("schedule-$id")) {
        Column(Modifier.padding(horizontal = Rc.itemPadH, vertical = Rc.itemPadV), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.name, style = RcType.label13.copy(color = if (s.enabled) Rc.text else Rc.soft), maxLines = 1)
                    Text(ruleText(s), style = RcType.small11_5, maxLines = 2)
                }
                Spacer(Modifier.width(10.dp))
                Box(Modifier.testTag("schedule-enabled-$id")) { RcSwitch(s.enabled, onToggle) }
            }
            val next = when {
                !s.enabled -> "Off"
                paused -> "Paused"
                nextText != null -> "Next: $nextText"
                else -> null
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                next?.let { Text(it, style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.testTag("schedule-next-$id")) }
                s.lastRun?.let { r -> Text("Last:", style = RcType.small11_5.copy(color = Rc.faint)); RunStateChip(r.state, Modifier.testTag("schedule-last-$id")) }
            }
            if (s.rule.kind == dev.remotecontrol.model.RuleKind.WEBHOOK) WebhookInfo(dev.remotecontrol.state.hookUrl(tunnelUrl, s.id), s.rule.secret, compact = true)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip("Run now", Modifier.testTag("run-now-$id"), onCard = true, icon = R.drawable.ic_play, onClick = onRunNow)
                Chip("Runs", Modifier.testTag("runs-$id"), onCard = true, icon = R.drawable.ic_history, onClick = onRuns)
                Chip("Edit", Modifier.testTag("edit-$id"), onCard = true, icon = R.drawable.ic_edit, onClick = onEdit)
            }
        }
    }
}

@Composable
private fun MorningReportCard(report: MorningReport, source: SchedulesSource, onChanged: (MorningReport) -> Unit, onView: () -> Unit) {
    var at by remember(report.at) { mutableStateOf(report.at) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun send(enabled: Boolean, time: String) {
        val before = report
        onChanged(MorningReport(enabled, time))
        scope.launch {
            try { onChanged(source.setReport(enabled, time)); problem = null }
            catch (e: CancellationException) { throw e } catch (e: Exception) { onChanged(before); problem = errorText("Couldn't save the report setting", e) }
        }
    }
    Column {
    SectionTitle("Morning report")
    Group(Modifier.testTag("morning-report")) {
        GroupItem("Send a morning report", subtitle = "One notification with last night's runs: results, files changed, cost and what is waiting", subtitleLines = 3,
            trailing = { Box(Modifier.testTag("report-enabled")) { RcSwitch(report.enabled) { send(it, report.at) } } })
        Row(Modifier.fillMaxWidth().padding(horizontal = Rc.itemPadH, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("At", style = RcType.body13)
            BasicTextField(at, { at = it.take(5); problem = null }, singleLine = true, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent),
                modifier = Modifier.width(72.dp).testTag("report-at").clip(RoundedCornerShape(10.dp)).background(Rc.sunken).padding(horizontal = 10.dp, vertical = 8.dp))
            val parsed = parseHm(at)
            if (at != report.at) Chip("Set", Modifier.testTag("report-set"), selected = true) {
                if (parsed == null) problem = "Use a time like 08:00." else send(report.enabled, hm(parsed.first, parsed.second))
            }
            Spacer(Modifier.weight(1f))
            Chip("View last report", Modifier.testTag("report-view"), onCard = true, onClick = onView)
        }
        problem?.let { Text(it, style = RcType.small11_5.copy(color = Rc.coral), modifier = Modifier.padding(horizontal = Rc.itemPadH).padding(bottom = 10.dp)) }
    }
    }
}

/** The latest morning report: its text and the runs in it. */
@Composable
private fun ReportSheet(zone: java.time.ZoneId, source: SchedulesSource, onDismiss: () -> Unit, onOpenSession: (String) -> Unit) {
    var loaded by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<ScheduleReport?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        try { report = source.latestReport(); error = null } catch (e: CancellationException) { throw e } catch (e: Exception) { error = reasonOf(e) }
        loaded = true
    }
    RcSheet(onDismiss = onDismiss, title = "Morning report") {
        val r = report
        when {
            error != null -> ErrorState("Couldn't load the report", error!!, icon = R.drawable.ic_clock, primary = ErrorAction("Try again") { error = null; loaded = false; attempt++ })
            !loaded -> Text("Loading…", style = RcType.body13.copy(color = Rc.soft))
            r == null -> EmptyState("No report yet. Turn on the morning report and the first one arrives at the chosen time.", Modifier.testTag("report-none"))
            else -> {
                Text(listOfNotNull(formatWhen(r.at, zone)).joinToString(), style = RcType.small11_5.copy(color = Rc.faint))
                Text(r.text, style = RcType.body13, modifier = Modifier.padding(vertical = 8.dp).testTag("report-text"))
                if (r.runs.isNotEmpty()) Group(Modifier.padding(horizontal = 0.dp)) {
                    r.runs.forEachIndexed { i, run -> RunRow(run, zone, showName = true, divider = i > 0, onOpenSession = onOpenSession, onStop = null) }
                }
            }
        }
    }
}
