package dev.remotecontrol.ui.screens.session.term

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.Script
import dev.remotecontrol.model.ScriptsReply
import dev.remotecontrol.model.TermInfo
import dev.remotecontrol.term.Terminals
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

private class FakeTerm(basic: Boolean = false) : TermSource {
    val calls = mutableListOf<String>()
    override val terminals = Terminals().apply {
        opened(TermInfo("t1", "/p", "npm run dev", "npm run dev", "s1", basic))
        onData("t1", 43, "ready on http://localhost:3000\r\nerr x.ts:12")
    }
    override suspend fun scripts() = ScriptsReply("npm", listOf(Script("dev", "next dev"), Script("test", "vitest")))
    override suspend fun open(cmd: String?): TermInfo { calls += "open $cmd"; return terminals.opened(TermInfo("t2", "/p", cmd, cmd ?: "shell", "s1")).info }
    override suspend fun input(termId: String, data: String) { calls += "input $termId ${data.map { it.code }}" }
    override suspend fun kill(termId: String) { calls += "kill $termId" }
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class TerminalTabTest {
    @get:Rule val rule = createComposeRule()
    private fun waitFor(t: String) = rule.waitUntil(5_000) { rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun codes(s: String) = s.map { it.code }

    @Test fun aScriptShortcutOpensATerminalRunningIt() {
        val f = FakeTerm()
        rule.smallPhone { TerminalTab("s1", onAsk = {}, source = f) }
        waitFor("▶ test")
        rule.onNodeWithText("▶ test").performClick()
        rule.waitUntil(5_000) { "open npm run test" in f.calls }
    }

    @Test fun typingAndSendingWritesTheLineWithEnter() {
        val f = FakeTerm()
        rule.smallPhone { TerminalTab("s1", onAsk = {}, source = f) }
        rule.onNodeWithTag("term-input").performTextInput("ls")
        rule.onNodeWithContentDescription("Send to terminal").performClick()
        rule.waitUntil(5_000) { f.calls.any { it.startsWith("input") } }
        assertEquals("input t1 ${codes("ls\r")}", f.calls.first { it.startsWith("input") })
    }

    @Test fun ctrlThenCSendsInterrupt() {
        val f = FakeTerm()
        rule.smallPhone { TerminalTab("s1", onAsk = {}, source = f) }
        rule.onNodeWithText("Ctrl").performClick()
        rule.onNodeWithTag("term-input").performTextInput("c")
        rule.waitUntil(5_000) { f.calls.any { it.startsWith("input") } }
        assertEquals("input t1 ${codes("\u0003")}", f.calls.first { it.startsWith("input") })
    }

    @Test fun longPressALineToAskTheAgent() {
        var asked = ""
        rule.smallPhone { TerminalTab("s1", onAsk = { asked = it }, source = FakeTerm()) }
        waitFor("err x.ts:12")
        rule.onNodeWithText("err x.ts:12").performTouchInput { longClick() }
        rule.onNodeWithText("Ask").performClick()
        assertEquals("In the terminal (npm run dev):\n```\nerr x.ts:12\n```\n", asked)
    }

    @Test fun basicTerminalsSaySo() {
        rule.smallPhone { TerminalTab("s1", onAsk = {}, source = FakeTerm(basic = true)) }
        rule.onNodeWithText("basic terminal", substring = true).assertIsDisplayed()
        assertTrue(true)
    }
}
