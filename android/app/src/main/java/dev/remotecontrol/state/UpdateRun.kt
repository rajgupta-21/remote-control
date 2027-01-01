package dev.remotecontrol.state

import dev.remotecontrol.net.plainText
import dev.remotecontrol.model.Event

/** Steps of `update_progress`, in the order the daemon runs them (docs/protocol.md "Update"). */
object UpdateStep {
    const val FETCH = "fetch"
    const val PULL = "pull"
    const val INSTALL = "install"
    const val TYPECHECK = "typecheck"
    const val HEALTH = "health"
    const val ROLLBACK = "rollback"
    const val RESTART = "restart"
    const val DONE = "done"
}

/** A `fetch` arriving this soon after the phone's own `updateApply` was refused belongs to that refused request. */
const val UPDATE_REFUSED_GRACE_MS = 5_000L

/** A run with no news for this long (the phone missed its end) is forgotten; the sheet checks again instead. */
const val UPDATE_STALE_MS = 15 * 60_000L

/**
 * One update of rc on the computer, as the phone saw it: the progress events, then (after the `restart` step)
 * whether the connection dropped and which commit the computer reported when it came back.
 */
data class UpdateRun(
    val steps: List<Event.UpdateProgress> = emptyList(),
    val from: String? = null,
    val to: String? = null,
    val startedAt: Long = 0,
    val lastAt: Long = 0,
    /** The connection dropped after the restart step (expected: rc is restarting). */
    val disconnected: Boolean = false,
    /** A new connection said hello after the restart step; [backCommit] is the commit it reported. */
    val back: Boolean = false,
    val backCommit: String? = null,
) {
    val restartSent: Boolean get() = steps.any { it.step == UpdateStep.RESTART && it.ok != false }
    val finished: Boolean get() = steps.any { it.step == UpdateStep.DONE }
    /** The commit the update moves to: from the progress events, else from the `updateApply` reply. */
    val target: String? get() = steps.lastOrNull { !it.to.isNullOrEmpty() }?.to ?: to

    /** Still worth showing: finished (show the result once), restarting, or recently active. */
    fun live(now: Long) = finished || restartSent || now - lastAt < UPDATE_STALE_MS
}

/**
 * Adds one progress event. `fetch` is always the first step, so it starts a new run unless the phone just asked for one
 * (an empty run made by `updateApply`). [ignoreNewRun]: the phone's own request was just refused — a late `fetch` from it
 * must not look like a new update.
 */
fun UpdateRun?.withProgress(e: Event.UpdateProgress, now: Long, ignoreNewRun: Boolean = false): UpdateRun? = when {
    e.step == UpdateStep.FETCH && (this == null || this.steps.isNotEmpty()) ->
        if (ignoreNewRun) this else UpdateRun(steps = listOf(e), startedAt = now, lastAt = now)
    else -> (this ?: UpdateRun(startedAt = now)).copy(steps = (this?.steps.orEmpty()) + e, lastAt = now)
}

/** The connection dropped: expected only after the restart step. */
fun UpdateRun.onDisconnect(): UpdateRun = if (restartSent) copy(disconnected = true) else this

/** A new connection said hello with [commit]; after the restart step this tells whether the new code runs. */
fun UpdateRun.onHello(commit: String?): UpdateRun = if (restartSent) copy(disconnected = true, back = true, backCommit = commit) else this

/** Short shas may differ in length (7 vs 8+ characters): one must start with the other. */
fun sameSha(a: String?, b: String?): Boolean = !a.isNullOrEmpty() && !b.isNullOrEmpty() && (a.startsWith(b) || b.startsWith(a))

enum class StepStatus { Done, Active, Failed }
data class StepRow(val step: String, val label: String, val status: StepStatus, val message: String? = null)

/** Plain words for each step. */
fun stepLabel(step: String): String = when (step) {
    UpdateStep.FETCH -> "Looking for the new version"
    UpdateStep.PULL -> "Downloading the changes"
    UpdateStep.INSTALL -> "Installing packages"
    UpdateStep.TYPECHECK -> "Checking the new code"
    UpdateStep.HEALTH -> "Test-starting the new version"
    UpdateStep.ROLLBACK -> "Going back to the previous version"
    UpdateStep.RESTART -> "Restarting rc"
    else -> step.replaceFirstChar { it.uppercase() }
}

/**
 * One row per step seen (in order), without `done`. The daemon sends a step without `ok` when it starts; a step is
 * finished when the next one starts, and failed when the next one is `rollback`.
 */
fun stepRows(steps: List<Event.UpdateProgress>): List<StepRow> {
    val order = mutableListOf<String>()
    val last = mutableMapOf<String, Event.UpdateProgress>()
    steps.filter { it.step != UpdateStep.DONE && it.step.isNotEmpty() }.forEach { e ->
        if (e.step !in last) order += e.step
        last[e.step] = e
    }
    val finished = steps.any { it.step == UpdateStep.DONE }
    return order.mapIndexed { i, step ->
        val e = last.getValue(step)
        val next = order.getOrNull(i + 1)
        val status = when {
            e.ok == false -> StepStatus.Failed
            e.ok == true -> StepStatus.Done
            next == UpdateStep.ROLLBACK && step != UpdateStep.ROLLBACK -> StepStatus.Failed
            next != null || finished -> StepStatus.Done
            else -> StepStatus.Active
        }
        StepRow(step, stepLabel(step), status, if (status == StepStatus.Failed) e.message?.let(::plainText) else e.message)
    }
}

/** What the update sheet shows for a run. */
sealed interface UpdateStage {
    /** Steps still running ([rows] empty: the request is on its way). */
    data class Running(val rows: List<StepRow>) : UpdateStage
    /** rc is restarting on the new code; [reconnecting] once the connection has dropped (expected). */
    data class Restarting(val rows: List<StepRow>, val to: String?, val reconnecting: Boolean) : UpdateStage
    data class Done(val to: String?) : UpdateStage
    /** Updated, but rc was started by hand: the owner restarts it. */
    data class RestartToFinish(val to: String?, val message: String) : UpdateStage
    /** [rolledBack]: null when nothing had to be undone; false with [rollbackError] when undoing failed too. */
    data class Failed(val message: String, val rolledBack: Boolean?, val rollbackError: String?, val rows: List<StepRow>) : UpdateStage
    /** Back online after the restart, but the computer still runs [commit] instead of [to]. */
    data class StillOld(val commit: String?, val to: String?) : UpdateStage
}

private val STEP_FAILED = Regex("^(\\w+) failed: (.*)$", RegexOption.DOT_MATCHES_ALL)

/** rc says "install failed: npm ERR! …": name the step the way the sheet does, then the reason in plain words. */
fun updateFailure(message: String?): String {
    val (step, raw) = message?.let { STEP_FAILED.find(it) }?.destructured ?: return if (message.isNullOrBlank()) "The update didn't finish." else plainText(message)
    return "Failed at: ${stepLabel(step)}. ${plainText(raw)}"
}

/** Pure: maps everything the phone knows about a run to one sheet state. */
fun updateStage(run: UpdateRun): UpdateStage {
    val rows = stepRows(run.steps)
    val done = run.steps.lastOrNull { it.step == UpdateStep.DONE }
    val rollback = run.steps.lastOrNull { it.step == UpdateStep.ROLLBACK && it.ok != null }
    if (done != null) {
        return if (done.ok == false) UpdateStage.Failed(
            updateFailure(done.message),
            rolledBack = rollback?.ok, rollbackError = rollback?.takeIf { it.ok == false }?.message?.let(::plainText), rows = rows,
        ) else UpdateStage.RestartToFinish(done.to ?: run.target, done.message?.takeIf { it.isNotBlank() } ?: "Restart rc on your computer to finish.")
    }
    val restart = run.steps.lastOrNull { it.step == UpdateStep.RESTART }
    if (restart?.ok == false) return UpdateStage.Failed("rc couldn't restart. ${plainText(restart.message)}", rollback?.ok, rollback?.takeIf { it.ok == false }?.message?.let(::plainText), rows)
    if (restart != null) {
        val to = restart.to ?: run.target
        return when {
            run.back && sameSha(run.backCommit, to) -> UpdateStage.Done(to)
            run.back && to != null -> UpdateStage.StillOld(run.backCommit, to)
            run.back -> UpdateStage.Done(run.backCommit)
            else -> UpdateStage.Restarting(rows, to, reconnecting = run.disconnected)
        }
    }
    return UpdateStage.Running(rows)
}
