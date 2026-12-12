package dev.remotecontrol.md

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * A file the agent mentioned in a code span, e.g. `src/auth/login.ts:42`. [path] is relative to the session folder.
 * [bare] means only a file name was given (`Graph.kt`), so the app searches the project for it before opening.
 */
data class ChatPath(val path: String, val line: Int?, val bare: Boolean)

/** What tapping a path does, and the session folder to resolve absolute paths against. Only the chat provides one. */
data class PathOpener(val cwd: String, val open: (ChatPath) -> Unit)

/** Null outside the chat: paths there stay plain coloured text. */
val LocalPathOpener = staticCompositionLocalOf<PathOpener?> { null }

private val WITH_LINE = Regex("^(.*?)(?::(\\d{1,7})(?:-\\d{1,7})?)?$")
/** A file name: letters, digits and . _ - + @, with an extension; or a well-known file with no extension. */
private val FILE_NAME = Regex("^[\\w@+-][\\w@.+-]*\\.[A-Za-z0-9]{1,10}$")
private val NO_EXT = setOf("Makefile", "Dockerfile", "LICENSE", "Gemfile", "Procfile", "Rakefile", "Jenkinsfile")

/**
 * The file [text] points at inside the project at [cwd], or null when it is not something the phone can open:
 * a folder, a command, a URL, a path outside the project (absolute elsewhere, `~`, `..`), or no file name at all.
 */
fun chatPath(text: String, cwd: String): ChatPath? {
    val t = text.trim()
    if (t.isEmpty() || t.any { it.isWhitespace() } || "://" in t || t.startsWith("~")) return null
    val m = WITH_LINE.matchEntire(t) ?: return null
    var p = m.groupValues[1]
    val line = m.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull()?.takeIf { it > 0 }
    if (p.endsWith("/")) return null // a folder
    if (p.startsWith("/")) {
        val root = cwd.trimEnd('/')
        if (root.isEmpty() || !p.startsWith("$root/")) return null // outside the project
        p = p.removePrefix("$root/")
    }
    p = p.removePrefix("./")
    val parts = p.split('/')
    if (p.isEmpty() || parts.any { it.isEmpty() || it == "." || it == ".." }) return null
    val name = parts.last()
    if (!FILE_NAME.matches(name) && name !in NO_EXT) return null
    return ChatPath(p, line, bare = parts.size == 1)
}

/** Search results whose file name is exactly [name] (the search itself is fuzzy). */
fun sameName(name: String, found: List<String>): List<String> = found.filter { it.substringAfterLast('/') == name }

/** Set around a written note's body: taps on its `[[links]]` (see `wikiToMarkdown`) call this with the note title. */
val LocalNoteOpener = staticCompositionLocalOf<((String) -> Unit)?> { null }
