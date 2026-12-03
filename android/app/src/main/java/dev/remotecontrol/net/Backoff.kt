package dev.remotecontrol.net

import dev.remotecontrol.constants.Constants
import kotlin.math.min
import kotlin.random.Random

/** Exponential reconnect delay with ± jitter, capped. */
class Backoff(
    private val base: Long = Constants.BACKOFF_BASE_MS,
    private val max: Long = Constants.BACKOFF_MAX_MS,
    private val jitter: Double = Constants.BACKOFF_JITTER,
    private val random: Random = Random.Default,
) {
    private var attempt = 0

    fun next(): Long {
        val raw = min(max, base shl min(attempt, 20))
        attempt++
        if (jitter == 0.0) return raw
        val j = 1.0 + (random.nextDouble() * 2 - 1) * jitter
        return (raw * j).toLong()
    }

    fun reset() { attempt = 0 }
}
