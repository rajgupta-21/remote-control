package dev.remotecontrol.state

import dev.remotecontrol.model.RcJson
import dev.remotecontrol.model.RuleKind
import dev.remotecontrol.model.Schedule
import dev.remotecontrol.model.ScheduleRule
import dev.remotecontrol.model.ScheduleStep
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class WebhookTest {
    private val secret = "a".repeat(64)

    @Test fun hookUrlIsTunnelSlashHookSlashId() {
        assertEquals("https://abc.trycloudflare.com/hook/s1", hookUrl("https://abc.trycloudflare.com", "s1"))
        assertEquals("https://abc.trycloudflare.com/hook/s1", hookUrl("https://abc.trycloudflare.com/", "s1"))
        assertNull(hookUrl(null, "s1"))
        assertNull(hookUrl(" ", "s1"))
        assertNull(hookUrl("https://abc.trycloudflare.com", null))
    }

    @Test fun webhookTriggerAndRuleWords() {
        assertEquals("Webhook", triggerText("webhook"))
        assertEquals("When its webhook is called", ruleText(Schedule(rule = ScheduleRule(RuleKind.WEBHOOK))))
    }

    private fun ruleJson(r: ScheduleRule) =
        ScheduleBodies.save(Schedule(id = "s1", name = "n", cwd = "/p", cli = "c", steps = listOf(ScheduleStep("x")), rule = r))["schedule"]!!.jsonObject["rule"]!!.jsonObject

    @Test fun savedWebhookRuleKeepsItsSecret() {
        val r = ruleJson(webhookRule(secret))
        assertEquals(JsonPrimitive("webhook"), r["kind"])
        assertEquals(JsonPrimitive(secret), r["secret"])
        assertFalse("rotate" in r)
    }

    @Test fun newWebhookRuleSendsNoSecret() {
        val r = ruleJson(webhookRule(null))
        assertEquals(setOf("kind"), r.keys)
    }

    @Test fun rotateSendsRotateTrueAndNoSecret() {
        val r = ruleJson(rotatedWebhookRule())
        assertEquals(JsonPrimitive("webhook"), r["kind"])
        assertEquals(JsonPrimitive(true), r["rotate"])
        assertFalse("secret" in r)
    }

    @Test fun daemonReplyReadsTheSecret() {
        val s = RcJson.decodeFromString(Schedule.serializer(), """{"id":"s1","name":"n","rule":{"kind":"webhook","secret":"$secret"}}""")
        assertEquals(secret, s.rule.secret)
    }
}
