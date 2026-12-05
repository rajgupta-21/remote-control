package dev.remotecontrol.diff

import dev.remotecontrol.model.DLine
import dev.remotecontrol.model.Hunk
import dev.remotecontrol.model.LineType

private val HUNK = Regex("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@.*$")

/** Parses a unified diff (as produced by git) into hunks with old/new line numbers. CRLF is tolerated. */
fun parseDiff(unified: String): List<Hunk> {
    val out = ArrayList<Hunk>()
    var header: String? = null
    var lines = ArrayList<DLine>()
    var raw = ArrayList<String>()
    var o = 0
    var n = 0
    val all = unified.split('\n').map { it.removeSuffix("\r") }.let { if (it.lastOrNull() == "") it.dropLast(1) else it }
    for (line in all) {
        val m = HUNK.matchEntire(line)
        if (m != null) {
            header?.let { out += Hunk(it, lines, raw.joinToString("\n")) }
            header = line; lines = ArrayList(); raw = arrayListOf(line)
            o = m.groupValues[1].toInt(); n = m.groupValues[2].toInt()
            continue
        }
        if (header == null) continue
        raw += line
        if (line.startsWith("\\")) continue
        when {
            line.startsWith("+") -> lines += DLine(LineType.Add, null, n++, line.substring(1))
            line.startsWith("-") -> lines += DLine(LineType.Del, o++, null, line.substring(1))
            line.startsWith(" ") -> lines += DLine(LineType.Ctx, o++, n++, line.substring(1))
        }
    }
    header?.let { out += Hunk(it, lines, raw.joinToString("\n")) }
    return out
}
