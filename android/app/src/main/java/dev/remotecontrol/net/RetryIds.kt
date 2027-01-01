package dev.remotecontrol.net

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Gives an action an id that stays the same when the person sends the very same thing again after a lost connection. The
 * computer runs an id once, so a prompt that did arrive (only its answer got lost) is not run a second time.
 */
class RetryIds {
    private val open = ConcurrentHashMap<String, Pair<Any, String>>()

    suspend fun <T> run(slot: String, content: Any, action: suspend (id: String) -> T): T {
        val id = open[slot]?.takeIf { it.first == content }?.second ?: UUID.randomUUID().toString()
        open[slot] = content to id
        val r = action(id)
        open.remove(slot)
        return r
    }
}
