package dev.remotecontrol.state

import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionUi

/** ACP tool kinds that change files (same as the daemon's EDIT_TOOL_KINDS). */
private val EDIT_KINDS = setOf("edit", "delete", "move")

private val TEST_COMMAND = Regex(
    listOf(
        "\\b(?:npm|pnpm|yarn|bun)\\s+(?:run\\s+)?test\\b",
        "\\bnpx\\s+(?:vitest|jest|mocha|playwright\\s+test)\\b",
        "^(?:jest|vitest|pytest|mocha)\\b",
        "\\bpython3?\\s+-m\\s+(?:pytest|unittest)\\b",
        "\\bpytest\\b",
        "\\bgradlew?\\s+(?::?[\\w:-]*:)?\\w*test\\w*",
        "\\bgo\\s+test\\b",
        "\\bcargo\\s+test\\b",
        "\\bnode\\s+--test\\b",
        "\\bmvn\\s+(?:\\S+\\s+)*test\\b",
        "\\bdotnet\\s+test\\b",
        "\\brspec\\b",
    ).joinToString("|"),
    RegexOption.IGNORE_CASE,
)

/** True when a shell command (a tool line's title) runs a test suite. */
fun isTestCommand(title: String): Boolean = TEST_COMMAND.containsMatchIn(title.trim().removeSurrounding("`").trim())

/** The card's headline for an ACP stop reason. */
fun turnHeadline(stopReason: String): String = when (stopReason) {
    "end_turn" -> "Done"
    "cancelled" -> "Stopped"
    "max_tokens" -> "Stopped: the reply got too long"
    "max_turn_requests" -> "Stopped: too many steps"
    "refusal" -> "The agent declined"
    else -> "Ended"
}

/**
 * The summary card for the turn that just ended, from the timeline since its prompt; null when the turn used no
 * tools (a plain question and answer needs no card). Cost is the session's running total now minus at the start.
 */
fun turnSummary(u: SessionUi, stopReason: String, id: String): Item.TurnSummary? {
    val start = u.timeline.indexOfLast { it is Item.UserMsg }
    val tools = u.timeline.drop(start + 1).filterIsInstance<Item.Tool>()
    if (tools.isEmpty()) return null
    val files = tools.filter { it.kind in EDIT_KINDS }.flatMap { it.paths }.distinct()
    val tests = tools.filter { it.kind == "execute" && isTestCommand(it.title) }
    val testsPassed = when {
        tests.isEmpty() -> null
        tests.any { it.status == "failed" } -> false
        tests.all { it.status == "completed" } -> true
        else -> null
    }
    val cost = u.costUsd?.let { it - (u.turnCostStart ?: 0.0) }?.takeIf { it > 0.0 }
    return Item.TurnSummary(
        id = id, stopReason = stopReason, tools = tools.size, failedTools = tools.count { it.status == "failed" },
        files = files, added = tools.sumOf { it.added ?: 0 }, removed = tools.sumOf { it.removed ?: 0 },
        testsPassed = testsPassed, costUsd = cost,
    )
}
