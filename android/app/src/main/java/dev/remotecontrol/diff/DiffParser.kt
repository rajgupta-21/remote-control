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
    // raw keeps any \r so hunkHash matches the daemon (which hashes the bytes git printed); display text drops it
    val all = unified.split('\n').let { if (it.lastOrNull() == "") it.dropLast(1) else it }
    for (rawLine in all) {
        val line = rawLine.removeSuffix("\r")
        val m = HUNK.matchEntire(line)
        if (m != null) {
            header?.let { out += Hunk(it, lines, raw.joinToString("\n")) }
            header = line; lines = ArrayList(); raw = arrayListOf(rawLine)
            o = m.groupValues[1].toInt(); n = m.groupValues[2].toInt()
            continue
        }
        if (header == null) continue
        raw += rawLine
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
