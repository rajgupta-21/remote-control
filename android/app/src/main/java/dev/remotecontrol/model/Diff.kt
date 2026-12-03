package dev.remotecontrol.model

enum class LineType { Add, Del, Ctx }
data class DLine(val type: LineType, val oldNo: Int?, val newNo: Int?, val text: String)
data class Hunk(val header: String, val lines: List<DLine>)

enum class TokKind { Keyword, Number, Str, Comment }
/** A highlighted range [start, end) within one line. */
data class Tok(val kind: TokKind, val start: Int, val end: Int)
