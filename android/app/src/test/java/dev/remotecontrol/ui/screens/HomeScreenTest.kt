package dev.remotecontrol.ui.screens

import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class HomeScreenTest {
    @get:Rule val rule = createComposeRule()

    private fun sum(id: String, title: String, project: String, st: SessionState) = SessionSummary(
        id = id, title = title, cwd = "/p/$project", project = project, cli = "claude", askBefore = AskBefore.risky, state = st,
        createdAt = "2026-12-04T11:00:00Z", updatedAt = "2026-12-04T11:58:00Z",
    )
    private val state = AppState(
        conn = Conn.Online(48),
        sessions = listOf(
            sum("a", "Fix checkout total rounding", "storefront", SessionState.needs_you),
            sum("b", "Add Stripe webhook handler", "api-gateway", SessionState.working),
            sum("c", "Refactor cart store", "storefront", SessionState.idle),
        ).associate { it.id to SessionUi(it) },
    )

    @Test fun needsYouRowOpensTheSession() {
        var opened = ""
        rule.smallPhone { HomeScreen(state, "/p/storefront", "claude", onOpen = { opened = it }, onNewSession = {}, onNavigate = {}) }
        rule.onNodeWithText("Review").performClick()
        assertEquals("a", opened)
    }

    @Test fun noDuplicateShortcutRow() {
        rule.smallPhone { HomeScreen(state, "/p/storefront", "claude", onOpen = {}, onNewSession = {}, onNavigate = {}) }
        rule.onAllNodesWithText("New session").assertCountEquals(0)
        rule.onAllNodesWithText("Settings").assertCountEquals(1) // the bottom tab only
        rule.onAllNodesWithText("Sessions").assertCountEquals(1)
        rule.onNodeWithText("New task in storefront…").assertIsDisplayed()
    }

    @Test fun quickBarOpensTheNewSessionSheet() {
        var asked = false
        rule.smallPhone { HomeScreen(state, "/p/storefront", "claude", onOpen = {}, onNewSession = { asked = true }, onNavigate = {}) }
        rule.onNodeWithText("New task in storefront…").assertIsDisplayed().performClick()
        assertEquals(true, asked)
    }

    @Test fun sessionsSearchFiltersRows() {
        rule.smallPhone { SessionsScreen(state, onOpen = {}, onNew = {}, onNavigate = {}) }
        rule.onNodeWithTag("sessions-search").performTextInput("cart")
        rule.onAllNodesWithText("Refactor cart store").assertCountEquals(1)
        rule.onAllNodesWithText("Add Stripe webhook handler").assertCountEquals(0)
    }

    @Test fun devServersOnTheLaptopAreListed() {
        val m = dev.remotecontrol.model.Machine("m", "Mac", devServers = listOf(
            dev.remotecontrol.model.DevServer(3000, process = "node", cwd = "/p/storefront", project = "/p/storefront", framework = "next"),
            dev.remotecontrol.model.DevServer(5173, process = "node", fromTerminal = true),
        ))
        rule.smallPhone { HomeScreen(state.copy(machine = m), "/p/storefront", "claude", onOpen = {}, onNewSession = {}, onNavigate = {}) }
        // Home is a lazy list with more sections above now: scroll the list to each row
        val list = rule.onNode(androidx.compose.ui.test.hasScrollToNodeAction())
        list.performScrollToNode(androidx.compose.ui.test.hasText("Previews")); rule.onNodeWithText("Previews").assertIsDisplayed()
        list.performScrollToNode(androidx.compose.ui.test.hasText(":3000 · next")); rule.onNodeWithText(":3000 · next").assertIsDisplayed()
        list.performScrollToNode(androidx.compose.ui.test.hasText(":5173")); rule.onNodeWithText(":5173").assertIsDisplayed()
    }

    @Test fun tappingAPreviewOpensItInThatProjectsSession() {
        val m = dev.remotecontrol.model.Machine("m", "Mac", devServers = listOf(
            dev.remotecontrol.model.DevServer(3000, process = "node", cwd = "/p/storefront", project = "/p/storefront", framework = "next"),
        ))
        val ses = dev.remotecontrol.model.SessionUi(dev.remotecontrol.model.SessionSummary("s9", "Shop", "/p/storefront", "storefront", cli = "claude",
            state = dev.remotecontrol.model.SessionState.idle, createdAt = "2026-12-04T11:00:00Z", updatedAt = "2026-12-04T11:00:00Z"))
        var opened: String? = null
        rule.smallPhone { HomeScreen(state.copy(machine = m, sessions = mapOf("s9" to ses)), null, "claude", onOpen = {}, onNewSession = {}, onNavigate = {},
            laptopSessions = { emptyList() }, onOpenPreview = { opened = it }) }
        val list = rule.onNode(androidx.compose.ui.test.hasScrollToNodeAction())
        list.performScrollToNode(androidx.compose.ui.test.hasText(":3000 · next"))
        rule.onNodeWithText(":3000 · next").performClick()
        org.junit.Assert.assertEquals("s9", opened)
    }

    @Test fun laptopSessionsCanBeResumedFromHome() {
        val online = state.copy(conn = dev.remotecontrol.model.Conn.Online(0))
        var resumed: String? = null
        rule.smallPhone { HomeScreen(online, null, "claude", onOpen = {}, onNewSession = {}, onNavigate = {},
            laptopSessions = { listOf(dev.remotecontrol.model.SessionRow(savedId = "abc", cli = "claude", title = "Fix login", project = "shop")) },
            onResume = { resumed = it }) }
        val list = rule.onNode(androidx.compose.ui.test.hasScrollToNodeAction())
        list.performScrollToNode(androidx.compose.ui.test.hasText("Fix login"))
        rule.onNodeWithText("Fix login").performClick()
        org.junit.Assert.assertEquals("abc", resumed)
    }
}
