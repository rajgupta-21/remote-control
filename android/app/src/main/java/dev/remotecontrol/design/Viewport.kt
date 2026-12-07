package dev.remotecontrol.design

/** Matches the whole `<meta … name="viewport" …>` tag, either attribute order and quote style. */
private val VIEWPORT_META = Regex("""<meta\b(?=[^>]*\bname\s*=\s*["']viewport["'])[^>]*>""", RegexOption.IGNORE_CASE)
private val CONTENT_ATTR = Regex("""\bcontent\s*=\s*(["'])[^"']*\1""", RegexOption.IGNORE_CASE)
private val HEAD_OPEN = Regex("""<head\b[^>]*>""", RegexOption.IGNORE_CASE)

/**
 * The page laid out at [width] CSS px (0 = as written, i.e. fit the phone). The viewport meta is rewritten before the
 * page loads, so WebView (wide viewport + overview mode) lays it out at that width and scales it to fit the screen —
 * like opening it on a real laptop, not a CSS zoom.
 */
fun withViewport(html: String, width: Int): String {
    if (width <= 0) return html
    val content = "content=\"width=$width\""
    VIEWPORT_META.find(html)?.let { m ->
        val tag = m.value
        val newTag = if (CONTENT_ATTR.containsMatchIn(tag)) CONTENT_ATTR.replace(tag, content) else tag.replace(Regex("""\s*/?>$"""), " $content>")
        return html.replaceRange(m.range, newTag)
    }
    val head = HEAD_OPEN.find(html) ?: return "<meta name=\"viewport\" $content>$html"
    return html.replaceRange(head.range.last + 1, head.range.last + 1, "<meta name=\"viewport\" $content>")
}
