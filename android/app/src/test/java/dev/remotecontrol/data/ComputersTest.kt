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

    @Test fun aNewAddressFromTheComputerReplacesTheOldOneAndNothingElseDoes() {
        val relay = dev.remotecontrol.model.RelayRoute("https://rc-relay.someone.workers.dev", "k".repeat(64))
        val old = p("work")
        assertEquals("wss://new-name.trycloudflare.com/v1", Computers.withRoutes(old, "https://new-name.trycloudflare.com", null).url)
        assertEquals(relay, Computers.withRoutes(old, null, relay).relay)
        assertEquals("the tunnel is down for a moment", old, Computers.withRoutes(old, null, null))
        assertEquals(old, Computers.withRoutes(old, "javascript:alert(1)", relay.copy(url = "http://relay.example.com")))
        assertEquals("an old daemon doesn't mention the relay", relay, Computers.withRoutes(old.copy(relay = relay), "https://x.trycloudflare.com", null).relay)
    }

    @Test fun aComputerThatSealsTheTunnelStaysThatWay() {
        val old = Pairing("wss://a.trycloudflare.com/v1", "ab".repeat(32), "Mac", "m")
        val seals = Computers.withRoutes(old, null, null, seals = true)
        assertEquals(true, seals.sealed)
        assertEquals("an answer without the feature changes nothing", true, Computers.withRoutes(seals, "https://b.trycloudflare.com", null, seals = false).sealed)
    }

    @Test fun theOneTimeCodeIsForgottenOnceWeAreConnectedButTheKeyStays() {
        val p = p("work").copy(key = "k", code = "c")
        assertEquals("c", Computers.withRoutes(p, null, null).code)
        val after = Computers.withRoutes(p, null, null, known = true)
        assertEquals(null, after.code)
        assertEquals("k", after.key)
    }
}
