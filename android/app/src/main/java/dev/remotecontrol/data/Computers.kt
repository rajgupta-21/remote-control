package dev.remotecontrol.data

import dev.remotecontrol.model.Pairing
import kotlinx.serialization.Serializable

/** A paired computer remembered on this phone. [os] is learned from the daemon's hello. */
@Serializable
data class SavedComputer(val pairing: Pairing, val lastUsedAt: Long = 0, val os: String? = null, val nickname: String? = null) {
    /** What the app calls this computer: your nickname, else the name it paired with. */
    val label: String get() = nickname ?: pairing.name
}

/** Pure list operations for the saved computers (newest use first, one entry per computer id). */
object Computers {
    fun upsert(list: List<SavedComputer>, p: Pairing, now: Long): List<SavedComputer> {
        val old = list.firstOrNull { it.pairing.id == p.id }
        return sorted(list.filter { it.pairing.id != p.id } + SavedComputer(p, now, old?.os, old?.nickname))
    }

    fun touch(list: List<SavedComputer>, id: String, now: Long, os: String? = null): List<SavedComputer> =
        sorted(list.map { if (it.pairing.id == id) it.copy(lastUsedAt = now, os = os ?: it.os) else it })

    /** The same pairing with the addresses the computer just reported; anything unusable or missing keeps the old one. */
    fun withRoutes(p: Pairing, tunnelUrl: String?, relay: dev.remotecontrol.model.RelayRoute?, seals: Boolean = false, /** we are connected: the one-time code has done its work */ known: Boolean = false): Pairing {
        val url = tunnelUrl?.takeIf { it.startsWith("https://") }?.let { "wss://" + it.removePrefix("https://").trimEnd('/') + dev.remotecontrol.constants.Constants.WS_PATH }
            ?.takeIf { dev.remotecontrol.pairing.tunnelOk(it) }
        return p.copy(url = url ?: p.url, relay = relay?.takeIf { dev.remotecontrol.pairing.relayOk(it) } ?: p.relay, sealed = p.sealed || seals, code = if (known) null else p.code)
    }

    fun forget(list: List<SavedComputer>, id: String): List<SavedComputer> = list.filter { it.pairing.id != id }

    /** A nickname kept on this phone only; blank removes it. */
    fun rename(list: List<SavedComputer>, id: String, name: String?): List<SavedComputer> =
        list.map { if (it.pairing.id == id) it.copy(nickname = name?.trim()?.ifEmpty { null }) else it }

    /** Older app versions stored a single pairing; bring it into the list (once). */
    fun migrate(list: List<SavedComputer>, legacy: Pairing?): List<SavedComputer> =
        if (legacy == null || list.any { it.pairing.id == legacy.id }) list else sorted(list + SavedComputer(legacy, 0))

    fun lastUsed(at: Long, now: Long): String {
        if (at <= 0) return "never used"
        val min = (now - at) / 60_000
        return when {
            min < 1 -> "just now"
            min < 60 -> "last used $min min ago"
            min < 24 * 60 -> "last used ${min / 60} h ago"
            else -> "last used ${min / (24 * 60)} d ago"
        }
    }

    private fun sorted(l: List<SavedComputer>) = l.sortedByDescending { it.lastUsedAt }
}
