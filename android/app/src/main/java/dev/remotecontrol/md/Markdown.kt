package dev.remotecontrol.md

/**
 * Just enough Markdown for agent replies: paragraphs, headings, lists, fenced code, tables, callouts, quotes,
 * rules, and inline bold/italic/strike/code/links (a bare https:// address becomes a link too).
 *
 * Agents often send text that is *almost* Markdown, for example a whole table squashed onto one line
 * (`| A | B | |---|---| | 1 | 2 |`). [parseMarkdown] repairs that first, so the reader sees a table, not a row of pipes.
 */
sealed interface MdBlock {
    data class Para(val spans: List<Span>) : MdBlock
    data class Heading(val level: Int, val spans: List<Span>) : MdBlock
    data class Code(val lang: String, val text: String) : MdBlock
    data class Bullet(val items: List<List<Span>>) : MdBlock
    data class Numbered(val items: List<List<Span>>) : MdBlock
    data class Table(val header: List<List<Span>>, val aligns: List<Align>, val rows: List<List<List<Span>>>) : MdBlock
    data class Callout(val kind: CalloutKind, val body: List<MdBlock>) : MdBlock
    /** `- [x] done` / `- [ ] todo` */
    data class Tasks(val items: List<TaskItem>) : MdBlock
    /** Lines that start with a status mark such as a tick, a cross or a warning sign. */
    data class Status(val items: List<StatusItem>) : MdBlock
    /** A list of `**Label:** value` lines, shown as a small key and value card. */
    data class Facts(val items: List<Fact>) : MdBlock
    /** `<details><summary>…</summary>…</details>`: closed until the reader opens it. */
    data class Details(val summary: List<Span>, val body: List<MdBlock>) : MdBlock
    data object Rule : MdBlock
}

data class TaskItem(val done: Boolean, val spans: List<Span>)
data class StatusItem(val tone: Tone, val spans: List<Span>)
data class Fact(val label: List<Span>, val value: List<Span>)

/** Meaning of a status: success, failure, needs attention, or neutral information. */
enum class Tone { Ok, Fail, Warn, Info }

enum class Align { Start, Center, End }

/** A highlighted box. [Quote] is a plain `>` block with no label. */
enum class CalloutKind { Note, Tip, Important, Warning, Caution, Quote }

sealed interface Span {
    data class Plain(val text: String) : Span
    data class Bold(val text: String) : Span
    data class Italic(val text: String) : Span
    data class Strike(val text: String) : Span
    data class Code(val text: String) : Span
    data class Link(val text: String, val url: String) : Span
    /** `==text==` */
    data class Mark(val text: String) : Span
    /** A coloured pill: used for whole table cells such as "Done" or "Failed". */
    data class Badge(val text: String, val tone: Tone) : Span
}

private val BULLET = Regex("^\\s*[-*+]\\s+(.*)$")
private val NUMBER = Regex("^\\s*\\d+[.)]\\s+(.*)$")
private val HEADING = Regex("^(#{1,6})\\s+(.*)$")
private val RULE = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
private val SEP_CELL = Regex("^\\s*:?-+:?\\s*$")
private val ALERT = Regex("^\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\\s*$", RegexOption.IGNORE_CASE)
// "Note: …", "**Warning:** …", "**Tip**: …" at the start of a paragraph.
private val LABELLED = Regex("^(?:\\*\\*)?(note|tip|important|warning|caution)(?:\\*\\*)?\\s*:(?:\\*\\*)?\\s+(.+)$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

private val TASK = Regex("^\\[([ xX])]\\s+(.*)$")
private val FACT = Regex("^\\*\\*([^*]{1,32}?)\\*\\*\\s*:\\s*(.+)$|^\\*\\*([^*]{1,32}?):\\*\\*\\s*(.+)$")
/** Status marks an agent may write (tick, cross, warning, info). The app never shows them: it draws a coloured dot instead. */
internal const val STATUS_MARK_PATTERN = "\u2705|\u2714|\u2713|\u2611|\uD83D\uDFE2|\u274C|\u2717|\u2718|\uD83D\uDD34|\u26A0|\uD83D\uDFE1|\uD83D\uDFE0|\u2139|\uD83D\uDCA1"
internal val STATUS_MARK = Regex("(?:$STATUS_MARK_PATTERN)\uFE0F?")
private val STATUS = Regex("^($STATUS_MARK_PATTERN)\uFE0F?\\s*(.+)$")
private val SUMMARY = Regex("<summary[^>]*>(.*?)</summary>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val DETAILS_TAG = Regex("</?details[^>]*>", RegexOption.IGNORE_CASE)

internal fun toneOf(mark: String): Tone = when (mark.trimEnd('\uFE0F')) {
    "\u2705", "\u2714", "\u2713", "\u2611", "\uD83D\uDFE2" -> Tone.Ok
    "\u274C", "\u2717", "\u2718", "\uD83D\uDD34" -> Tone.Fail
    "\u26A0", "\uD83D\uDFE1", "\uD83D\uDFE0" -> Tone.Warn
    else -> Tone.Info
}

private val OK_WORDS = setOf("done", "pass", "passed", "success", "succeeded", "ok", "ready", "complete", "completed", "approved", "live", "healthy", "added")
private val FAIL_WORDS = setOf("fail", "failed", "failing", "error", "blocked", "rejected", "broken", "removed")
private val WARN_WORDS = setOf("warning", "pending", "waiting", "needs review", "at risk", "partial", "deprecated")
private val INFO_WORDS = setOf("in progress", "running", "draft", "new", "todo", "planned", "info", "open")

/** A table cell that is only a status word or starts with a status mark becomes a coloured pill. */
internal fun badgeOrSame(spans: List<Span>): List<Span> {
    val one = spans.singleOrNull() ?: return spans
    val text = when (one) { is Span.Plain -> one.text; is Span.Bold -> one.text; else -> return spans }.trim()
    STATUS.matchEntire(text)?.let { m -> if (m.groupValues[2].length <= 28) return listOf(Span.Badge(m.groupValues[2].trim(), toneOf(m.groupValues[1]))) }
    val w = text.lowercase()
    val tone = when (w) { in OK_WORDS -> Tone.Ok; in FAIL_WORDS -> Tone.Fail; in WARN_WORDS -> Tone.Warn; in INFO_WORDS -> Tone.Info; else -> return spans }
    return listOf(Span.Badge(text, tone))
}

private fun kindOf(word: String) = CalloutKind.valueOf(word.lowercase().replaceFirstChar { it.uppercase() })

fun parseMarkdown(src: String): List<MdBlock> {
    val out = ArrayList<MdBlock>()
    val lines = repairFlatTables(src).split('\n')
    var i = 0
    val para = StringBuilder()
    fun flushPara() {
        if (para.isNotBlank()) {
            val text = para.toString().trim()
            val m = LABELLED.matchEntire(text)
            out += if (m != null) MdBlock.Callout(kindOf(m.groupValues[1]), listOf(MdBlock.Para(parseInline(m.groupValues[2]))))
            else MdBlock.Para(parseInline(text))
        }
        para.setLength(0)
    }
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trimStart()
        when {
            trimmed.startsWith("```") -> {
                flushPara()
                val lang = trimmed.removePrefix("```").trim()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                    if (code.isNotEmpty()) code.append('\n')
                    code.append(lines[i]); i++
                }
                out += MdBlock.Code(lang, code.toString())
                i++ // skip closing fence (or run past end while streaming)
                continue
            }
            line.isBlank() -> flushPara()
            RULE.matches(line) -> { flushPara(); out += MdBlock.Rule }
            HEADING.matches(trimmed) -> {
                flushPara()
                val m = HEADING.matchEntire(trimmed)!!
                out += MdBlock.Heading(m.groupValues[1].length, parseInline(m.groupValues[2]))
            }
            trimmed.startsWith(">") -> {
                flushPara()
                val inner = ArrayList<String>()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) { inner += lines[i].trimStart().removePrefix(">").removePrefix(" "); i++ }
                out += quote(inner)
                continue
            }
            trimmed.startsWith("<details", ignoreCase = true) -> {
                flushPara()
                val raw = StringBuilder(trimmed)
                var closed = trimmed.contains("</details>", ignoreCase = true)
                i++
                while (!closed && i < lines.size) { raw.append('\n').append(lines[i]); closed = lines[i].contains("</details>", ignoreCase = true); i++ }
                val text = raw.toString().replace(DETAILS_TAG, "")
                val sm = SUMMARY.find(text)
                val summary = sm?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: "Details"
                val body = (if (sm != null) text.removeRange(sm.range) else text).trim()
                out += MdBlock.Details(parseInline(summary), parseMarkdown(body))
                continue
            }
            STATUS.matches(trimmed) -> {
                flushPara()
                val items = ArrayList<StatusItem>()
                while (i < lines.size && STATUS.matches(lines[i].trim())) {
                    val m = STATUS.matchEntire(lines[i].trim())!!
                    items += StatusItem(toneOf(m.groupValues[1]), parseInline(m.groupValues[2]))
                    i++
                }
                out += MdBlock.Status(items)
                continue
            }
            isTableStart(lines, i) -> {
                flushPara()
                val header = splitRow(line)
                val aligns = splitRow(lines[i + 1]).map { c ->
                    val t = c.trim()
                    when { t.startsWith(":") && t.endsWith(":") -> Align.Center; t.endsWith(":") -> Align.End; else -> Align.Start }
                }
                val rows = ArrayList<List<List<Span>>>()
                i += 2
                while (i < lines.size && lines[i].isNotBlank() && lines[i].contains('|')) {
                    val cells = splitRow(lines[i])
                    rows += List(header.size) { c -> badgeOrSame(parseInline(cells.getOrElse(c) { "" })) }
                    i++
                }
                out += MdBlock.Table(header.map { parseInline(it) }, aligns, rows)
                continue
            }
            BULLET.matches(line) -> {
                flushPara()
                val raw = ArrayList<String>()
                while (i < lines.size && BULLET.matches(lines[i])) { raw += BULLET.matchEntire(lines[i])!!.groupValues[1]; i++ }
                out += bulletBlock(raw)
                continue
            }
            NUMBER.matches(line) -> {
                flushPara()
                val items = ArrayList<List<Span>>()
                while (i < lines.size && NUMBER.matches(lines[i])) { items += parseInline(NUMBER.matchEntire(lines[i])!!.groupValues[1]); i++ }
                out += MdBlock.Numbered(items)
                continue
            }
            else -> { if (para.isNotEmpty()) para.append(' '); para.append(line.trim()) }
        }
        i++
    }
    flushPara()
    return out
}

/** A bullet list, or a richer block when every item has the same special shape (checklist, status marks, key and value). */
private fun bulletBlock(raw: List<String>): MdBlock {
    if (raw.all { TASK.matches(it.trim()) }) {
        return MdBlock.Tasks(raw.map { val m = TASK.matchEntire(it.trim())!!; TaskItem(m.groupValues[1] != " ", parseInline(m.groupValues[2])) })
    }
    if (raw.all { STATUS.matches(it.trim()) }) {
        return MdBlock.Status(raw.map { val m = STATUS.matchEntire(it.trim())!!; StatusItem(toneOf(m.groupValues[1]), parseInline(m.groupValues[2])) })
    }
    if (raw.size >= 2 && raw.all { FACT.matches(it.trim()) }) {
        return MdBlock.Facts(raw.map {
            val m = FACT.matchEntire(it.trim())!!
            val g = m.groupValues
            Fact(parseInline(g[1].ifEmpty { g[3] }), parseInline(g[2].ifEmpty { g[4] }))
        })
    }
    return MdBlock.Bullet(raw.map { parseInline(it) })
}

/** A `>` block. `> [!WARNING]` and `> **Note:** …` pick a label; anything else is a plain quote. */
private fun quote(inner: List<String>): MdBlock {
    val first = inner.indexOfFirst { it.isNotBlank() }
    if (first < 0) return MdBlock.Callout(CalloutKind.Quote, emptyList())
    ALERT.matchEntire(inner[first].trim())?.let { m ->
        return MdBlock.Callout(kindOf(m.groupValues[1]), parseMarkdown(inner.drop(first + 1).joinToString("\n")))
    }
    val labelled = LABELLED.matchEntire(inner[first].trim())
    if (labelled != null) {
        val rest = listOf(labelled.groupValues[2]) + inner.drop(first + 1)
        return MdBlock.Callout(kindOf(labelled.groupValues[1]), parseMarkdown(rest.joinToString("\n")))
    }
    return MdBlock.Callout(CalloutKind.Quote, parseMarkdown(inner.joinToString("\n")))
}

// ---- tables ----

/** Cells of one table row. A pipe written as `\|` stays inside its cell. */
internal fun splitRow(line: String): List<String> {
    var s = line.trim()
    if (s.startsWith("|")) s = s.drop(1)
    if (s.endsWith("|") && !s.endsWith("\\|")) s = s.dropLast(1)
    val cells = ArrayList<String>()
    val cur = StringBuilder()
    var k = 0
    while (k < s.length) {
        val c = s[k]
        if (c == '\\' && k + 1 < s.length && s[k + 1] == '|') { cur.append('|'); k += 2; continue }
        if (c == '|') { cells += cur.toString().trim(); cur.setLength(0) } else cur.append(c)
        k++
    }
    cells += cur.toString().trim()
    return cells
}

private fun isSepRow(line: String): Boolean = line.contains('|') && splitRow(line).all { SEP_CELL.matches(it) }

private fun isTableStart(lines: List<String>, i: Int): Boolean =
    i + 1 < lines.size && lines[i].contains('|') && isSepRow(lines[i + 1]) && splitRow(lines[i]).size == splitRow(lines[i + 1]).size

/**
 * Puts a table that arrived on a single line back on separate lines:
 * `| A | B | |---|---| | 1 | 2 |` becomes a header, a separator and one row per line.
 * The line is left alone unless every part fits the column count exactly, so ordinary text is never rewritten.
 */
internal fun repairFlatTables(src: String): String {
    if (!src.contains("---|") && !src.contains("--- |") && !src.contains("-|-")) return src
    return src.split('\n').joinToString("\n") { repairLine(it) }
}

private fun repairLine(line: String): String {
    if (!line.contains('|') || line.contains("\\|")) return line
    val t = line.trim()
    if (!t.startsWith("|") || !t.endsWith("|")) return line
    val tokens = t.split('|') // "" at both ends; a row break shows up as a blank token between two rows
    val s = tokens.indexOfFirst { SEP_CELL.matches(it) }
    if (s < 3 || !tokens[s - 1].isBlank()) return line
    var n = 0
    while (s + n < tokens.size - 1 && SEP_CELL.matches(tokens[s + n])) n++
    if (n < 1 || s - 2 != n) return line // header cells (between the leading pipe and the break) must equal the separator cells
    val rows = ArrayList<List<String>>()
    rows += tokens.subList(1, s - 1).map { it.trim() }
    rows += tokens.subList(s, s + n).map { it.trim() }
    var p = s + n
    while (p < tokens.size - 1) {
        if (!tokens[p].isBlank() || p + n >= tokens.size) return line
        rows += tokens.subList(p + 1, p + 1 + n).map { it.trim() }
        p += n + 1
    }
    if (p != tokens.size - 1) return line
    return rows.joinToString("\n") { r -> r.joinToString(" | ", "| ", " |") }
}

// ---- inline ----

private const val URL_TRAIL = ".,;:!?)]}'\""

fun parseInline(s: String): List<Span> {
    val out = ArrayList<Span>()
    val plain = StringBuilder()
    fun flush() { if (plain.isNotEmpty()) { out += Span.Plain(plain.toString()); plain.setLength(0) } }
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '`') {
            val end = s.indexOf('`', i + 1)
            if (end > i) { flush(); out += Span.Code(s.substring(i + 1, end)); i = end + 1; continue }
        }
        if (c == '*' && s.startsWith("**", i)) {
            val end = s.indexOf("**", i + 2)
            if (end > i + 2) { flush(); out += Span.Bold(s.substring(i + 2, end)); i = end + 2; continue }
        }
        if (c == '~' && s.startsWith("~~", i)) {
            val end = s.indexOf("~~", i + 2)
            if (end > i + 2) { flush(); out += Span.Strike(s.substring(i + 2, end)); i = end + 2; continue }
        }
        if ((c == '*' || c == '_') && i + 1 < s.length && s[i + 1] != ' ') {
            val end = s.indexOf(c, i + 1)
            if (end > i + 1) { flush(); out += Span.Italic(s.substring(i + 1, end)); i = end + 1; continue }
        }
        if (c == '=' && s.startsWith("==", i)) {
            val end = s.indexOf("==", i + 2)
            // text must touch both markers, so a comparison such as "a == b and c == d" is left alone
            if (end > i + 2 && !s[i + 2].isWhitespace() && !s[end - 1].isWhitespace()) { flush(); out += Span.Mark(s.substring(i + 2, end)); i = end + 2; continue }
        }
        if (c == '!' && s.startsWith("![", i)) { // an image: the app cannot load pictures from the web, so show it as a link
            val close = s.indexOf("](", i)
            val end = if (close > 0) s.indexOf(')', close) else -1
            if (close > i && end > close) {
                flush()
                val url = s.substring(close + 2, end)
                out += Span.Link(s.substring(i + 2, close).ifBlank { url }, url); i = end + 1; continue
            }
        }
        if (c == '[') {
            val close = s.indexOf("](", i)
            val end = if (close > 0) s.indexOf(')', close) else -1
            if (close > i && end > close) { flush(); out += Span.Link(s.substring(i + 1, close), s.substring(close + 2, end)); i = end + 1; continue }
        }
        if (c == 'h' && (i == 0 || !s[i - 1].isLetterOrDigit()) && (s.startsWith("https://", i) || s.startsWith("http://", i))) {
            var end = i
            while (end < s.length && !s[end].isWhitespace() && s[end] != '<' && s[end] != '>') end++
            while (end > i && s[end - 1] in URL_TRAIL) end--
            val url = s.substring(i, end)
            if (url.length > "https://".length) { flush(); out += Span.Link(url, url); i = end; continue }
        }
        plain.append(c); i++
    }
    flush()
    return out
}
