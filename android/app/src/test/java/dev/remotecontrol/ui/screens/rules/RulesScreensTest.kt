package dev.remotecontrol.ui.screens.rules

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.net.RcException
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class RulesScreensTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private fun waitForText(t: String) = rule.waitUntil(3_000) { rule.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun waitFor(cond: () -> Boolean) = rule.waitUntil(3_000, cond)

    // ---- the Rules list ----

    @Test fun showsBothScopesAndWhatTheAiRemembered() {
        rule.smallPhone { RulesPane("/p/x", FakeRules(), onOpenRules = {}, onOpenMemory = {}) }
        waitForText("Every project")
        rule.onNodeWithText("This project").assertIsDisplayed()
        rule.onNodeWithText("No rules yet", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Never restart rc").assertIsDisplayed()
        rule.onNodeWithText("feedback").assertIsDisplayed()
    }

    @Test fun addIsOffWhileTheBoxIsBlankThenSendsTheRuleOnce() {
        val src = FakeRules()
        rule.smallPhone { RulesPane("/p/x", src, onOpenRules = {}, onOpenMemory = {}) }
        waitForText("Every project")
        rule.onNodeWithTag("rule-add").assertIsNotEnabled()
        rule.onNodeWithTag("rule-input").performTextInput("never restart the daemon")
        rule.onNodeWithTag("rule-add").performClick()
        waitFor { src.calls.count { it == "list" } == 2 } // reloaded after adding
        assertEquals(listOf("add:never restart the daemon"), src.calls.filter { it.startsWith("add:") })
    }

    @Test fun tappingAScopeOpensItsEditor() {
        var opened: String? = null
        rule.smallPhone { RulesPane("/p/x", FakeRules(), onOpenRules = { opened = it }, onOpenMemory = {}) }
        waitForText("Every project")
        rule.onNodeWithText("Every project").performClick()
        assertEquals("global", opened)
    }

    // ---- the editor ----

    @Test fun saveSendsTheVersionItStartedFrom() {
        val src = FakeRules()
        rule.smallPhone { RuleEditorScreen("global", "/p/x", src, followedBy = listOf("Claude Code", "kiro-cli"), onBack = {}) }
        waitForText("be kind")
        rule.onNodeWithText("kiro-cli").assertIsDisplayed()
        rule.onNodeWithTag("rules-text").performTextReplacement("# Rules\n- be brief\n")
        rule.onNodeWithText("Save").performClick()
        waitFor { src.calls.any { it.startsWith("write:") } }
        assertEquals("write:global:1", src.calls.first { it.startsWith("write:") })
    }

    @Test fun aConflictKeepsYourTextAndOffersReload() {
        val src = FakeRules().apply { writeError = RcException("conflict", "changed") }
        rule.smallPhone { RuleEditorScreen("global", "/p/x", src, followedBy = emptyList(), onBack = {}) }
        waitForText("be kind")
        rule.onNodeWithTag("rules-text").performTextReplacement("mine")
        rule.onNodeWithText("Save").performClick()
        waitForText("This file changed on your computer")
        rule.onNodeWithText("Reload").assertIsDisplayed()
        rule.onNodeWithText("mine").assertIsDisplayed()
    }

    @Test fun backWithUnsavedChangesAsksFirst() {
        var left = 0
        rule.smallPhone { RuleEditorScreen("global", "/p/x", FakeRules(), followedBy = emptyList(), onBack = { left++ }) }
        waitForText("be kind")
        rule.onNodeWithTag("rules-text").performTextReplacement("changed")
        rule.onNodeWithText("changed").assertExists()
        rule.onNodeWithTag("rules-save").assertIsEnabled()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("Discard your changes?").assertExists()
        rule.onNodeWithText("Discard your changes?").assertIsDisplayed()
        rule.onNodeWithText("Keep editing").performClick()
        assertEquals(0, left)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Discard").performClick()
        assertEquals(1, left)
    }

    // ---- a memory ----

    @Test fun deletingAMemoryNamesItAndAsksFirst() {
        val src = FakeRules()
        var closed = 0
        rule.smallPhone { MemoryScreen("/p/x", "never-restart.md", src, onBack = { closed++ }) }
        waitForText("You drive Claude from your phone.")
        rule.onNodeWithTag("memory-delete").performClick()
        rule.onNodeWithText("Delete “Never restart rc”?").assertIsDisplayed()
        rule.onNodeWithText("Delete memory").performClick()
        waitFor { closed == 1 }
        assertTrue("deleteMemory:never-restart.md" in src.calls)
    }
}
