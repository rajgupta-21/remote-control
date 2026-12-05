package dev.remotecontrol.model

enum class LineType { Add, Del, Ctx }
data class DLine(val type: LineType, val oldNo: Int?, val newNo: Int?, val text: String)
/** One hunk. [raw] is its text from the `@@` line to its last line (joined with \n), used for [dev.remotecontrol.diff.hunkHash]. */
data class Hunk(val header: String, val lines: List<DLine>, val raw: String = header)

enum class TokKind { Keyword, Number, Str, Comment, Function, Type }
/** A highlighted range [start, end) within one line. */
data class Tok(val kind: TokKind, val start: Int, val end: Int)
