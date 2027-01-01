package dev.remotecontrol.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.SerializationException
import java.io.IOException

/*
 * The one place that turns an error into words for the person using the app. Screens never show `e.message` themselves:
 * it can be a stack trace, a git or docker line, an address or an internal name, and sometimes it is empty.
 */

const val SOMETHING_WRONG = "Something went wrong. Try again in a moment."

/** "Couldn't start Docker. Your computer didn't answer in time. Try again." [failed] names what the person was doing. */
fun errorText(failed: String, e: Throwable): String = "${failed.trimEnd('.')}. ${reasonOf(e)}"

/** Only the reason, for a page whose title already says what failed. Always a full sentence, never empty. */
fun reasonOf(e: Throwable): String {
    log(e)
    return when (e) {
        is RcException -> when (e.code) {
            "offline" -> "The app isn't connected to your computer. Check that the computer is on and online."
            "timeout" -> "Your computer didn't answer in time. Try again."
            // rc words these for people: a refusal that can be fixed. Still checked, because some name internal fields.
            in REFUSALS -> if (e.message.orEmpty().startsWith("unknown request")) TOO_OLD else e.message.spoken() ?: known(e.message) ?: if (e.code == "not_found") GONE else SOMETHING_WRONG
            // anything else is an error rc did not expect: translate what we recognise, never show it
            else -> known(e.message) ?: SOMETHING_WRONG
        }
        is TimeoutCancellationException -> TOO_LONG
        is SerializationException -> "Your computer sent something this app can't read. Update the app and rc."
        is IOException -> "The connection was interrupted. Try again."
        else -> SOMETHING_WRONG
    }
}

/**
 * Text that reaches the phone as text (an agent's error, a failed job, run or update). A sentence written for people is kept;
 * a raw error is translated. "Couldn't send your message: <raw>" keeps its first half, so it still says what failed.
 */
fun plainText(raw: String?): String {
    val text = raw?.trim().orEmpty()
    FAILED_THEN_RAW.find(text)?.let { return "${it.groupValues[1]}. ${translate(it.groupValues[2])}" }
    return translate(text)
}

/** The page was left while it was loading. That is not a failure, so nothing is shown. */
fun isCancelled(e: Throwable): Boolean = e is CancellationException && e !is TimeoutCancellationException

private val REFUSALS = setOf("bad_request", "conflict", "not_found", "unsupported")
private const val TOO_OLD = "rc on your computer is too old for this. Update it from the Computer tab."
private const val TOO_LONG = "It took too long. Try again."
private const val GONE = "It is no longer on your computer. Refresh the page."
private val FAILED_THEN_RAW = Regex("^(Couldn't [^:\n]{3,60}): (.+)$", RegexOption.DOT_MATCHES_ALL)

private fun translate(text: String): String = text.spoken() ?: known(text) ?: SOMETHING_WRONG

/** Causes people can do something about, in the words git, docker, npm, Node and the AI tools use for them. The first match wins. */
private val KNOWN: List<Pair<Regex, String>> = listOf(
    "rate.?limit|usage limit|quota|\\b429\\b" to "The AI tool's usage limit is reached. Try again later, or use another tool.",
    "overloaded|API Error|\\b529\\b" to "The connection to the AI service failed. Try again in a moment.",
    "docker daemon|docker engine" to "Docker isn't running on your computer. Start it, then try again.",
    "cloudflared is not installed" to "The secure-link tool isn't installed on your computer. Run rc install there.",
    "publickey|authentication failed|could not read (username|password)|invalid username or" to "Your computer isn't signed in to the Git server. Sign in there, then try again.",
    "ENOSPC|no space left|disk is full" to "Your computer's disk is full. Free some space, then try again.",
    "spawn \\S+ ENOENT|command not found|executable file not found" to "A program this needs isn't installed on your computer.",
    "ENOENT|no such file" to "The file or folder is no longer on your computer.",
    "EACCES|EPERM|permission denied|operation not permitted" to "Your computer doesn't allow access to this file or folder.",
    "port is already allocated|address already in use|EADDRINUSE" to "Another program on your computer already uses this port. Pick another.",
    "pull access denied|manifest unknown|repository does not exist|manifest for .* not found" to "The image couldn't be found. Check its name, or sign in to its registry on your computer.",
    "would be overwritten|commit your changes or stash" to "You have changes that aren't committed. Commit or stash them first.",
    "non-fast-forward|\\[rejected\\]|fetch first" to "The remote branch has newer commits. Pull them first.",
    "merge conflict|CONFLICT \\(|unmerged files|could not apply" to "The changes conflict with each other. Resolve them on your computer first.",
    "index\\.lock|another git process" to "Another Git action is still running. Wait a moment, then try again.",
    "nothing to commit" to "There are no changes to commit.",
    "not a git repository" to "This folder isn't a Git project.",
    "could not resolve host|ENOTFOUND|EAI_AGAIN|ETIMEDOUT|ECONNREFUSED|ECONNRESET|ENETUNREACH|EHOSTUNREACH|network is unreachable|no route to host|fetch failed|git remote" to
        "Your computer couldn't reach the internet, or the service it needs. Check its connection.",
    "timed? ?out|took too long|didn't answer|no tunnel address" to TOO_LONG,
).map { (p, words) -> Regex(p, RegexOption.IGNORE_CASE) to words }

private fun known(raw: String?): String? = raw?.let { r -> KNOWN.firstOrNull { it.first.containsMatchIn(r) }?.second }

/** Signs that a text was written for developers. Text in quotes is a name the person chose, so it is not judged. */
private val TECHNICAL: List<Regex> = listOf(
    Regex("[\\n{}<>]|\\[\\d+]|://"),
    Regex("^\\s*(error|fatal|warning|npm)\\b.*[:!]", RegexOption.IGNORE_CASE),
    Regex("\\b\\w*(Error|Exception)\\b|\\binternal (server )?error\\b", RegexOption.IGNORE_CASE),
    Regex("\\bE[A-Z]{4,}\\b"),
    Regex("\\.\\w{1,4}[(:]\\d+|\\.lock\\b"), // a place in a source file, a lock file
    Regex("\\b(HTTP|status( code)?|exit(ed)?( with)?( code)?|code) ?\\(?-?\\d+", RegexOption.IGNORE_CASE),
    Regex("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b"),
    Regex("\\b[0-9a-f]{12,}\\b|\\b[0-9a-f]{8}-[0-9a-f]{4}-"),
    Regex("\\w+Id\\b|\\bids?\\b"),
    Regex("\\bundefined\\b|\\bnull\\b|\\bNaN\\b|not a function|\\bspawn\\b|\\bstderr\\b"),
    Regex("must be (an? )?(list|string|object|absolute|true or false|text|one of)|\\bunknown (op|request)\\b"),
)
private const val LONGEST_REASON = 240
/** Names that are written in lower case, also at the start of a sentence. */
private val LOWER_NAMES = setOf("rc", "kiro", "kiro-cli", "git", "npm", "gh")

/** This text as a sentence, or null when it isn't fit to be read by a person. */
private fun String?.spoken(): String? {
    val t = this?.trim().orEmpty()
    if (' ' !in t || t.length > LONGEST_REASON) return null // empty, or one word: not a sentence
    val unquoted = t.replace(Regex("[\"“][^\"”]*[\"”]"), "")
    if (TECHNICAL.any { it.containsMatchIn(unquoted) }) return null
    val yours = t.replace("this computer", "your computer")
    val first = if (yours.substringBefore(' ') in LOWER_NAMES) yours else yours.replaceFirstChar { it.uppercase() }
    return if (first.last() in ".!?…") first else "$first."
}

/** The full error, for whoever looks into it with `adb logcat`. Plain JVM tests have no Android log. */
private fun log(e: Throwable) { runCatching { android.util.Log.w("rc", "shown to the user as plain text", e) } }
