package dev.remotecontrol.net

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Pages must get their error words from `errorText`, `reasonOf` or `plainText`. This reads the source, so a new page can't forget. */
class NoRawErrorsTest {
    private val raw = Regex("\\b(e|it|t|ex|err)\\.(message|localizedMessage)\\b|exceptionOrNull\\(\\)\\?\\.message|\\bplain\\(\\)")
    /** Lines that read a message without showing it raw, each with its reason. */
    private val allowed = listOf(
        "parsePairing(text)", // the app's own sentence about the code
        "build().getOrElse", // the schedule form's own checks
        "failed = port to", "failed = d.port to", // only used to pick a sentence, see PreviewTab
        "endWords(e.reason, e.message)", // endWords translates it
        "e.message?.let(::plainText) else e.message", // a finished step's own note
    )

    @Test fun noPageShowsARawError() {
        val dir = File("src/main/java/dev/remotecontrol")
        val found = listOf("ui", "state", "knowledge", "pairing").flatMap { d -> File(dir, d).walk().filter { it.extension == "kt" } }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, l -> if (raw.containsMatchIn(l) && allowed.none { it in l }) "${f.name}:${i + 1} ${l.trim().take(140)}" else null } }
        assertEquals("", found.joinToString("\n"))
    }
}
