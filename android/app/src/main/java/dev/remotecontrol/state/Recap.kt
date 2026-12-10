package dev.remotecontrol.state

import dev.remotecontrol.model.Feature
import dev.remotecontrol.model.Machine
import dev.remotecontrol.model.RecapItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant

// "While you were away" on Home (feature `recap`): optional information, so every failure just shows nothing.

/** How long the app must have been away before a recap is asked for. */
val RECAP_AWAY: Duration = Duration.ofMinutes(10)

/** The `since` to ask about: [lastForeground] (ISO) when the app was away at least [RECAP_AWAY], else null. */
fun recapSince(lastForeground: String?, now: Instant): String? {
    val t = lastForeground?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
    return if (Duration.between(t, now) >= RECAP_AWAY) t.toString() else null
}

fun recapBody(since: String): JsonObject = buildJsonObject { put("since", since) }

/** Needing-you first; otherwise the daemon's order is kept. */
fun sortRecap(items: List<RecapItem>): List<RecapItem> = items.sortedByDescending { it.needsYou }

/** Plain words for a session state name. */
fun recapStateWords(state: String, needsYou: Boolean = false): String = if (needsYou) "Needs you" else when (state) {
    "working", "starting" -> "Still working"
    "needs_you" -> "Needs you"
    "done" -> "Finished"
    "idle" -> "Idle"
    "error" -> "Stopped with an error"
    "ended" -> "Ended"
    else -> state.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

private fun count(n: Int, one: String) = "$n $one${if (n == 1) "" else "s"}"

/** "3 prompts · 12 tool calls · 4 files". */
fun recapCounts(i: RecapItem): String = "${count(i.prompts, "prompt")} · ${count(i.toolCalls, "tool call")} · ${count(i.filesChanged, "file")}"

/**
 * Decides when to ask for a recap and holds the answer for Home.
 * [onForeground] notes a return after ≥ 10 minutes away; [maybeFetch] asks once the computer is connected and
 * offers feature `recap`. Errors and an old daemon give an empty list (nothing shown), never a crash.
 */
class RecapController(private val fetch: suspend (since: String) -> List<RecapItem>) {
    private val _items = MutableStateFlow<List<RecapItem>>(emptyList())
    val items: StateFlow<List<RecapItem>> = _items
    @Volatile private var pending: String? = null

    /** The app is back on screen; [lastForeground] is when it last left (ISO, from Prefs). */
    fun onForeground(lastForeground: String?, now: Instant = Instant.now()) {
        recapSince(lastForeground, now)?.let { pending = it }
    }

    /** Asks the computer when a recap is waiting and it is connected; without the feature the waiting recap is dropped. */
    suspend fun maybeFetch(machine: Machine?, online: Boolean) {
        if (machine == null || !online) return
        val since = take() ?: return
        if (!machine.has(Feature.RECAP)) return
        _items.value = try { sortRecap(fetch(since)) }
            catch (e: CancellationException) { synchronized(this) { if (pending == null) pending = since }; throw e }
            catch (e: Exception) { emptyList() }
    }

    @Synchronized private fun take(): String? = pending.also { pending = null }

    fun dismiss() { _items.value = emptyList() }
}
