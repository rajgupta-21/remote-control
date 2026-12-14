package dev.remotecontrol.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onAllNodesWithTag
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.data.Appearance
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.AwakeStatus
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Machine
import dev.remotecontrol.model.NotifyPrefs
import dev.remotecontrol.model.TunnelStatus
import dev.remotecontrol.ui.components.smallPhone
import dev.remotecontrol.ui.theme.ThemePref
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class SettingsScreenTest {
    @get:Rule val rule = createComposeRule()

    private fun state(lid: Boolean) = AppState(
        conn = Conn.Online(48),
        machine = Machine("m", "MacBook Pro", os = "wsl", awake = AwakeStatus(false, lid, "powercfg"), tunnel = TunnelStatus("https://calm-river.trycloudflare.com", true)),
    )

    @Test fun choosingPaperSavesTheTheme() {
        var saved: Appearance? = null
        rule.smallPhone {
            SettingsScreen(state(true), NotifyPrefs(), Appearance(), AskBefore.risky, onPair = {}, onNavigate = {}, onNotify = {}, onAppearance = { saved = it }, onAskDefault = {})
        }
        rule.onNodeWithText("Theme").performScrollTo().performClick()
        rule.onNodeWithText("Paper").performClick()
        assertEquals(ThemePref.paper, saved?.theme)
    }

    @Test fun lidRowTellsTheTruth() {
        rule.smallPhone {
            val st = state(false).let { it.copy(machine = it.machine!!.copy(awake = AwakeStatus(holding = true, lidProtected = false, method = "powercfg"))) }
            SettingsScreen(st, NotifyPrefs(), Appearance(), AskBefore.risky, onPair = {}, onNavigate = {}, onNotify = {}, onAppearance = {}, onAskDefault = {})
        }
        rule.onNodeWithText("doesn't allow it", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("calm-river.trycloudflare.com · 48 ms").assertIsDisplayed()
    }

    private fun lidRow(awake: AwakeStatus) {
        rule.smallPhone {
            val st = state(true).let { it.copy(machine = it.machine!!.copy(awake = awake)) }
            SettingsScreen(st, NotifyPrefs(), Appearance(), AskBefore.risky, onPair = {}, onNavigate = {}, onNotify = {}, onAppearance = {}, onAskDefault = {})
        }
    }

    @Test fun lidProtectedSaysReachable() {
        lidRow(AwakeStatus(holding = true, lidProtected = true, method = "powercfg", reason = "protected"))
        rule.onNodeWithText("On · stays reachable with the lid closed").performScrollTo().assertIsDisplayed()
    }

    @Test fun lidRefusedShowsTheReason() {
        lidRow(AwakeStatus(holding = true, lidProtected = false, method = "pmset", reason = "refused", detail = "The lid rule isn't installed"))
        rule.onNodeWithText("On, but not protected: The lid rule isn't installed").performScrollTo().assertIsDisplayed()
    }

    @Test fun lidTimedOutSaysPaused() {
        lidRow(AwakeStatus(holding = false, lidProtected = false, method = "powercfg", reason = "timed_out", lidTimeoutMin = 30))
        rule.onNodeWithText("Paused · no phone for 30 min. Resumes when you connect.").performScrollTo().assertIsDisplayed()
    }

    @Test fun lidTimeoutChoiceShowsOnlyWhenTheDaemonSupportsIt() {
        var picked: Int? = -1
        rule.smallPhone {
            val st = state(true).let { it.copy(machine = it.machine!!.copy(awake = AwakeStatus(true, true, "powercfg", reason = "protected"), features = listOf("lidTimeout"))) }
            SettingsScreen(st, NotifyPrefs(), Appearance(), AskBefore.risky, onPair = {}, onNavigate = {}, onNotify = {}, onAppearance = {}, onAskDefault = {}, onLidTimeout = { picked = it })
        }
        rule.onNodeWithText("Keep awake after you leave").performScrollTo().assertIsDisplayed()
        // Robolectric lays this long screen out oddly (see ledger); trigger the segment's own click action.
        rule.onNodeWithText("30m").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        assertEquals(30, picked)
    }

    @Test fun lidTimeoutHiddenOnOlderDaemon() {
        lidRow(AwakeStatus(holding = true, lidProtected = true, method = "powercfg", reason = "protected"))
        rule.onAllNodesWithText("Keep awake after you leave").assertCountEquals(0)
    }

    @Test fun lidOffSaysItSleeps() {
        lidRow(AwakeStatus(holding = false, lidProtected = false, method = "powercfg", lidWanted = false, reason = "off"))
        rule.onNodeWithText("Off — sleeps when the lid closes; runs only while it's open").performScrollTo().assertIsDisplayed()
    }

    @Test fun closeLidProtectionIsAChoice() {
        var chosen: Boolean? = null
        rule.smallPhone {
            SettingsScreen(state(true), NotifyPrefs(), Appearance(), AskBefore.risky, onPair = {}, onNavigate = {}, onNotify = {}, onAppearance = {}, onAskDefault = {}, onLid = { chosen = it })
        }
        rule.onNodeWithTag("lid-switch").performScrollTo().performClick()
        assertEquals(false, chosen)
    }

    private fun software(features: List<String>, version: dev.remotecontrol.model.DaemonVersion?) {
        rule.smallPhone {
            val st = state(true).let { it.copy(machine = it.machine!!.copy(features = features, version = version)) }
            SettingsScreen(st, NotifyPrefs(), Appearance(), AskBefore.risky, onPair = {}, onNavigate = {}, onNotify = {}, onAppearance = {}, onAskDefault = {},
                updateSheet = { androidx.compose.material3.Text("update sheet open") }, onUpdateClosed = {})
        }
    }

    /** Containers' one entry point: Settings → Computer, only when the computer's rc offers it. */
    @Test fun containersRowOnlyWithTheFeature() {
        var opened = false
        var features by androidx.compose.runtime.mutableStateOf(emptyList<String>())
        rule.smallPhone {
            val st = state(true).let { it.copy(machine = it.machine!!.copy(features = features)) }
            SettingsScreen(st, NotifyPrefs(), Appearance(), AskBefore.risky, onPair = {}, onNavigate = {}, onNotify = {}, onAppearance = {}, onAskDefault = {}, onContainers = { opened = true })
        }
        rule.onAllNodesWithTag("containers-entry").assertCountEquals(0)
        rule.runOnIdle { features = listOf(dev.remotecontrol.model.Feature.CONTAINERS) }
        rule.onNodeWithTag("containers-entry").performClick()
        assertTrue(opened)
    }

    @Test fun softwareHiddenOnOlderDaemon() {
        software(emptyList(), null)
        rule.onAllNodesWithText("Computer software").assertCountEquals(0)
        rule.onAllNodesWithText("Check for updates").assertCountEquals(0)
    }

    @Test fun versionWithoutUpdateFeatureShowsOnlyTheVersion() {
        software(emptyList(), dev.remotecontrol.model.DaemonVersion("0.4.0", "a1b2c3d"))
        rule.onNodeWithText("0.4.0 · a1b2c3d").performScrollTo().assertIsDisplayed()
        rule.onAllNodesWithText("Check for updates").assertCountEquals(0)
    }

    @Test fun updateFeatureShowsVersionAndOpensTheSheet() {
        software(listOf("update"), dev.remotecontrol.model.DaemonVersion("0.4.0", "a1b2c3d"))
        rule.onNodeWithText("0.4.0 · a1b2c3d").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("check-updates").performScrollTo().performClick()
        rule.onNodeWithText("update sheet open").assertExists()
    }

    @Test fun versionTextSkipsMissingParts() {
        assertEquals("0.4.0", versionText(dev.remotecontrol.model.DaemonVersion("0.4.0")))
        assertEquals("a1b2c3d", versionText(dev.remotecontrol.model.DaemonVersion("", "a1b2c3d")))
        assertEquals(null, versionText(dev.remotecontrol.model.DaemonVersion("")))
    }
}
