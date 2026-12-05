package dev.remotecontrol.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class ReconnectScreenTest {
    @get:Rule val rule = createComposeRule()

    @Test fun addressChangedOffersANewScan() {
        var scans = 0
        rule.smallPhone { ReconnectScreen("MacBook Pro", lastSeenMs = 12 * 60_000L, reason = ReconnectReason.AddressGone, onScan = { scans++ }, onRetry = {}) }
        rule.onNodeWithText("Can't reach MacBook Pro").assertIsDisplayed()
        rule.onNodeWithText("Scan new code").performClick()
        assertEquals(1, scans)
        rule.onNodeWithText("Tasks keep running on the computer while you're away.").assertIsDisplayed()
    }

    @Test fun rejectedSaysPairAgain() {
        rule.smallPhone { ReconnectScreen("MacBook Pro", lastSeenMs = null, reason = ReconnectReason.Rejected, onScan = {}, onRetry = {}) }
        rule.onNodeWithText("This phone isn't paired with MacBook Pro anymore. Run rc pair on the computer and scan the code.").assertIsDisplayed()
    }
}
