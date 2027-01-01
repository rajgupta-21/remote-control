package dev.remotecontrol.state

import dev.remotecontrol.net.plainText
import dev.remotecontrol.model.AgentNode
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.ContextUse
import dev.remotecontrol.model.Event
import dev.remotecontrol.model.EventFrame
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.PlanEntry
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.model.SlashCommand
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The chat line for a `context_tidied` event. */
const val TIDIED_LINE = "Tidied up memory — kept what this task needs"

/** Pure: applies one daemon event frame to the app state. */
fun reduce(s: AppState, f: EventFrame, now: Long = System.currentTimeMillis()): AppState {
    val ev = f.event
    if (f.sessionId == null) {
        return if (ev is Event.MachineEv) s.copy(machine = ev.machine) else s
    }
    val prev = s.sessions[f.sessionId]
    if (prev != null && f.seq <= prev.lastSeq) return s // replayed
    val base = prev ?: if (ev is Event.State) SessionUi(ev.summary) else return s
    val next = applyEvent(base, ev, f.seq, now).copy(lastSeq = f.seq)
    return s.copy(sessions = s.sessions + (f.sessionId to next))
}

private fun applyEvent(u: SessionUi, ev: Event, seq: Long, now: Long): SessionUi = when (ev) {
    is Event.State -> u.copy(
        summary = ev.summary,
        // Live fill comes from the acp events; the summary's copy covers a phone that joined after them.
        context = u.context ?: ev.summary.context?.let { c -> if (c.used != null && c.size != null) ContextUse(c.used, c.size) else ContextUse(pct = c.pct.toFloat()) },
        pending = ev.summary.allPending.ifEmpty { u.pending.takeIf { ev.state == SessionState.needs_you } ?: emptyList() },
        queued = ev.summary.queued,
        activeToolId = u.activeToolId.takeIf { ev.state == SessionState.working || ev.state == SessionState.needs_you },
    )
    is Event.User -> {
        // A queued follow-up that just started: replace its placeholder so it shows once.
        val q = u.timeline.indexOfFirst { it is Item.Queued && it.text == ev.text }
        val base = if (q >= 0) u.timeline.filterIndexed { i, _ -> i != q } else u.timeline
        u.copy(timeline = base + Item.UserMsg("u$seq", ev.text, ev.attachments), lastError = null, turnCostStart = u.costUsd)
    }
    is Event.Queued -> u.copy(timeline = u.timeline + Item.Queued("q$seq", ev.text, ev.queueId), queued = ev.position)
    is Event.QueueCleared -> u.copy(timeline = u.timeline.filterNot { it is Item.Queued }, queued = 0)
    is Event.Acp -> applyAcp(u, ev.update, seq, now)
    is Event.Permission -> if (u.pending.any { it.requestId == ev.request.requestId }) u else u.copy(pending = u.pending + ev.request)
    is Event.PermissionResolved -> u.copy(
        pending = u.pending.filterNot { it.requestId == ev.requestId },
        timeline = if (ev.reason.isNullOrBlank()) u.timeline else u.timeline + Item.Notice("pr$seq", ev.reason, error = false),
    )
    is Event.Question -> if (u.questions.any { it.requestId == ev.question.requestId }) u else u.copy(questions = u.questions + ev.question)
    is Event.QuestionResolved -> u.copy(questions = u.questions.filterNot { it.requestId == ev.requestId })
    is Event.TurnEnd -> u.copy(activeToolId = null, timeline = u.timeline + listOfNotNull(turnSummary(u, ev.stopReason, "ts$seq")))
    is Event.Changes -> u.copy(changes = ev.files)
    is Event.Error -> plainText(ev.message).let { why -> u.copy(timeline = u.timeline + Item.Notice("e$seq", why, error = true), lastError = why, activeToolId = null) }
    is Event.Memory -> if (ev.items.isEmpty() || u.timeline.any { it is Item.Memory }) u else u.copy(timeline = u.timeline + Item.Memory("m$seq", ev.items))
    is Event.Browser -> {
        val at = u.timeline.indexOfLast { it is Item.Browser }
        val old = (u.timeline.getOrNull(at) as? Item.Browser)?.takeIf { it.view.open }
        u.copy(browser = ev.takeIf { it.open }, timeline = when {
            old != null -> u.timeline.toMutableList().also { it[at] = old.copy(view = ev) }
            ev.open -> u.timeline + Item.Browser("b$seq", ev)
            else -> u.timeline
        })
    }
    is Event.ContextTidied -> u.copy(timeline = u.timeline + Item.Notice("ct$seq", TIDIED_LINE, error = false))
    is Event.Limit -> u.copy(timeline = u.timeline + Item.Limit("l$seq", ev.cli, ev.resetsAt), activeToolId = null)
    is Event.Failover -> u.copy(timeline = u.timeline + Item.Failover("f$seq", ev.from, ev.to, ev.sessionId), activeToolId = null)
    is Event.MachineEv, is Event.Term, is Event.TermExit, is Event.PreviewNet, is Event.Notice, is Event.UpdateProgress, is Event.ScheduleRunEv, is Event.BoardEv,
    is Event.ContainerJobEv, is Event.ContainerLogs, is Event.ContainerLogsEnd, is Event.Unknown -> u
}

private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
private fun JsonElement?.arr(): JsonArray? = this as? JsonArray

private fun applyAcp(u: SessionUi, up: JsonObject, seq: Long, now: Long): SessionUi {
    return when (up.str("sessionUpdate")) {
        "agent_message_chunk", "agent_thought_chunk" -> {
            val thought = up.str("sessionUpdate") == "agent_thought_chunk"
            val text = up["content"].obj()?.str("text") ?: return u
            val last = u.timeline.lastOrNull()
            if (last is Item.AgentText && last.thought == thought) {
                u.copy(timeline = u.timeline.dropLast(1) + last.append(text))
            } else {
                u.copy(timeline = u.timeline + Item.AgentText.of("a$seq", text, thought))
            }
        }
        "tool_call" -> {
            val tool = toolFrom(u, up, null)
            val agents = tool.subAgent?.let { name ->
                u.agents + AgentNode(tool.id, name, SessionState.working, subTask(up) ?: tool.title, now)
            } ?: u.agents
            u.copy(timeline = u.timeline + tool, activeToolId = tool.id.takeIf { tool.status != "completed" && tool.status != "failed" }, agents = agents)
        }
        "tool_call_update" -> {
            val id = up.str("toolCallId") ?: return u
            val idx = u.timeline.indexOfLast { it is Item.Tool && it.id == id }
            if (idx < 0) return u
            val old = u.timeline[idx] as Item.Tool
            val tool = toolFrom(u, up, old)
            val done = tool.status == "completed" || tool.status == "failed"
            val agents = u.agents.map {
                if (it.id != id || !done) it
                else it.copy(state = if (tool.status == "failed") SessionState.error else SessionState.done, endedAt = now)
            }
            u.copy(
                timeline = u.timeline.toMutableList().also { it[idx] = tool },
                activeToolId = if (done && u.activeToolId == id) null else u.activeToolId,
                agents = agents,
            )
        }
        "plan" -> {
            val entries = up["entries"].arr()?.mapNotNull { e ->
                val o = e.obj() ?: return@mapNotNull null
                PlanEntry(o.str("content") ?: "", o.str("status") ?: "pending")
            } ?: emptyList()
            val idx = u.timeline.indexOfLast { it is Item.PlanItem }
            if (idx >= 0) u.copy(timeline = u.timeline.toMutableList().also { it[idx] = Item.PlanItem(it[idx].id, entries) })
            else u.copy(timeline = u.timeline + Item.PlanItem("p$seq", entries))
        }
        "usage_update" -> {
            val used = (up["used"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
            val size = (up["size"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
            val cost = up["cost"].obj()?.let { c -> if ((c.str("currency") ?: "USD") == "USD") c.str("amount")?.toDoubleOrNull() else null }
            u.copy(
                context = if (used != null && size != null) ContextUse(used, size) else u.context,
                costUsd = cost ?: u.costUsd,
            )
        }
        // Kiro reports its context fill as a percent (no token counts).
        "session_info_update" -> up["_meta"].obj()?.get("kiro").obj()?.get("contextUsage").obj()?.str("usagePercentage")?.toFloatOrNull()
            ?.let { u.copy(context = ContextUse(pct = it)) } ?: u
        "available_commands_update" -> u.copy(
            commands = up["availableCommands"].arr()?.mapNotNull { c ->
                val o = c.obj() ?: return@mapNotNull null
                SlashCommand(o.str("name") ?: return@mapNotNull null, o.str("description") ?: "")
            } ?: emptyList(),
        )
        else -> u
    }
}

private fun toolFrom(u: SessionUi, up: JsonObject, old: Item.Tool?): Item.Tool {
    val id = up.str("toolCallId") ?: old?.id ?: "?"
    val kind = up.str("kind") ?: old?.kind ?: "other"
    val title = up.str("title") ?: old?.title ?: kind
    val status = up.str("status") ?: old?.status ?: "pending"
    val locs = up["locations"].arr()?.mapNotNull { it.obj()?.str("path")?.let { p -> rel(u.summary.cwd, p) } }
    var added = old?.added
    var removed = old?.removed
    var output = old?.output
    val diffPaths = mutableListOf<String>()
    up["content"].arr()?.forEach { c ->
        val o = c.obj() ?: return@forEach
        when (o.str("type")) {
            "diff" -> {
                val (a, r) = lineDelta(o.str("oldText") ?: "", o.str("newText") ?: "")
                added = (added ?: 0) + a
                removed = (removed ?: 0) + r
                o.str("path")?.let { diffPaths += rel(u.summary.cwd, it) }
            }
            "content" -> o["content"].obj()?.str("text")?.let { output = (output ?: "") + it }
        }
    }
    val paths = (old?.paths.orEmpty() + locs.orEmpty() + diffPaths).distinct()
    val raw = up["rawInput"].obj()
    val command = raw?.str("command") ?: raw?.get("command").arr()?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.joinToString(" ")?.ifBlank { null }
    return Item.Tool(id, kind, title, status, paths, added, removed, output, old?.subAgent ?: subAgentName(up, title), command ?: old?.command)
}

/**
 * ACP has no standard sub-agent concept. Claude Code's adapter marks its sub-agent calls with
 * `_meta.claudeCode.toolName` "Agent" or "Task"; for other agents (until docs/kiro-acp-notes.md pins kiro's shape),
 * treat a tool call as a sub-agent when its title or raw input says so.
 * The name is a short label, never the prompt: agent / subagent / name, then Claude's short `description`, then
 * `subagent_type`, else the title.
 */
private fun subAgentName(up: JsonObject, title: String): String? {
    val raw = up["rawInput"].obj()
    val claudeTool = up["_meta"].obj()?.get("claudeCode").obj()?.str("toolName")
    val looksLikeAgent = claudeTool == "Agent" || claudeTool == "Task" ||
        title.contains("agent", ignoreCase = true) || raw?.containsKey("agent") == true || raw?.containsKey("subagent") == true
    if (!looksLikeAgent) return null
    return raw?.str("agent") ?: raw?.str("subagent") ?: raw?.str("name") ?: raw?.str("description")
        ?: raw?.str("subagent_type") ?: title.substringAfter(':').trim().ifEmpty { title }
}

private fun subTask(up: JsonObject): String? = up["rawInput"].obj()?.let { it.str("task") ?: it.str("prompt") ?: it.str("description") }

internal fun rel(cwd: String, p: String): String = if (p.startsWith("$cwd/")) p.removePrefix("$cwd/") else p

/** Added/removed line counts between two texts (multiset difference — cheap and good enough for a badge). */
internal fun lineDelta(old: String, new: String): Pair<Int, Int> {
    val counts = HashMap<String, Int>()
    if (old.isNotEmpty()) old.split('\n').forEach { counts[it] = (counts[it] ?: 0) + 1 }
    var added = 0
    if (new.isNotEmpty()) new.split('\n').forEach { line ->
        val c = counts[line] ?: 0
        if (c > 0) counts[line] = c - 1 else added++
    }
    return added to counts.values.sum()
}
