package dev.remotecontrol.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
        // Robolectric routes injected touches in a Dialog window to the scrim; trigger the row's click action directly.
        rule.onNodeWithText("Paper").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        assertEquals(ThemePref.paper, saved?.theme)
    }

    @Test fun lidRowTellsTheTruth() {
        rule.smallPhone {
            SettingsScreen(state(false), NotifyPrefs(), Appearance(), AskBefore.risky, onPair = {}, onNavigate = {}, onNotify = {}, onAppearance = {}, onAskDefault = {})
        }
        rule.onNodeWithText("Keep the lid open while tasks run").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("calm-river.trycloudflare.com · 48 ms").assertIsDisplayed()
    }
}
