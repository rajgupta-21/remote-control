package dev.remotecontrol.knowledge

import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KNode

// Pure text helpers for the note editor's `[[link]]` autocomplete and the Note screen's tappable body.

/** The text after the last unclosed `[[` before [cursor] on the same line, or null when the cursor is not inside one. */
fun linkQuery(text: String, cursor: Int): String? {
    val end = cursor.coerceIn(0, text.length)
    val before = text.substring(0, end)
    val open = before.lastIndexOf("[[")
    if (open < 0) return null
    val q = before.substring(open + 2)
    return if (q.contains("]]") || q.contains('\n')) null else q
}

/**
 * Distinct labels of real (non-ghost) notes containing [query] (case-insensitive). Notes of [project] come first,
 * then prefix matches before substring matches, then alphabetical.
 */
fun linkSuggestions(g: KGraph, query: String, project: String?, limit: Int = 8): List<String> {
    val q = query.lowercase()
    return g.nodes
        .filter { !it.ghost && it.label.isNotBlank() && it.label.lowercase().contains(q) }
        .sortedWith(
            compareBy<KNode>(
                { if (project != null && it.project == project) 0 else 1 },
                { if (it.label.lowercase().startsWith(q)) 0 else 1 },
                { it.label.lowercase() },
            ),
        )
        .map { it.label }
        .distinct()
        .take(limit)
}

/** Replaces the open `[[query` before [cursor] with `[[title]]`; returns the new text and the cursor just after `]]`. */
fun insertLink(text: String, cursor: Int, title: String): Pair<String, Int> {
    val end = cursor.coerceIn(0, text.length)
    val open = text.substring(0, end).lastIndexOf("[[")
    if (open < 0) return text to end
    val link = "[[$title]]"
    return (text.substring(0, open) + link + text.substring(end)) to (open + link.length)
}

// Same character classes as `safeName()` in daemon/src/knowledgevault.ts.
private val UNSAFE = Regex("[\\\\/:*?\"<>|#^\\[\\]\\u0000-\\u001f]")
// Exactly what JS `\s` matches, spelled out: Kotlin's `\s` is ASCII-only on the JVM, and the inline flag that widens
// it (U) crashes Android's ICU regex engine with a PatternSyntaxException, so no flag is used.
private const val WS = "\\t\\n\\u000b\\f\\r \\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff"
private val SPACES = Regex("[$WS]+")
private val EDGES = Regex("^[.$WS-]+|[.$WS-]+$", RegexOption.UNIX_LINES)

/** Filename-safe note title; an exact port of the daemon's `safeName()` so app and vault agree. */
fun safeTitle(title: String): String {
    val s = title.replace(UNSAFE, "-").replace(SPACES, " ").replace(EDGES, "").take(100).trim()
    return s.ifEmpty { "note" }
}

private val LINK = Regex("\\[\\[([^\\]|\\n]+)(?:\\|[^\\]\\n]*)?]]")

/** Targets of `[[T]]` and `[[T|alias]]` in order of appearance. */
fun noteLinks(body: String): List<String> = LINK.findAll(body).map { it.groupValues[1].trim() }.toList()

private val LINK_WITH_ALIAS = Regex("\\[\\[([^\\]|\\n]+)(?:\\|([^\\]\\n]*))?]]")

/** Links of a Markdown note body that point at another note start with this. */
const val NOTE_LINK_SCHEME = "rcnote:"

/** Turns `[[T]]` and `[[T|shown]]` into Markdown links (`[shown](rcnote:T)`) so the chat's Markdown view can draw them tappable. */
fun wikiToMarkdown(body: String): String {
    val sb = StringBuilder()
    var at = 0
    CODE.findAll(body).forEach { m ->
        sb.append(convertLinks(body.substring(at, m.range.first))).append(m.value)
        at = m.range.last + 1
    }
    return sb.append(convertLinks(body.substring(at))).toString()
}

/** Fenced blocks (to the closing fence or the end) and inline code: `[[x]]` inside stays as written. */
private val CODE = Regex("```[\\s\\S]*?(?:```|$)|`[^`\\n]*`")

private fun convertLinks(text: String): String = LINK_WITH_ALIAS.replace(text) { m ->
    val target = m.groupValues[1].trim()
    val shown = m.groupValues[2].trim().ifEmpty { target }
    "[$shown](${NOTE_LINK_SCHEME}${java.net.URLEncoder.encode(target, "UTF-8")})"
}

/** The note title inside a [wikiToMarkdown] link address, or null for any other address. */
fun noteLinkTarget(url: String): String? =
    if (url.startsWith(NOTE_LINK_SCHEME)) runCatching { java.net.URLDecoder.decode(url.removePrefix(NOTE_LINK_SCHEME), "UTF-8") }.getOrNull() else null

private val FRONT_MATTER = Regex("^---[ \\t]*\\r?\\n[\\s\\S]*?\\r?\\n---[ \\t]*(?:\\r?\\n|$)")

/** [text] without a leading `---` front matter block (the daemon's notes start with created/updated); unchanged when there is none. */
fun stripFrontMatter(text: String): String = FRONT_MATTER.find(text)?.let { text.substring(it.range.last + 1) } ?: text

/**
 * The node a `[[target]]` in a note of [project] means: that project's note first (ghosts included), then any note
 * with that title, then any other node (a decision, topic, ...) with that label, same project first.
 */
fun resolveNoteLink(g: KGraph, target: String, project: String?): KNode? {
    val label = target.trim()
    val hits = g.nodes.filter { it.label.equals(label, ignoreCase = true) }
    val notes = hits.filter { it.type == dev.remotecontrol.model.KType.NOTE }
    return notes.firstOrNull { it.project == project } ?: notes.firstOrNull()
        ?: hits.firstOrNull { it.project == project } ?: hits.firstOrNull()
}
