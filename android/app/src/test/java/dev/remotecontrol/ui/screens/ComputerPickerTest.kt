package dev.remotecontrol.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.data.SavedComputer
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Pairing
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class ComputerPickerTest {
    @get:Rule val rule = createComposeRule()
    private val work = SavedComputer(Pairing("wss://w.trycloudflare.com/v1", "t".repeat(64), "Work laptop", "work"), lastUsedAt = 1)

    @Test fun retryIsNotFailedByTheOldUnreachableState() {
        var conn by mutableStateOf<Conn>(Conn.Unreachable(since = 0, asleepLikely = false))
        var chosen = 0
        var dismissed = false
        rule.smallPhone { ComputerPicker(listOf(work), conn, activeId = "work", onChoose = { chosen++ }, onPairNew = {}, onDismiss = { dismissed = true }) }
        rule.onNodeWithText("Work laptop").performClick()
        rule.waitForIdle()
        assertEquals(1, chosen)
        rule.onNodeWithText("Connecting…").assertIsDisplayed()
        rule.onAllNodesWithText("Can't reach it — is it asleep?").assertCountEquals(0)
        conn = Conn.Connecting
        rule.waitForIdle()
        conn = Conn.Online(40)
        rule.waitForIdle()
        assertTrue(dismissed)
    }

    @Test fun aRealFailureAfterConnectingSaysSo() {
        var conn by mutableStateOf<Conn>(Conn.Unpaired)
        rule.smallPhone { ComputerPicker(listOf(work), conn, activeId = "work", onChoose = {}, onPairNew = {}, onDismiss = {}) }
        rule.onNodeWithText("Work laptop").performClick()
        conn = Conn.Connecting
        rule.waitForIdle()
        conn = Conn.Unreachable(since = 0, asleepLikely = false)
        rule.onNodeWithText("Can't reach it — is it asleep?").assertIsDisplayed()
    }
}
