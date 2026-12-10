package dev.remotecontrol.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateProtocolTest {
    private fun event(json: String) = (parseFrame("""{"type":"event","sessionId":null,"seq":0,"event":$json}""") as Inbound.EventIn).frame

    @Test fun updateProgressDecodesEveryField() {
        val f = event("""{"kind":"update_progress","step":"restart","ok":true,"to":"b2c3d4e"}""")
        assertNull(f.sessionId)
        assertEquals(Event.UpdateProgress("restart", ok = true, message = null, to = "b2c3d4e"), f.event)
    }

    @Test fun updateProgressStepStartHasNoOk() {
        val e = event("""{"kind":"update_progress","step":"typecheck"}""").event as Event.UpdateProgress
        assertEquals("typecheck", e.step)
        assertNull(e.ok)
    }

    @Test fun updateProgressFailureCarriesTheMessage() {
        val e = event("""{"kind":"update_progress","step":"done","ok":false,"message":"typecheck failed: x.ts(3,1)","extra":1}""").event as Event.UpdateProgress
        assertEquals(false, e.ok)
        assertEquals("typecheck failed: x.ts(3,1)", e.message)
    }

    @Test fun updateInfoDecodesAndDefaults() {
        val r = parseFrame("""{"replyTo":3,"ok":true,"current":"a1b2c3d","latest":"f00ba47","branch":"origin/main","behind":2,"ahead":0,
            "commits":[{"sha":"f00ba47","subject":"Fix the lid timer"},{"sha":"e1e1e1e","subject":"Add rc update"}],"dirty":false,"busy":true,"restartable":true}""") as Inbound.Reply
        val i = r.decode(UpdateInfo.serializer())
        assertEquals(2, i.behind)
        assertEquals("Fix the lid timer", i.commits.first().subject)
        assertTrue(i.busy)
        val bare = (parseFrame("""{"replyTo":4,"ok":true,"current":"a1b2c3d"}""") as Inbound.Reply).decode(UpdateInfo.serializer())
        assertEquals(0, bare.behind)
        assertFalse(bare.dirty)
        assertTrue(bare.restartable)
    }

    @Test fun machineVersionAndFeatureAreOptional() {
        val old = RcJson.decodeFromString(Machine.serializer(), """{"id":"m","name":"Mac"}""")
        assertNull(old.version)
        assertFalse(old.has(Feature.UPDATE))
        val new = RcJson.decodeFromString(Machine.serializer(), """{"id":"m","name":"Mac","features":["update"],"version":{"package":"0.4.0","commit":"a1b2c3d"}}""")
        assertEquals(DaemonVersion("0.4.0", "a1b2c3d"), new.version)
        assertTrue(new.has(Feature.UPDATE))
    }
}
