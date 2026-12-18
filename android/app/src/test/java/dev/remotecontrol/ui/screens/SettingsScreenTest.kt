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
            SettingsScreen(state(true), NotifyPrefs(), Appearance(), AskBefore.risky, onPair = {}, onBack = {}, onNotify = {}, onAppearance = { saved = it }, onAskDefault = {})
        }
        rule.onNodeWithText("Theme").performScrollTo().performClick()
        rule.onNodeWithText("Paper").performClick()
        assertEquals(ThemePref.paper, saved?.theme)
    }

    @Test fun onlyAppSections() {
        rule.smallPhone { SettingsScreen(state(true), NotifyPrefs(), Appearance(), AskBefore.risky, onPair = {}, onBack = {}, onNotify = {}, onAppearance = {}, onAskDefault = {}) }
        listOf("Notify me when", "Look & feel", "Agent defaults", "Computers", "About").forEach { rule.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
        listOf("Keep awake", "Containers", "Coding tools").forEach { rule.onAllNodesWithText(it).assertCountEquals(0) }
    }
}
