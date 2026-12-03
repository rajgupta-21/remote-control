package dev.remotecontrol.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class BackoffTest {
    @Test fun doublesWithinJitterAndCaps() {
        val b = Backoff(base = 1_000, max = 30_000, jitter = 0.2, random = Random(7))
        val expected = listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L)
        for (e in expected) {
            val v = b.next()
            assertTrue("$v not within 20% of $e", v >= (e * 0.8).toLong() && v <= (e * 1.2).toLong())
            assertTrue(v <= 30_000L * 1.2)
        }
    }

    @Test fun resetStartsOver() {
        val b = Backoff(base = 1_000, max = 30_000, jitter = 0.0)
        b.next(); b.next(); b.next()
        b.reset()
        assertEquals(1_000L, b.next())
    }
}
