package dev.remotecontrol.ui.screens.session.preview

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.DevServer
import dev.remotecontrol.model.NetRecord
import dev.remotecontrol.model.NetSummary
import dev.remotecontrol.model.PreviewInfo
import dev.remotecontrol.preview.ConsoleEntry
import dev.remotecontrol.preview.PreviewState
import dev.remotecontrol.preview.askConsole
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

private class FakePreview : PreviewSource {
    val calls = mutableListOf<String>()
    override val state = PreviewState()
    override suspend fun open(port: Int): PreviewInfo { calls += "open $port"; return PreviewInfo("p$port", port, "https://x.trycloudflare.com", "c") }
    override suspend fun detail(previewId: String, requestId: String) = NetRecord(requestId, "POST", "/api/cart", 500, resBody = "{\"error\":\"nope\"}")
    override suspend fun replay(previewId: String, requestId: String): NetRecord { calls += "replay $requestId"; return detail(previewId, requestId) }
    override fun terminalLines(termId: String) = listOf("ready on :3000")
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class PreviewTabTest {
    @get:Rule val rule = createComposeRule()
    private fun waitFor(t: String) = rule.waitUntil(5_000) { rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private val web: @androidx.compose.runtime.Composable (PreviewInfo, WebHooks) -> Unit = { p, _ -> Text("WEB ${p.url}") }
    private val next = DevServer(3000, process = "node", project = "/p/storefront", framework = "next")

    private fun open(f: FakePreview, servers: List<DevServer> = listOf(next), onAsk: (String) -> Unit = {}) {
        rule.smallPhone { PreviewTab(java.util.UUID.randomUUID().toString(), "Claude", servers, onAsk = onAsk, onScreenshot = { _, _ -> }, source = f, webContent = web) }
    }

    @Test fun nothingRunningSaysWhereToStartIt() {
        open(FakePreview(), servers = emptyList())
        rule.onNodeWithText("Nothing is running on your laptop", substring = true).assertIsDisplayed()
    }

    @Test fun openingADevServerShowsThePage() {
        val f = FakePreview()
        open(f)
        rule.onNodeWithText(":3000 · next").performClick()
        waitFor("WEB https://x.trycloudflare.com")
        assertEquals(listOf("open 3000"), f.calls)
    }

    @Test fun aConsoleErrorCanBeSentToTheAgent() {
        val f = FakePreview()
        val e = ConsoleEntry("error", "Boom", stack = "at x")
        f.state.addConsole("p3000", e)
        var asked = ""
        open(f, onAsk = { asked = it })
        rule.onNodeWithText(":3000 · next").performClick()
        waitFor("Boom")
        rule.onNodeWithText("Ask Claude").performClick()
        assertEquals(askConsole(e), asked)
    }

    @Test fun aNetworkRowOpensDetailAndReplays() {
        val f = FakePreview()
        f.state.addNet("p3000", NetSummary("7", "POST", "/api/cart", 500, ms = 12))
        open(f)
        rule.onNodeWithText(":3000 · next").performClick()
        waitFor("WEB")
        rule.onNodeWithText("Network", substring = true).performClick()
        rule.onNodeWithText("/api/cart").performClick()
        waitFor("nope")
        rule.onNodeWithText("Replay").performClick()
        rule.waitUntil(5_000) { "replay 7" in f.calls }
    }

    @Test fun serverTabShowsTerminalOutputOrExplains() {
        val f = FakePreview()
        open(f, servers = listOf(next, DevServer(5173, process = "node", framework = "vite", fromTerminal = true, termId = "t1")))
        rule.onNodeWithText(":5173 · vite").performClick()
        waitFor("WEB")
        rule.onNodeWithText("Server").performClick()
        waitFor("ready on :3000")
    }
}
