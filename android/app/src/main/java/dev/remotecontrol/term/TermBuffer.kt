package dev.remotecontrol.term

/** xterm's 16 base colours (ARGB). */
val ANSI16: List<Int> = listOf(
    0xFF000000, 0xFFF07272, 0xFF4FD08F, 0xFFF2B45A, 0xFF5B8CFF, 0xFFC792EA, 0xFF6FC3E8, 0xFFD0D3DA,
    0xFF5E626D, 0xFFFF8F8F, 0xFF7BE3AE, 0xFFFFCB6B, 0xFF8FB0FF, 0xFFDDB2F5, 0xFF9AD9F2, 0xFFFFFFFF,
).map { it.toInt() }

/** The xterm 256-colour palette (0–15 base, 16–231 cube, 232–255 greys). */
fun xterm256(n: Int): Int {
    if (n < 16) return ANSI16[n.coerceAtLeast(0)]
    if (n >= 232) { val g = 8 + (n - 232) * 10; return argb(g, g, g) }
    val i = n - 16
    val v = intArrayOf(0, 95, 135, 175, 215, 255)
    return argb(v[i / 36], v[(i / 6) % 6], v[i % 6])
}

private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

data class TermSpan(val text: String, val fg: Int?, val bold: Boolean)
data class TermLine(val spans: List<TermSpan>) { val text: String get() = spans.joinToString("") { it.text } }

private data class Style(val fg: Int?, val bold: Boolean)
private val PLAIN = Style(null, false)

/**
 * Terminal output → styled lines. A deliberately small subset: SGR colours/bold, \r, \b, \t, erase-line,
 * cursor up/down/left/right/column; everything else is skipped. Parser state survives chunk boundaries.
 */
class TermBuffer(private val maxLines: Int = 5000) {
    private val rows = ArrayList<ArrayList<Pair<Char, Style>>>().apply { add(ArrayList()) }
    private var row = 0
    private var col = 0
    private var style = PLAIN
    private enum class Mode { Text, Esc, Csi, Osc, OscEsc, Charset }
    private var mode = Mode.Text
    private val params = StringBuilder()
    /** Bumped on every change so the UI can recompose. */
    var version = 0L
        private set

    val lines: List<TermLine> get() = rows.map { r -> toLine(r) }
    val size: Int get() = rows.size
    fun line(i: Int): TermLine = toLine(rows[i])

    private fun toLine(r: List<Pair<Char, Style>>): TermLine {
        val spans = ArrayList<TermSpan>()
        val sb = StringBuilder(); var cur: Style? = null
        for ((c, s) in r) {
            if (s != cur && sb.isNotEmpty()) { spans += TermSpan(sb.toString(), cur!!.fg, cur.bold); sb.clear() }
            cur = s; sb.append(c)
        }
        if (sb.isNotEmpty()) spans += TermSpan(sb.toString(), cur!!.fg, cur.bold)
        return TermLine(spans)
    }

    fun append(chunk: String) {
        for (ch in chunk) feed(ch)
        while (rows.size > maxLines) { rows.removeAt(0); row = (row - 1).coerceAtLeast(0) }
        version++
    }

    private fun put(c: Char) {
        val r = rows[row]
        while (r.size < col) r.add(' ' to PLAIN)
        if (col < r.size) r[col] = c to style else r.add(c to style)
        col++
    }

    private fun newline() {
        row++; col = 0
        while (rows.size <= row) rows.add(ArrayList())
    }

    private fun feed(ch: Char) {
        when (mode) {
            Mode.Text -> when (ch) {
                '\u001b' -> mode = Mode.Esc
                '\n' -> newline()
                '\r' -> col = 0
                '\b' -> col = (col - 1).coerceAtLeast(0)
                '\t' -> { val n = 8 - col % 8; repeat(n) { put(' ') } }
                '\u0007' -> Unit
                else -> if (ch >= ' ') put(ch)
            }
            Mode.Esc -> mode = when (ch) {
                '[' -> { params.clear(); Mode.Csi }
                ']' -> Mode.Osc
                '(', ')' -> Mode.Charset
                else -> Mode.Text
            }
            Mode.Charset -> mode = Mode.Text
            Mode.Osc -> when (ch) { '\u0007' -> mode = Mode.Text; '\u001b' -> mode = Mode.OscEsc; else -> Unit }
            Mode.OscEsc -> mode = Mode.Text
            Mode.Csi -> if (ch in '@'..'~') { csi(ch, params.toString()); mode = Mode.Text } else params.append(ch)
        }
    }

    private fun csi(cmd: Char, p: String) {
        if (p.startsWith("?") || p.startsWith(">")) return
        val nums = p.split(';').map { it.toIntOrNull() }
        val n = (nums.firstOrNull() ?: 1).coerceAtLeast(1)
        when (cmd) {
            'm' -> sgr(nums.map { it ?: 0 })
            'K' -> {
                val r = rows[row]
                when (nums.firstOrNull() ?: 0) {
                    0 -> while (r.size > col) r.removeAt(r.lastIndex)
                    1 -> for (i in 0 until minOf(col + 1, r.size)) r[i] = ' ' to PLAIN
                    else -> r.clear()
                }
            }
            'A' -> row = (row - n).coerceAtLeast(0)
            'B' -> { repeat(n) { if (row + 1 >= rows.size) rows.add(ArrayList()); row++ } }
            'C' -> col += n
            'D' -> col = (col - n).coerceAtLeast(0)
            'G' -> col = n - 1
            else -> Unit
        }
    }

    private fun sgr(ps: List<Int>) {
        if (ps.isEmpty()) { style = PLAIN; return }
        var i = 0
        while (i < ps.size) {
            val v = ps[i]
            style = when {
                v == 0 -> PLAIN
                v == 1 -> style.copy(bold = true)
                v == 22 -> style.copy(bold = false)
                v in 30..37 -> style.copy(fg = ANSI16[v - 30])
                v in 90..97 -> style.copy(fg = ANSI16[v - 90 + 8])
                v == 39 -> style.copy(fg = null)
                v == 38 && ps.getOrNull(i + 1) == 5 -> { val c = xterm256(ps.getOrElse(i + 2) { 7 }); i += 2; style.copy(fg = c) }
                v == 38 && ps.getOrNull(i + 1) == 2 -> { val c = argb(ps.getOrElse(i + 2) { 0 }, ps.getOrElse(i + 3) { 0 }, ps.getOrElse(i + 4) { 0 }); i += 4; style.copy(fg = c) }
                v == 48 && (ps.getOrNull(i + 1) == 5) -> { i += 2; style }
                v == 48 && (ps.getOrNull(i + 1) == 2) -> { i += 4; style }
                else -> style
            }
            i++
        }
    }
}
