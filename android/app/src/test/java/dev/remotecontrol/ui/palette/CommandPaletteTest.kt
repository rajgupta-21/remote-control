package dev.remotecontrol.ui.palette

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

private class FakePalette(override val online: Boolean = true) : PaletteSource {
    override suspend fun sessions(q: String) = listOf(SessionHit("old1", "Refactor cart store", "/p/shop", "…the cart store is messy", savedId = "acp-9"))
    override suspend fun files(sessionId: String, q: String) = listOf("src/lib/cart.ts")
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class CommandPaletteTest {
    @get:Rule val rule = createComposeRule()
    private fun waitFor(t: String) = rule.waitUntil(5_000) { rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private val state = AppState(sessions = mapOf("s1" to SessionUi(SessionSummary(id = "s1", title = "Fix checkout total", cwd = "/p/shop", project = "shop", cli = "claude", askBefore = AskBefore.risky, state = SessionState.idle, createdAt = "", updatedAt = ""))))

    private fun open(sessionId: String?, src: PaletteSource = FakePalette(), onAction: (PaletteAction) -> Unit = {}) =
        rule.smallPhone { CommandPalette(state, sessionId, onDismiss = {}, onAction = onAction, source = src) }

    @Test fun actionsForTheOpenSession() {
        var got: PaletteAction? = null
        open("s1", onAction = { got = it })
        rule.onNodeWithTag("palette-input").performTextInput("git")
        rule.onNodeWithText("Open Git repository").performClick()
        assertEquals(PaletteAction.OpenTab("s1", "git"), got)
    }

    @Test fun sessionsMatchLocallyAndOnTheComputer() {
        var got: PaletteAction? = null
        open(null, onAction = { got = it })
        rule.onNodeWithTag("palette-input").performTextInput("checkout")
        rule.onNodeWithText("Fix checkout total").performClick()
        assertEquals(PaletteAction.OpenSession("s1"), got)
        rule.onNodeWithTag("palette-input").performTextInput(" cart")
        waitFor("Refactor cart store")
    }

    @Test fun aPastSessionHitCarriesItsAgentIdSoItCanBeResumed() {
        var got: PaletteAction? = null
        open(null, onAction = { got = it })
        rule.onNodeWithTag("palette-input").performTextInput("cart")
        waitFor("Refactor cart store")
        rule.onNodeWithText("Refactor cart store").performClick()
        assertEquals(PaletteAction.OpenSession("old1", savedId = "acp-9"), got)
    }

    @Test fun filesInTheCurrentSession() {
        var got: PaletteAction? = null
        open("s1", onAction = { got = it })
        rule.onNodeWithTag("palette-input").performTextInput("cart")
        waitFor("cart.ts")
        rule.onNodeWithText("cart.ts").performClick()
        assertEquals(PaletteAction.OpenFile("s1", "src/lib/cart.ts"), got)
    }

    @Test fun offlineSearchesSaySoButActionsWork() {
        open(null, src = FakePalette(online = false))
        rule.onNodeWithTag("palette-input").performTextInput("set")
        rule.onNodeWithText("Settings").assertIsDisplayed()
        waitFor("offline")
    }
}
