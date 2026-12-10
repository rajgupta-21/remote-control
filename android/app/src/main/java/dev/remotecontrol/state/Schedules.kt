package dev.remotecontrol.state

import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.RuleKind
import dev.remotecontrol.model.Schedule
import dev.remotecontrol.model.ScheduleRule
import dev.remotecontrol.model.ScheduleRun
import dev.remotecontrol.model.toSaveJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

// Pure helpers for the scheduler screens (feature `schedules`): cron presets, request bodies, live run updates, words.

/** The time-rule presets the app offers; each builds exactly the cron string listed in docs/protocol.md. */
sealed interface CronPreset {
    data class EveryMinutes(val n: Int) : CronPreset
    data class Daily(val hour: Int, val minute: Int) : CronPreset
    data class Weekdays(val hour: Int, val minute: Int) : CronPreset
    /** [days]: 0 = Sunday … 6 = Saturday (cron numbering). */
    data class Weekly(val days: Set<Int>, val hour: Int, val minute: Int) : CronPreset
    data class Custom(val expr: String) : CronPreset
}

/** "*\/N * * * *", "M H * * *", "M H * * 1-5", "M H * * d,d" or the custom text as typed (trimmed). */
fun buildCron(p: CronPreset): String = when (p) {
    is CronPreset.EveryMinutes -> "*/${p.n} * * * *"
    is CronPreset.Daily -> "${p.minute} ${p.hour} * * *"
    is CronPreset.Weekdays -> "${p.minute} ${p.hour} * * 1-5"
    is CronPreset.Weekly -> "${p.minute} ${p.hour} * * ${p.days.sorted().joinToString(",")}"
    is CronPreset.Custom -> p.expr.trim().replace(Regex("\\s+"), " ")
}

/** Reads a saved cron string back into the preset that built it; anything else is [CronPreset.Custom]. */
fun parseCron(cron: String): CronPreset {
    val p = cron.trim().split(Regex("\\s+"))
    if (p.size != 5) return CronPreset.Custom(cron)
    val (mi, h, dom, mo, dw) = p
    Regex("^\\*/(\\d+)$").find(mi)?.let { m ->
        if (h == "*" && dom == "*" && mo == "*" && dw == "*") return CronPreset.EveryMinutes(m.groupValues[1].toInt())
    }
    val minute = mi.toIntOrNull(); val hour = h.toIntOrNull()
    if (minute == null || hour == null || minute !in 0..59 || hour !in 0..23 || dom != "*" || mo != "*") return CronPreset.Custom(cron)
    return when {
        dw == "*" -> CronPreset.Daily(hour, minute)
        dw == "1-5" -> CronPreset.Weekdays(hour, minute)
        Regex("^[0-7](,[0-7])*$").matches(dw) -> CronPreset.Weekly(dw.split(",").map { it.toInt() % 7 }.toSet(), hour, minute)
        else -> CronPreset.Custom(cron)
    }
}

/** "HH:MM" → (hour, minute), or null when it isn't a real time. */
fun parseHm(s: String): Pair<Int, Int>? {
    val m = Regex("^(\\d{1,2}):(\\d{2})$").find(s.trim()) ?: return null
    val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
    return if (h in 0..23 && mi in 0..59) h to mi else null
}
fun hm(hour: Int, minute: Int) = "%02d:%02d".format(Locale.ROOT, hour, minute)

/** Ask-before "nothing" is allowed only in a worktree (daemon rule), so choosing it turns the worktree on and keeps it on. */
fun worktreeFor(ask: AskBefore, worktree: Boolean): Boolean = worktree || ask == AskBefore.nothing

const val NOTHING_NEEDS_WORKTREE = "With “Ask before: nothing” the agent acts without asking, so a scheduled run always uses its own worktree. " +
    "It can't change your main checkout; you merge or delete its branch afterwards."

/** What the edit sheet checks before saving (the daemon checks again and its message is shown too). */
fun scheduleProblem(s: Schedule): String? = when {
    s.name.isBlank() -> "Give the schedule a name."
    s.cwd.isBlank() -> "Choose a project."
    s.cli.isBlank() -> "Choose an agent."
    s.steps.isEmpty() || s.steps.any { it.prompt.isBlank() } -> "Every step needs a prompt."
    s.askBefore == AskBefore.nothing && !s.worktree -> "“Ask before: nothing” needs a worktree."
    s.rule.kind == RuleKind.TIME && s.rule.cron.isNullOrBlank() -> "Choose when it runs."
    s.rule.kind == RuleKind.COMMIT && s.rule.branch.isNullOrBlank() -> "Enter the branch to watch."
    s.rule.kind == RuleKind.FILES && s.rule.paths.isNullOrEmpty() -> "Add at least one file or folder to watch."
    s.rule.kind == RuleKind.TEST_FAIL && s.rule.command.isNullOrBlank() -> "Enter the test command."
    s.rule.kind == RuleKind.TEST_FAIL && (s.rule.everyMinutes ?: 0) < 5 -> "Check the tests every 5 minutes or more."
    else -> null
}

/** Request bodies. Fields are never named `id` (that is the envelope's request id). */
object ScheduleBodies {
    fun save(s: Schedule): JsonObject = buildJsonObject { put("schedule", s.toSaveJson()) }
    fun byId(scheduleId: String): JsonObject = buildJsonObject { put("scheduleId", scheduleId) }
    fun enabled(scheduleId: String, enabled: Boolean): JsonObject = buildJsonObject { put("scheduleId", scheduleId); put("enabled", enabled) }
    fun paused(paused: Boolean): JsonObject = buildJsonObject { put("paused", paused) }
    fun cancelRun(runId: String): JsonObject = buildJsonObject { put("runId", runId) }
    fun listRuns(scheduleId: String?, limit: Int? = null): JsonObject = buildJsonObject {
        scheduleId?.let { put("scheduleId", it) }
        limit?.let { put("limit", it) }
    }
    fun morningReport(enabled: Boolean, at: String): JsonObject = buildJsonObject { put("enabled", enabled); put("at", at) }
}

/** Adds or replaces [run] (by id) in a newest-first list; [scheduleId] non-null = this list is one schedule's runs only. */
fun List<ScheduleRun>.withRun(run: ScheduleRun, scheduleId: String? = null): List<ScheduleRun> {
    if (scheduleId != null && run.scheduleId != scheduleId) return this
    val i = indexOfFirst { it.id == run.id }
    return if (i >= 0) toMutableList().also { it[i] = run } else (listOf(run) + this).sortedByDescending { it.startedAt }
}

/** A run changed: its schedule shows it as the last run (when it is the newest one). */
fun List<Schedule>.withRun(run: ScheduleRun): List<Schedule> = map { s ->
    if (s.id != run.scheduleId) s
    else if (s.lastRun == null || s.lastRun.id == run.id || run.startedAt >= s.lastRun.startedAt) s.copy(lastRun = run) else s
}

/** Plain words for a run state. */
fun runStateText(state: String): String = when (state) {
    "running" -> "Running"
    "done" -> "Done"
    "failed" -> "Failed"
    "cancelled" -> "Stopped"
    "needs_you" -> "Needs you"
    "interrupted" -> "Interrupted"
    "skipped" -> "Skipped"
    else -> state.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

fun triggerText(trigger: String): String = when (trigger) {
    "time" -> "On time"
    "manual" -> "Run now"
    "commit" -> "New commit"
    "files" -> "Files changed"
    "testFail" -> "Tests failing"
    "missed" -> "Missed run"
    "webhook" -> "Webhook"
    else -> trigger
}

/** The rule in words: the daemon's [Schedule.ruleText] for time rules, else built here. */
fun ruleText(s: Schedule): String = when (s.rule.kind) {
    RuleKind.TIME -> s.ruleText ?: describeCron(s.rule.cron.orEmpty())
    RuleKind.COMMIT -> "New commit on ${s.rule.branch.orEmpty()}" + if (s.rule.remote == true) " (and on the remote)" else ""
    RuleKind.FILES -> s.rule.paths.orEmpty().let { p -> "When ${p.firstOrNull() ?: "files"}${if (p.size > 1) " and ${p.size - 1} more" else ""} change" }
    RuleKind.TEST_FAIL -> "When ${s.rule.command.orEmpty()} fails (checked every ${s.rule.everyMinutes ?: 15} min)"
    RuleKind.WEBHOOK -> "When its webhook is called"
    else -> s.rule.kind
}

private val DAY_NAMES = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

/** Same words as the daemon's describeCron, for a rule the daemon hasn't described (old reply, unsaved draft). */
fun describeCron(cron: String): String = when (val p = parseCron(cron)) {
    is CronPreset.EveryMinutes -> "Every ${p.n} minutes"
    is CronPreset.Daily -> "Every day at ${hm(p.hour, p.minute)}"
    is CronPreset.Weekdays -> "Weekdays at ${hm(p.hour, p.minute)}"
    is CronPreset.Weekly -> "${p.days.sorted().joinToString(", ") { DAY_NAMES[it] }} at ${hm(p.hour, p.minute)}"
    is CronPreset.Custom -> "Custom: ${p.expr}"
}

/** A zone id from the daemon, or the phone's own when it is missing or unknown. */
fun zoneOf(timeZone: String?): ZoneId = timeZone?.takeIf { it.isNotBlank() }?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()

/** "Today 09:00", "Tomorrow 09:00", "Mon 8 Dec 09:00" — in the computer's [zone]. Null when [iso] can't be read. */
fun formatWhen(iso: String?, zone: ZoneId, now: Instant = Instant.now()): String? {
    val t = iso?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
    val at = ZonedDateTime.ofInstant(t, zone)
    val today = ZonedDateTime.ofInstant(now, zone).toLocalDate()
    val days = ChronoUnit.DAYS.between(today, at.toLocalDate())
    val time = at.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT))
    return when (days) {
        0L -> "Today $time"
        1L -> "Tomorrow $time"
        -1L -> "Yesterday $time"
        else -> at.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)) + " $time"
    }
}

/** Short zone label for the screen ("Europe/London"). */
fun zoneLabel(timeZone: String?): String = zoneOf(timeZone).id

/** A new schedule's defaults: risky ask-before, no worktree, weekdays at 09:00, 30 min, skip missed runs. */
fun newSchedule(cwd: String, cli: String): Schedule = Schedule(
    cwd = cwd, cli = cli, steps = listOf(dev.remotecontrol.model.ScheduleStep()),
    rule = ScheduleRule(RuleKind.TIME, cron = buildCron(CronPreset.Weekdays(9, 0))),
)

// ---- webhook rule (feature `webhooks`) ----

/** The address a webhook posts to: `<control tunnel>/hook/<scheduleId>`. Null until the tunnel has an address and the schedule is saved. */
fun hookUrl(tunnelUrl: String?, scheduleId: String?): String? {
    val base = tunnelUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return null
    val id = scheduleId?.takeIf { it.isNotBlank() } ?: return null
    return "$base/hook/$id"
}

/** A webhook rule to save. [secret] is the one the daemon made; sending it back unchanged keeps it (no accidental new secret). */
fun webhookRule(secret: String?): ScheduleRule = ScheduleRule(RuleKind.WEBHOOK, secret = secret?.takeIf { it.isNotBlank() })

/** Asks the daemon for a new secret; the old one stops working. */
fun rotatedWebhookRule(): ScheduleRule = ScheduleRule(RuleKind.WEBHOOK, rotate = true)

const val WEBHOOK_HELP = "Send a POST request to this address. Add the header X-RC-Signature: sha256=<signature>, where the signature is " +
    "the HMAC-SHA256 of the exact request body made with the secret, written as hex. Requests without a correct signature are refused. " +
    "The body reaches the agent as data, not as instructions."
