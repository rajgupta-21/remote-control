package dev.remotecontrol.md

/** Just enough Markdown for agent replies: paragraphs, headings, lists, fenced code, inline bold/italic/code/links. */
sealed interface MdBlock {
    data class Para(val spans: List<Span>) : MdBlock
    data class Heading(val level: Int, val spans: List<Span>) : MdBlock
    data class Code(val lang: String, val text: String) : MdBlock
    data class Bullet(val items: List<List<Span>>) : MdBlock
    data class Numbered(val items: List<List<Span>>) : MdBlock
}

sealed interface Span {
    data class Plain(val text: String) : Span
    data class Bold(val text: String) : Span
    data class Italic(val text: String) : Span
    data class Code(val text: String) : Span
    data class Link(val text: String, val url: String) : Span
}

private val BULLET = Regex("^\\s*[-*+]\\s+(.*)$")
private val NUMBER = Regex("^\\s*\\d+[.)]\\s+(.*)$")
private val HEADING = Regex("^(#{1,6})\\s+(.*)$")

fun parseMarkdown(src: String): List<MdBlock> {
    val out = ArrayList<MdBlock>()
    val lines = src.split('\n')
    var i = 0
    val para = StringBuilder()
    fun flushPara() {
        if (para.isNotBlank()) out += MdBlock.Para(parseInline(para.toString().trim()))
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
            HEADING.matches(trimmed) -> {
                flushPara()
                val m = HEADING.matchEntire(trimmed)!!
                out += MdBlock.Heading(m.groupValues[1].length, parseInline(m.groupValues[2]))
            }
            BULLET.matches(line) -> {
                flushPara()
                val items = ArrayList<List<Span>>()
                while (i < lines.size && BULLET.matches(lines[i])) { items += parseInline(BULLET.matchEntire(lines[i])!!.groupValues[1]); i++ }
                out += MdBlock.Bullet(items)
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
        if ((c == '*' || c == '_') && i + 1 < s.length && s[i + 1] != ' ') {
            val end = s.indexOf(c, i + 1)
            if (end > i + 1) { flush(); out += Span.Italic(s.substring(i + 1, end)); i = end + 1; continue }
        }
        if (c == '[') {
            val close = s.indexOf("](", i)
            val end = if (close > 0) s.indexOf(')', close) else -1
            if (close > i && end > close) { flush(); out += Span.Link(s.substring(i + 1, close), s.substring(close + 2, end)); i = end + 1; continue }
        }
        plain.append(c); i++
    }
    flush()
    return out
}
