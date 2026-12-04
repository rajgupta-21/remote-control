package dev.remotecontrol.diff

import dev.remotecontrol.model.DLine
import dev.remotecontrol.model.Hunk
import dev.remotecontrol.model.LineType

private val HUNK = Regex("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@.*$")

/** Parses a unified diff (as produced by git) into hunks with old/new line numbers. */
fun parseDiff(unified: String): List<Hunk> {
    val out = ArrayList<Hunk>()
    var header: String? = null
    var lines = ArrayList<DLine>()
    var o = 0
    var n = 0
    for (raw in unified.split('\n')) {
        val m = HUNK.matchEntire(raw)
        if (m != null) {
            header?.let { out += Hunk(it, lines) }
            header = raw; lines = ArrayList()
            o = m.groupValues[1].toInt(); n = m.groupValues[2].toInt()
            continue
        }
        if (header == null || raw.startsWith("\\")) continue
        when {
            raw.startsWith("+") -> lines += DLine(LineType.Add, null, n++, raw.substring(1))
            raw.startsWith("-") -> lines += DLine(LineType.Del, o++, null, raw.substring(1))
            raw.startsWith(" ") -> lines += DLine(LineType.Ctx, o++, n++, raw.substring(1))
        }
    }
    header?.let { out += Hunk(it, lines) }
    return out
}
