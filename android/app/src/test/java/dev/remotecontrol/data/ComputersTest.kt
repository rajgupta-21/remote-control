package dev.remotecontrol.data

import dev.remotecontrol.model.Pairing
import org.junit.Assert.assertEquals
import org.junit.Test

class ComputersTest {
    private fun p(id: String, url: String = "wss://$id.trycloudflare.com/v1", name: String = id) = Pairing(url, "t".repeat(64), name, id)

    @Test fun pairingTheSameComputerAgainReplacesItsAddress() {
        val list = Computers.upsert(emptyList(), p("work", "wss://old.trycloudflare.com/v1"), now = 1)
        val again = Computers.upsert(list, p("work", "wss://new.trycloudflare.com/v1"), now = 2)
        assertEquals(1, again.size)
        assertEquals("wss://new.trycloudflare.com/v1", again[0].pairing.url)
        assertEquals(2L, again[0].lastUsedAt)
    }

    @Test fun mostRecentlyUsedComesFirst() {
        var list = Computers.upsert(emptyList(), p("work"), now = 10)
        list = Computers.upsert(list, p("home"), now = 20)
        assertEquals(listOf("home", "work"), list.map { it.pairing.id })
        list = Computers.touch(list, "work", now = 30, os = "windows")
        assertEquals(listOf("work", "home"), list.map { it.pairing.id })
        assertEquals("windows", list[0].os)
    }

    @Test fun theOldSinglePairingMovesIntoTheListOnce() {
        val legacy = p("work")
        val once = Computers.migrate(emptyList(), legacy)
        assertEquals(listOf("work"), once.map { it.pairing.id })
        assertEquals(once, Computers.migrate(once, legacy))
        assertEquals(emptyList<SavedComputer>(), Computers.migrate(emptyList(), null))
    }

    @Test fun forgetRemovesOnlyThatComputer() {
        val list = Computers.upsert(Computers.upsert(emptyList(), p("work"), 1), p("home"), 2)
        assertEquals(listOf("work"), Computers.forget(list, "home").map { it.pairing.id })
    }

    @Test fun lastUsedReadsLikeAPerson() {
        val now = 10L * 24 * 3_600_000
        assertEquals("just now", Computers.lastUsed(now - 30_000, now))
        assertEquals("last used 5 min ago", Computers.lastUsed(now - 5 * 60_000, now))
        assertEquals("last used 2 h ago", Computers.lastUsed(now - 2 * 3_600_000, now))
        assertEquals("last used 3 d ago", Computers.lastUsed(now - 3 * 24 * 3_600_000, now))
        assertEquals("never used", Computers.lastUsed(0, now))
    }

    @Test fun nicknameIsKeptAcrossRepairingAndBlankRemovesIt() {
        val list = Computers.upsert(emptyList(), p("work", name = "ACCTHNLTW0603-Raj-Gupta"), now = 1)
        val named = Computers.rename(list, "work", "  Work laptop ")
        assertEquals("Work laptop", named.single().nickname)
        assertEquals("Work laptop", Computers.upsert(named, p("work", "wss://new.trycloudflare.com/v1"), now = 2).single().nickname)
        assertEquals(null, Computers.rename(named, "work", " ").single().nickname)
    }
}
