package dev.remotecontrol.term

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.remotecontrol.model.TermInfo
import dev.remotecontrol.model.TermReplayReply

/** One terminal on the phone: its info, parsed output and how far we've read. */
class TermUi(info: TermInfo) {
    var info by mutableStateOf(info)
    val buffer = TermBuffer()
    var offset = 0L
    var running by mutableStateOf(info.running)
    var exitCode by mutableStateOf(info.exitCode)
    /** Bumped when output changes so the view recomposes. */
    var version by mutableLongStateOf(0L)
}

/**
 * All terminals, fed by `term` / `term_exit` events. Offsets make it idempotent: repeats are dropped,
 * overlaps apply only the new part, and a gap asks [onGap] for a replay from the last offset we have.
 */
class Terminals(private val onGap: (String, Long) -> Unit = { _, _ -> }) {
    private val map = mutableStateMapOf<String, TermUi>()
    /** Terminals with a replay request outstanding: further gaps wait for it instead of asking again. */
    private val inFlight = HashSet<String>()

    fun all(): List<TermUi> = map.values.sortedBy { it.info.termId }
    fun get(id: String): TermUi? = map[id]

    fun opened(info: TermInfo): TermUi = map.getOrPut(info.termId) { TermUi(info) }.also { it.info = info }

    fun onHello(list: List<TermInfo>) {
        val ids = list.map { it.termId }.toSet()
        map.keys.filter { it !in ids }.forEach { map.remove(it); inFlight.remove(it) }
        list.forEach { i -> val t = opened(i); t.running = i.running; t.exitCode = i.exitCode }
    }

    fun onData(id: String, offset: Long, data: String) {
        val t = map[id] ?: opened(TermInfo(id, title = "terminal"))
        val start = offset - data.length
        when {
            offset <= t.offset -> return
            start > t.offset -> { requestReplay(id); return }
            else -> { t.buffer.append(data.substring((t.offset - start).toInt())); t.offset = offset; t.version++ }
        }
    }

    fun applyReplay(id: String, r: TermReplayReply) {
        inFlight.remove(id)
        val t = map[id] ?: return
        if (r.offset <= t.offset) return // already have all of it (a repeated or late reply)
        val overlaps = t.offset >= r.offset - r.data.length
        if (r.dropped && !overlaps) {
            if (t.buffer.size > 0 && t.buffer.line(t.buffer.size - 1).text.isNotEmpty()) t.buffer.append("\r\n")
            t.buffer.append("… earlier output dropped\r\n")
            t.buffer.append(r.data)
        } else {
            val start = r.offset - r.data.length
            t.buffer.append(r.data.substring((t.offset - start).coerceIn(0, r.data.length.toLong()).toInt()))
        }
        t.offset = r.offset
        t.version++
    }

    fun onExit(id: String, code: Int) {
        val t = map[id] ?: return
        t.running = false; t.exitCode = code
    }

    fun requestReplay(id: String) {
        if (!inFlight.add(id)) return
        onGap(id, map[id]?.offset ?: 0)
    }

    /** The replay request failed: let the next gap ask again. */
    fun replayFailed(id: String) { inFlight.remove(id) }

    fun remove(id: String) { map.remove(id) }
}
