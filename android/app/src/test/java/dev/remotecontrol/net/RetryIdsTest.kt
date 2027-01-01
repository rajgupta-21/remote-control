package dev.remotecontrol.net

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class RetryIdsTest {
    @Test fun theSameThingAgainKeepsItsIdUntilItArrived() = runBlocking {
        val r = RetryIds()
        val seen = mutableListOf<String>()
        runCatching { r.run("s1", "hello") { seen += it; throw RcException("offline", "") } }
        r.run("s1", "hello") { seen += it }
        assertEquals(seen[0], seen[1])
        r.run("s1", "hello") { seen += it } // it arrived: saying it once more is a new message
        assertNotEquals(seen[1], seen[2])
    }

    @Test fun otherTextOrAnotherSessionIsANewAction() = runBlocking {
        val r = RetryIds()
        val seen = mutableListOf<String>()
        for ((slot, text) in listOf("s1" to "a", "s1" to "b", "s2" to "b")) runCatching { r.run(slot, text) { seen += it; error("lost") } }
        assertEquals(3, seen.toSet().size)
    }
}
