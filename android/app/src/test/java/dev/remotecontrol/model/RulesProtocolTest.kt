package dev.remotecontrol.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RulesProtocolTest {
    @Test fun decodesRulesList() {
        val json = """{"global":{"path":"/h/.claude/CLAUDE.md","exists":true,"sections":["Response Style","Database Safety"],"mtime":1700},
            "project":{"path":"/p/x/CLAUDE.md","exists":false},
            "memories":[{"file":"never-restart.md","name":"Never restart rc","description":"cuts you off","type":"feedback"}]}"""
        val r = RcJson.decodeFromString(RulesList.serializer(), json)
        assertEquals(listOf("Response Style", "Database Safety"), r.global.sections)
        assertFalse(r.project.exists)
        assertEquals("feedback", r.memories.single().type)
    }

    /** A real ext4 version (whole ms after the daemon floors it) and the save reply's optional warning. */
    @Test fun decodesRealVersionsAndASaveWarning() {
        val r = RcJson.decodeFromString(RulesText.serializer(), """{"path":"/h/.claude/CLAUDE.md","text":"x","mtime":1794552020136}""")
        assertEquals(1794552020136L, r.mtime)
        val w = RcJson.decodeFromString(RulesWriteReply.serializer(), """{"mtime":1794552020137,"warning":"saved, but kiro's copy couldn't be written"}""")
        assertEquals(1794552020137L, w.mtime)
        assertEquals("saved, but kiro's copy couldn't be written", w.warning)
    }
}
