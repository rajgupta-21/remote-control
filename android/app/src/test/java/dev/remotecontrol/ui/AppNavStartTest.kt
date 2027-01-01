package dev.remotecontrol.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.ui.theme.RcTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Opening the app from a session notification. The session is unknown here, so its page says "Session not found". */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class AppNavStartTest {
    @get:Rule val rule = createComposeRule()

    private fun waitForSessionPage() =
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Session not found").fetchSemanticsNodes().isNotEmpty() }

    @Test fun aNotificationOpensItsSession() {
        rule.setContent { RcTheme { AppNav(startSession = "from-a-notification") } }
        waitForSessionPage()
        rule.onNodeWithText("Session not found").assertIsDisplayed()
    }

    @Test fun rotatingThePhoneDoesNotOpenTheSessionASecondTime() {
        val restore = StateRestorationTester(rule)
        restore.setContent { RcTheme { AppNav(startSession = "from-a-notification") } }
        waitForSessionPage()
        restore.emulateSavedInstanceStateRestore()
        waitForSessionPage()
        rule.onNodeWithText("Back to sessions").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Session not found").assertDoesNotExist()
    }
}
