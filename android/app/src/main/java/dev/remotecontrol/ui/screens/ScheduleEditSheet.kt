package dev.remotecontrol.ui.screens

import dev.remotecontrol.net.errorText
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.remotecontrol.R
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.CliInfo
import dev.remotecontrol.model.Project
import dev.remotecontrol.model.RuleKind
import dev.remotecontrol.model.Schedule
import dev.remotecontrol.model.ScheduleBudget
import dev.remotecontrol.model.ScheduleRule
import dev.remotecontrol.model.ScheduleStep
import dev.remotecontrol.model.installedTools
import dev.remotecontrol.state.CronPreset
import dev.remotecontrol.state.NOTHING_NEEDS_WORKTREE
import dev.remotecontrol.state.buildCron
import dev.remotecontrol.state.describeCron
import dev.remotecontrol.state.hm
import dev.remotecontrol.state.parseCron
import dev.remotecontrol.state.parseHm
import dev.remotecontrol.state.hookUrl
import dev.remotecontrol.state.rotatedWebhookRule
import dev.remotecontrol.state.webhookRule
import dev.remotecontrol.state.scheduleProblem
import dev.remotecontrol.state.worktreeFor
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.Field
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.RcSwitch
import dev.remotecontrol.ui.components.Segmented
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import java.time.ZoneId

private val ASK_OPTIONS = listOf(AskBefore.everything to "Everything", AskBefore.risky to "Risky actions", AskBefore.nothing to "Nothing")

/** The rule choices of the edit sheet, in the order shown. */
internal enum class RuleChoice(val label: String) {
    Every("Every N minutes"), Daily("Daily"), Weekdays("Weekdays"), Weekly("Weekly"), Custom("Custom cron"),
    Commit("New commit"), Files("Files changed"), TestFail("Tests fail"),
    /** Only on computers with feature `webhooks`. */
    Webhook("Webhook"),
}

private val DAYS = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

/** A text field in the app's style. */
@Composable
private fun Input(
    value: String, onChange: (String) -> Unit, tag: String, hint: String = "", modifier: Modifier = Modifier,
    singleLine: Boolean = true, minLines: Int = 1, number: Boolean = false, mono: Boolean = false,
) {
    val style: TextStyle = if (mono) RcType.mono11 else RcType.body13
    BasicTextField(
        value, onChange, singleLine = singleLine, minLines = minLines, maxLines = if (singleLine) 1 else 8, textStyle = style, cursorBrush = SolidColor(Rc.accent),
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
        modifier = modifier.fillMaxWidth().testTag(tag).clip(RoundedCornerShape(12.dp)).background(Rc.sunken).padding(horizontal = 12.dp, vertical = 10.dp),
        decorationBox = { inner -> if (value.isEmpty() && hint.isNotEmpty()) Text(hint, style = style.copy(color = Rc.faint)); inner() },
    )
}

@Composable
private fun Label(text: String, modifier: Modifier = Modifier) = Text(text, style = RcType.small11_5, modifier = modifier.padding(bottom = 6.dp))

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, tag: String, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().testTag(tag).toggleable(checked, enabled = enabled) { onChange(it) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = RcType.body13.copy(color = if (enabled) Rc.text else Rc.soft))
            subtitle?.let { Text(it, style = RcType.small11_5) }
        }
        RcSwitch(checked) { if (enabled) onChange(it) }
    }
}

/** A step being edited (prompt text plus its two switches). */
private data class StepDraft(val prompt: String, val continueOnFailure: Boolean, val passSummary: Boolean)

/**
 * Create or edit a schedule: name, project, agent, steps, ask-before (Nothing forces a worktree, like the daemon),
 * the rule (time presets, custom cron, or an event), budget, missed runs and approval wait. The daemon's
 * `bad_request` message shows inline. Delete asks again, naming the schedule.
 * [webhooks]: the computer has feature `webhooks` (offers the Webhook rule); [tunnelUrl] builds the hook address.
 * [onChanged]: saved without closing (a new webhook secret).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScheduleEditSheet(
    initial: Schedule,
    clis: List<CliInfo>,
    zone: ZoneId,
    source: SchedulesSource,
    onDismiss: () -> Unit,
    onSaved: (Schedule) -> Unit,
    onDeleted: (String) -> Unit,
    webhooks: Boolean = false,
    tunnelUrl: String? = null,
    onChanged: (Schedule) -> Unit = {},
) {
    val isNew = initial.id == null
    var name by remember { mutableStateOf(initial.name) }
    var cwd by remember { mutableStateOf(initial.cwd) }
    var cli by remember { mutableStateOf(initial.cli) }
    var projects by remember { mutableStateOf<List<Project>>(emptyList()) }
    var browsing by remember { mutableStateOf(false) }
    val steps = remember { mutableStateListOf<StepDraft>().apply { addAll(initial.steps.ifEmpty { listOf(ScheduleStep()) }.map { StepDraft(it.prompt, it.continueOnFailure, it.passSummary) }) } }
    var ask by remember { mutableStateOf(initial.askBefore) }
    var worktree by remember { mutableStateOf(worktreeFor(initial.askBefore, initial.worktree)) }

    // Rule fields; all kept, so switching back and forth keeps what was typed.
    val preset = if (initial.rule.kind == RuleKind.TIME) parseCron(initial.rule.cron.orEmpty()) else null
    var choice by remember {
        mutableStateOf(when (initial.rule.kind) {
            RuleKind.COMMIT -> RuleChoice.Commit
            RuleKind.FILES -> RuleChoice.Files
            RuleKind.TEST_FAIL -> RuleChoice.TestFail
            RuleKind.WEBHOOK -> RuleChoice.Webhook
            else -> when (preset) {
                is CronPreset.EveryMinutes -> RuleChoice.Every
                is CronPreset.Daily -> RuleChoice.Daily
                is CronPreset.Weekdays -> RuleChoice.Weekdays
                is CronPreset.Weekly -> RuleChoice.Weekly
                else -> RuleChoice.Custom
            }
        })
    }
    var everyN by remember { mutableStateOf(((preset as? CronPreset.EveryMinutes)?.n ?: 30).toString()) }
    var time by remember {
        mutableStateOf(when (preset) {
            is CronPreset.Daily -> hm(preset.hour, preset.minute)
            is CronPreset.Weekdays -> hm(preset.hour, preset.minute)
            is CronPreset.Weekly -> hm(preset.hour, preset.minute)
            else -> "09:00"
        })
    }
    var days by remember { mutableStateOf((preset as? CronPreset.Weekly)?.days ?: setOf(1)) }
    var cron by remember { mutableStateOf(if (preset is CronPreset.Custom) preset.expr else initial.rule.cron.orEmpty()) }
    var branch by remember { mutableStateOf(initial.rule.branch ?: "main") }
    var remote by remember { mutableStateOf(initial.rule.remote ?: false) }
    var paths by remember { mutableStateOf(initial.rule.paths.orEmpty().joinToString("\n")) }
    var command by remember { mutableStateOf(initial.rule.command.orEmpty()) }
    var testEvery by remember { mutableStateOf((initial.rule.everyMinutes ?: 15).toString()) }
    /** The daemon-made webhook secret; sent back unchanged on every save so editing other fields never rotates it. */
    var secret by remember { mutableStateOf(initial.rule.secret.takeIf { initial.rule.kind == RuleKind.WEBHOOK }) }
    var confirmRotate by remember { mutableStateOf(false) }

    var maxMinutes by remember { mutableStateOf(initial.budget.maxMinutes.toString()) }
    var costRun by remember { mutableStateOf(initial.budget.maxCostUsd?.toString().orEmpty()) }
    var costDay by remember { mutableStateOf(initial.budget.maxCostUsdPerDay?.toString().orEmpty()) }
    var missed by remember { mutableStateOf(initial.missed) }
    var approvalWait by remember { mutableStateOf(initial.approvalTimeoutMin.toString()) }

    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { runCatching { source.projects() }.onSuccess { projects = it } }

    /** The rule from the fields, or a plain problem. */
    fun rule(): Result<ScheduleRule> = runCatching {
        fun at(): Pair<Int, Int> = parseHm(time) ?: error("Use a time like 09:00.")
        when (choice) {
            RuleChoice.Every -> {
                val n = everyN.trim().toIntOrNull()?.takeIf { it in 1..59 } ?: error("Every 1 to 59 minutes. For hours, use Daily or Custom cron.")
                ScheduleRule(RuleKind.TIME, cron = buildCron(CronPreset.EveryMinutes(n)))
            }
            RuleChoice.Daily -> at().let { (h, m) -> ScheduleRule(RuleKind.TIME, cron = buildCron(CronPreset.Daily(h, m))) }
            RuleChoice.Weekdays -> at().let { (h, m) -> ScheduleRule(RuleKind.TIME, cron = buildCron(CronPreset.Weekdays(h, m))) }
            RuleChoice.Weekly -> {
                if (days.isEmpty()) error("Pick at least one day.")
                at().let { (h, m) -> ScheduleRule(RuleKind.TIME, cron = buildCron(CronPreset.Weekly(days, h, m))) }
            }
            RuleChoice.Custom -> buildCron(CronPreset.Custom(cron)).let { c ->
                if (c.split(" ").size != 5) error("A cron rule has 5 parts: minute hour day month weekday.")
                ScheduleRule(RuleKind.TIME, cron = c)
            }
            RuleChoice.Commit -> ScheduleRule(RuleKind.COMMIT, branch = branch.trim(), remote = remote)
            RuleChoice.Files -> ScheduleRule(RuleKind.FILES, paths = paths.lines().map { it.trim() }.filter { it.isNotEmpty() })
            RuleChoice.TestFail -> ScheduleRule(RuleKind.TEST_FAIL, command = command.trim(),
                everyMinutes = testEvery.trim().toIntOrNull()?.takeIf { it >= 5 } ?: error("Check the tests every 5 minutes or more."))
            RuleChoice.Webhook -> webhookRule(secret)
        }
    }

    fun build(): Result<Schedule> = runCatching {
        val r = rule().getOrThrow()
        val mins = maxMinutes.trim().toIntOrNull()?.takeIf { it in 1..480 } ?: error("Time limit: 1 to 480 minutes.")
        fun cost(v: String, what: String): Double? = v.trim().takeIf { it.isNotEmpty() }?.let { it.toDoubleOrNull()?.takeIf { d -> d > 0 } ?: error("$what: a number like 2.50, or leave it empty.") }
        val wait = approvalWait.trim().toIntOrNull()?.takeIf { it in 1..240 } ?: error("Approval wait: 1 to 240 minutes.")
        val s = initial.copy(
            name = name.trim(), cwd = cwd, cli = cli,
            steps = steps.map { ScheduleStep(it.prompt.trim(), it.continueOnFailure, it.passSummary) },
            askBefore = ask, worktree = worktreeFor(ask, worktree), rule = r,
            budget = ScheduleBudget(mins, cost(costRun, "Cost per run"), cost(costDay, "Cost per day")),
            missed = missed, approvalTimeoutMin = wait,
        )
        scheduleProblem(s)?.let { error(it) }
        s
    }

    fun save() {
        val s = build().getOrElse { problem = it.message; return }
        problem = null; busy = true
        scope.launch {
            try { onSaved(source.save(s)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { problem = errorText("Couldn't save the schedule", e) }
            finally { busy = false }
        }
    }

    /** Saves the current fields with a rotate request; the sheet stays open and shows the new secret. */
    fun rotate() {
        val s = build().getOrElse { confirmRotate = false; problem = it.message; return }.copy(rule = rotatedWebhookRule())
        busy = true
        scope.launch {
            try { val saved = source.save(s); secret = saved.rule.secret; confirmRotate = false; problem = null; onChanged(saved) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { confirmRotate = false; problem = errorText("Couldn't make a new secret", e) }
            finally { busy = false }
        }
    }

    if (confirmRotate) RcSheet(onDismiss = { confirmRotate = false }, title = "New secret for “${initial.name}”?", actions = {
        RcButton("Keep current secret", ButtonKind.Ghost, Modifier.weight(1f)) { confirmRotate = false }
        RcButton("Make new secret", ButtonKind.Danger, Modifier.weight(1f).testTag("confirm-rotate"), enabled = !busy) { rotate() }
    }) {
        Text("The current secret stops working right away. Anything that calls this webhook (CI, GitHub, a script) needs the new secret before it can start a run again.",
            style = RcType.body13.copy(color = Rc.soft))
    }
    if (browsing) Dialog(onDismissRequest = { browsing = false }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        FolderPicker(onPick = { cwd = it; browsing = false }, onBack = { browsing = false })
    }
    if (confirmDelete) RcSheet(onDismiss = { confirmDelete = false }, title = "Delete “${initial.name}”?", actions = {
        RcButton("Keep it", ButtonKind.Ghost, Modifier.weight(1f)) { confirmDelete = false }
        RcButton("Delete “${initial.name}”", ButtonKind.Danger, Modifier.weight(1f).testTag("confirm-delete"), enabled = !busy) {
            val id = initial.id ?: return@RcButton
            busy = true
            scope.launch {
                try { source.delete(id); confirmDelete = false; onDeleted(id) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { confirmDelete = false; problem = errorText("Couldn't delete the schedule", e) }
                finally { busy = false }
            }
        }
    }) {
        Text("It stops running. Its past runs and their sessions are kept.", style = RcType.body13.copy(color = Rc.soft))
    }

    RcSheet(
        onDismiss = onDismiss, title = if (isNew) "New schedule" else "Edit schedule",
        actions = {
            // The problem sits above the buttons, so it shows wherever the form is scrolled to.
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                problem?.let {
                    Text(it, style = RcType.body13.copy(color = Rc.coral), maxLines = 4,
                        modifier = Modifier.fillMaxWidth().testTag("schedule-error").clip(RoundedCornerShape(10.dp)).background(Rc.coralWash).padding(horizontal = 12.dp, vertical = 9.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!isNew) RcButton("Delete", ButtonKind.Ghost, Modifier.weight(1f).testTag("delete-schedule")) { confirmDelete = true }
                    RcButton(if (isNew) "Create schedule" else "Save schedule", modifier = Modifier.weight(if (isNew) 1f else 2f).testTag("save-schedule"), enabled = !busy) { save() }
                }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column {
                Label("Name")
                Input(name, { name = it.replace('\n', ' ') }, "schedule-name", "e.g. Nightly test fixes")
            }
            Column {
                Label("Project")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (cwd.isNotEmpty()) Chip(File(cwd).name, icon = R.drawable.ic_folder, selected = true) {}
                    projects.filter { it.path != cwd }.take(5).forEach { p -> Chip(p.name, Modifier.testTag("project-${p.name}")) { cwd = p.path } }
                    Chip(if (cwd.isEmpty()) "Choose a folder" else "Browse", icon = R.drawable.ic_search) { browsing = true }
                }
            }
            Column {
                Label("Agent")
                val tools = installedTools(clis)
                when {
                    tools.isEmpty() -> Field("No coding tools found on your computer", placeholder = true, trailingDown = false)
                    tools.size == 1 -> Field(tools[0].name, trailingDown = false)
                    else -> Segmented(tools.map { it.name }, tools.indexOfFirst { it.id == cli }.coerceAtLeast(0)) { cli = tools[it].id }
                }
                if (cli.isBlank() && tools.isNotEmpty()) LaunchedEffect(Unit) { cli = tools[0].id }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Label("Steps (run in order, in one session)", Modifier.padding(bottom = 0.dp))
                steps.forEachIndexed { i, st ->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Rc.raised).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Step ${i + 1}", style = RcType.label13, modifier = Modifier.weight(1f))
                            if (i > 0) IconBtn(R.drawable.ic_up, "Move step ${i + 1} up", { steps.add(i - 1, steps.removeAt(i)) })
                            if (i < steps.size - 1) IconBtn(R.drawable.ic_down, "Move step ${i + 1} down", { steps.add(i + 1, steps.removeAt(i)) })
                            if (steps.size > 1) IconBtn(R.drawable.ic_trash, "Remove step ${i + 1}", { steps.removeAt(i) })
                        }
                        Input(st.prompt, { steps[i] = st.copy(prompt = it.take(8000)) }, "step-prompt-$i", "What the agent should do…", singleLine = false, minLines = 2)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Chip("Continue on failure", Modifier.testTag("step-continue-$i"), selected = st.continueOnFailure) { steps[i] = st.copy(continueOnFailure = !st.continueOnFailure) }
                            // passSummary lives on the receiving step: "pass this result on" sets it on the next one.
                            steps.getOrNull(i + 1)?.let { next ->
                                Chip("Pass result to step ${i + 2}", Modifier.testTag("step-pass-$i"), selected = next.passSummary) { steps[i + 1] = next.copy(passSummary = !next.passSummary) }
                            }
                        }
                    }
                }
                if (steps.size < 10) Chip("Add step", Modifier.testTag("add-step"), icon = R.drawable.ic_plus) { steps.add(StepDraft("", false, false)) }
            }

            Column {
                Label("Ask before")
                Segmented(ASK_OPTIONS.map { it.second }, ASK_OPTIONS.indexOfFirst { it.first == ask }.coerceAtLeast(0), Modifier.testTag("ask-before")) {
                    ask = ASK_OPTIONS[it].first
                    worktree = worktreeFor(ask, worktree)
                }
                if (ask == AskBefore.nothing) Text(NOTHING_NEEDS_WORKTREE, style = RcType.small11_5.copy(color = Rc.text),
                    modifier = Modifier.padding(top = 8.dp).fillMaxWidth().testTag("ask-nothing-warning").clip(RoundedCornerShape(10.dp)).background(Rc.amberWash).padding(horizontal = 12.dp, vertical = 9.dp))
            }
            SwitchRow(
                "Separate worktree", if (ask == AskBefore.nothing) "Always on with “Ask before: nothing”" else "Each run works on its own branch; merge or delete it later",
                worktree, "schedule-worktree", enabled = ask != AskBefore.nothing,
            ) { worktree = worktreeFor(ask, it) }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label("When it runs", Modifier.padding(bottom = 0.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RuleChoice.entries.filter { it != RuleChoice.Webhook || webhooks || initial.rule.kind == RuleKind.WEBHOOK }.forEach { c -> Chip(c.label, Modifier.testTag("rule-${c.name}"), selected = c == choice) { choice = c; problem = null } }
                }
                when (choice) {
                    RuleChoice.Every -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Every", style = RcType.body13)
                        Input(everyN, { everyN = it.filter(Char::isDigit).take(2) }, "rule-minutes", modifier = Modifier.width(72.dp), number = true)
                        Text("minutes", style = RcType.body13)
                    }
                    RuleChoice.Daily, RuleChoice.Weekdays, RuleChoice.Weekly -> {
                        if (choice == RuleChoice.Weekly) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            DAYS.forEachIndexed { d, label -> Chip(label, Modifier.testTag("day-$d"), selected = d in days) { days = if (d in days) days - d else days + d } }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("At", style = RcType.body13)
                            Input(time, { time = it.take(5) }, "rule-time", "09:00", modifier = Modifier.width(88.dp))
                            Text("(HH:MM, 24-hour)", style = RcType.small11_5)
                        }
                    }
                    RuleChoice.Custom -> {
                        Input(cron, { cron = it }, "rule-cron", "0 9 * * 1-5", mono = true)
                        Text("Five parts: minute hour day-of-month month weekday (0 = Sunday).", style = RcType.small11_5)
                    }
                    RuleChoice.Commit -> {
                        Input(branch, { branch = it.trim() }, "rule-branch", "main", mono = true)
                        SwitchRow("Also watch the remote branch", "Runs when someone pushes, not only for local commits", remote, "rule-remote") { remote = it }
                    }
                    RuleChoice.Files -> {
                        Input(paths, { paths = it }, "rule-paths", "src/\npackage.json", singleLine = false, minLines = 2, mono = true)
                        Text("One file or folder per line, inside the project. Up to 20.", style = RcType.small11_5)
                    }
                    RuleChoice.TestFail -> {
                        Input(command, { command = it }, "rule-command", "npm test", mono = true)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Check every", style = RcType.body13)
                            Input(testEvery, { testEvery = it.filter(Char::isDigit).take(4) }, "rule-test-every", modifier = Modifier.width(72.dp), number = true)
                            Text("minutes (5 or more)", style = RcType.small11_5)
                        }
                    }
                    RuleChoice.Webhook -> {
                        Text("Runs when CI, GitHub or a script calls this schedule's address with a signed request.", style = RcType.small11_5)
                        // Shown only once the daemon has made a secret (after the first save as a webhook).
                        WebhookInfo(hookUrl(tunnelUrl, initial.id).takeIf { secret != null }, secret?.takeIf { !isNew }, compact = false,
                            onNewSecret = { confirmRotate = true })
                    }
                }
                rule().getOrNull()?.cron?.let { c -> Text("${describeCron(c)} · ${zone.id} time", style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.testTag("rule-preview")) }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label("Limits", Modifier.padding(bottom = 0.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Stop a run after", style = RcType.body13)
                    Input(maxMinutes, { maxMinutes = it.filter(Char::isDigit).take(3) }, "budget-minutes", modifier = Modifier.width(72.dp), number = true)
                    Text("minutes", style = RcType.body13)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) { Label("Max cost per run ($)"); Input(costRun, { costRun = it.trim() }, "budget-cost-run", "optional", number = true) }
                    Column(Modifier.weight(1f)) { Label("Max cost per day ($)"); Input(costDay, { costDay = it.trim() }, "budget-cost-day", "optional", number = true) }
                }
                Text("Cost limits work when the agent reports its cost.", style = RcType.small11_5)
            }
            Column {
                Label("If the computer was asleep at run time")
                Segmented(listOf("Skip it", "Run once when back"), if (missed == "run_once") 1 else 0) { missed = if (it == 1) "run_once" else "skip" }
            }
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Stop if an approval waits", style = RcType.body13)
                    Input(approvalWait, { approvalWait = it.filter(Char::isDigit).take(3) }, "approval-wait", modifier = Modifier.width(72.dp), number = true)
                    Text("min", style = RcType.body13)
                }
                Text("The run is marked “needs you” and you get a notification. It never waits forever.", style = RcType.small11_5, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}
