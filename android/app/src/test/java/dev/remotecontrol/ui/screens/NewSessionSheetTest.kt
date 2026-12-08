package dev.remotecontrol.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.CliInfo
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class NewSessionSheetTest {
    @get:Rule val rule = createComposeRule()

    private val clis = listOf(
        CliInfo("kiro", "kiro-cli", installed = true, version = "3.8.1", loggedIn = true),
        CliInfo("claude", "Claude Code", installed = true, loggedIn = true),
        CliInfo("codex", "Codex", installed = false),
    )

    @Test fun startNeedsAProject() {
        rule.smallPhone { NewSessionSheet(null, clis, "claude", AskBefore.risky, onDismiss = {}, onBrowse = {}, onStarted = {}) }
        rule.onNodeWithTag("start-session").assertIsNotEnabled()
    }

    @Test fun longTaskTextKeepsStartOnScreen() {
        val long = (1..100).joinToString("\n") { "line $it of a very detailed task description" }
        rule.smallPhone { NewSessionSheet("/p/storefront", clis, "claude", AskBefore.risky, initialTask = long, onDismiss = {}, onBrowse = {}, onStarted = {}) }
        rule.onNodeWithTag("start-session").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun onlyInstalledToolsAreOffered() {
        rule.smallPhone { NewSessionSheet("/p/storefront", clis, "claude", AskBefore.risky, onDismiss = {}, onBrowse = {}, onStarted = {}) }
        rule.onNodeWithText("Claude Code").assertIsDisplayed()
        rule.onAllNodesWithText("Codex").assertCountEquals(0)
    }

    @Test fun typedTaskSurvivesRotation() {
        val restore = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        restore.setContent { dev.remotecontrol.ui.theme.RcTheme { NewSessionSheet("/p/storefront", clis, "claude", AskBefore.risky, onDismiss = {}, onBrowse = {}, onStarted = {}) } }
        rule.onNodeWithText("Optional — first message to the agent…").performTextInput("fix the tax rounding")
        restore.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("fix the tax rounding").assertExists() // restored (the field can sit below the fold of the small test window)
    }

    @Test fun nameIsSentSeparatelyFromTheTask() {
        var got: NewSessionArgs? = null
        rule.smallPhone { NewSessionSheet("/p/storefront", clis, "claude", AskBefore.risky, onDismiss = {}, onBrowse = {}, onStarted = {}, start = { a -> got = a; "s1" }) }
        rule.onNodeWithTag("session-name").performTextInput("Tax rounding")
        rule.onNodeWithTag("start-session").performClick()
        rule.waitUntil(3_000) { got != null }
        assertEquals("Tax rounding", got!!.title)
        assertEquals("", got!!.task)
    }
}
