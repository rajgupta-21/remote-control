package dev.remotecontrol.state

import dev.remotecontrol.model.AgentNode
import dev.remotecontrol.model.AppState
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
        pending = ev.summary.pendingPermission ?: u.pending.takeIf { ev.state == SessionState.needs_you },
        activeToolId = u.activeToolId.takeIf { ev.state == SessionState.working || ev.state == SessionState.needs_you },
    )
    is Event.User -> u.copy(timeline = u.timeline + Item.UserMsg("u$seq", ev.text), lastError = null)
    is Event.Acp -> applyAcp(u, ev.update, seq, now)
    is Event.Permission -> u.copy(pending = ev.request)
    is Event.PermissionResolved -> if (u.pending?.requestId == ev.requestId) u.copy(pending = null) else u
    is Event.TurnEnd -> u.copy(activeToolId = null)
    is Event.Changes -> u.copy(changes = ev.files)
    is Event.Error -> u.copy(timeline = u.timeline + Item.Notice("e$seq", ev.message, error = true), lastError = ev.message, activeToolId = null)
    is Event.MachineEv, is Event.Unknown -> u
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
    return Item.Tool(id, kind, title, status, paths, added, removed, output, old?.subAgent ?: subAgentName(up, title))
}

/**
 * ACP has no standard sub-agent concept. Until docs/kiro-acp-notes.md pins kiro's shape, treat a tool call as a
 * sub-agent when its title or raw input says so; the name comes from rawInput.agent / name, else the title.
 */
private fun subAgentName(up: JsonObject, title: String): String? {
    val raw = up["rawInput"].obj()
    val looksLikeAgent = title.contains("agent", ignoreCase = true) || raw?.containsKey("agent") == true || raw?.containsKey("subagent") == true
    if (!looksLikeAgent) return null
    return raw?.str("agent") ?: raw?.str("subagent") ?: raw?.str("name") ?: title.substringAfter(':').trim().ifEmpty { title }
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
