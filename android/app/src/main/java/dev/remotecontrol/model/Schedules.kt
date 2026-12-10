package dev.remotecontrol.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

// Scheduler wire types (feature `schedules`). Mirrors docs/protocol.md "Scheduler" — change that first.

/** One prompt of a schedule's chain. [passSummary]: start this prompt with the previous step's last reply. */
@Serializable data class ScheduleStep(val prompt: String = "", val continueOnFailure: Boolean = false, val passSummary: Boolean = false)

/**
 * When a schedule runs. One flat shape for all kinds (the daemon reads only the fields of [kind]):
 * time → [cron]; commit → [branch] + [remote]; files → [paths]; testFail → [command] + [everyMinutes];
 * webhook → [secret] (64 hex, made by the daemon; sent back unchanged so an edit keeps it) or [rotate] = true for a new one.
 */
@Serializable data class ScheduleRule(
    val kind: String = RuleKind.TIME,
    val cron: String? = null,
    val branch: String? = null,
    val remote: Boolean? = null,
    val paths: List<String>? = null,
    val command: String? = null,
    val everyMinutes: Int? = null,
    val secret: String? = null,
    val rotate: Boolean? = null,
)

object RuleKind {
    const val TIME = "time"
    const val COMMIT = "commit"
    const val FILES = "files"
    const val TEST_FAIL = "testFail"
    /** Feature `webhooks`: started by a signed POST to `<tunnel>/hook/<scheduleId>`. */
    const val WEBHOOK = "webhook"
}

/** Per-run time limit, optional cost limits per run and per day (USD). */
@Serializable data class ScheduleBudget(val maxMinutes: Int = 30, val maxCostUsd: Double? = null, val maxCostUsdPerDay: Double? = null)

/** One step of a run: pending · running · done · failed · skipped, with the agent's last words when it has them. */
@Serializable data class RunStepState(val state: String = "pending", val summary: String? = null)

/**
 * One run of a schedule. [state]: running · done · failed · cancelled · needs_you · interrupted · skipped.
 * [trigger]: time · manual · commit · files · testFail · missed · webhook. [step] is 0-based.
 */
@Serializable data class ScheduleRun(
    val id: String,
    val scheduleId: String = "",
    val scheduleName: String = "",
    val trigger: String = "",
    val startedAt: String = "",
    val endedAt: String? = null,
    val state: String = "running",
    val sessionId: String? = null,
    val step: Int = 0,
    val steps: List<RunStepState> = emptyList(),
    val costUsd: Double? = null,
    val filesChanged: Int = 0,
    val message: String? = null,
) {
    val running: Boolean get() = state == "running"
}

/** A schedule. [id] null = not saved yet. [nextRunAt], [lastRun] and [ruleText] are filled in by the daemon. */
@Serializable data class Schedule(
    val id: String? = null,
    val name: String = "",
    val cwd: String = "",
    val cli: String = "",
    val model: String? = null,
    val steps: List<ScheduleStep> = emptyList(),
    val askBefore: AskBefore = AskBefore.risky,
    val worktree: Boolean = false,
    val rule: ScheduleRule = ScheduleRule(),
    val budget: ScheduleBudget = ScheduleBudget(),
    /** skip · run_once */
    val missed: String = "skip",
    val approvalTimeoutMin: Int = 30,
    val enabled: Boolean = true,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val nextRunAt: String? = null,
    val lastRun: ScheduleRun? = null,
    /** Plain words for a time rule ("Weekdays at 09:00"); absent for event rules. */
    val ruleText: String? = null,
)

/** The built-in summary of recent runs, sent at [at] ("HH:MM", the computer's time). */
@Serializable data class MorningReport(val enabled: Boolean = false, val at: String = "08:00")
@Serializable data class ScheduleReport(val id: String = "", val at: String = "", val since: String = "", val text: String = "", val runs: List<ScheduleRun> = emptyList())

/** A schedule's place on a session started by it. */
@Serializable data class ScheduleTag(val id: String = "", val name: String = "", val runId: String? = null)

// ---- replies ----
@Serializable data class SchedulesReply(
    val schedules: List<Schedule> = emptyList(),
    val paused: Boolean = false,
    val report: MorningReport = MorningReport(),
    /** The computer's time zone (IANA id); times are shown in it. */
    val timeZone: String = "",
    val maxConcurrent: Int = 2,
)
@Serializable data class ScheduleReply(val schedule: Schedule)
@Serializable data class RunReply(val run: ScheduleRun)
@Serializable data class RunsReply(val runs: List<ScheduleRun> = emptyList())
@Serializable data class MorningReportReply(val report: MorningReport = MorningReport())
@Serializable data class LatestReportReply(val report: ScheduleReport? = null)

/** Encodes what the phone sends: every value (defaults too), no nulls. */
private val OutJson = Json(RcJson) { encodeDefaults = true; explicitNulls = false }

/** Fields only the daemon sets; never sent back in `saveSchedule`. */
private val READ_ONLY = setOf("createdAt", "updatedAt", "nextRunAt", "lastRun", "ruleText")

/** The `schedule` object of `saveSchedule`: [Schedule.id] present = edit, absent = create. */
fun Schedule.toSaveJson(): JsonObject {
    val all = OutJson.encodeToJsonElement(Schedule.serializer(), this).jsonObject
    return JsonObject(all.filterKeys { it !in READ_ONLY })
}
