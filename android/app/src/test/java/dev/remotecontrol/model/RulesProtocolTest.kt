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
}
