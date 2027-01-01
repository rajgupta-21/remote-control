package dev.remotecontrol.ui.screens.session.preview

import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
    var opens = 0
    override suspend fun open(port: Int): PreviewInfo { calls += "open $port"; opens++; return PreviewInfo("p$port", port, "https://x.trycloudflare.com", "c$opens") }
    override suspend fun detail(previewId: String, requestId: String) = NetRecord(requestId, "POST", "/api/cart", 500, resBody = "{\"error\":\"nope\"}")
    override suspend fun replay(previewId: String, requestId: String): NetRecord { calls += "replay $requestId"; return detail(previewId, requestId) }
    override fun terminalLines(termId: String) = listOf("ready on :3000")
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class PreviewTabTest {
    @get:Rule val rule = createComposeRule()
    private fun waitFor(t: String) = rule.waitUntil(5_000) { rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private val web: @androidx.compose.runtime.Composable (PreviewInfo, WebHooks) -> Unit = { p, _ -> Text("WEB ${p.url} ${p.cookie}") }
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
        var asked = ""
        open(f, onAsk = { asked = it })
        rule.onNodeWithText(":3000 · next").performClick()
        waitFor("WEB")
        rule.runOnIdle { f.state.addConsole("p3000", e) }
        waitFor("Boom")
        rule.onNodeWithText("Ask Claude").performClick()
        assertEquals(askConsole(e), asked)
    }

    @Test fun aNetworkRowOpensDetailAndReplays() {
        val f = FakePreview()
        open(f)
        rule.onNodeWithText(":3000 · next").performClick()
        waitFor("WEB")
        rule.runOnIdle { f.state.addNet("p3000", NetSummary("7", "POST", "/api/cart", 500, ms = 12)) }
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

    @Test fun fixReopeningClearsTheOldPreviewsEntries() {
        val f = FakePreview()
        f.state.addNet("p3000", NetSummary("1", "GET", "/old", 200))
        open(f)
        rule.onNodeWithText(":3000 · next").performClick()
        waitFor("WEB")
        rule.onNodeWithText("Network 0").assertIsDisplayed()
    }

    @Test fun fixTwoSessionsOnOnePortUseTheLatestCookie() {
        val f = FakePreview()
        var show by androidx.compose.runtime.mutableStateOf("A")
        rule.smallPhone {
            androidx.compose.foundation.layout.Column {
                androidx.compose.material3.Text("show $show")
                androidx.compose.runtime.key(show) { PreviewTab("sess-$show", "Claude", listOf(next), onAsk = {}, onScreenshot = { _, _ -> }, source = f, webContent = web) }
            }
        }
        rule.onNodeWithText(":3000 · next").performClick()
        waitFor("WEB https://x.trycloudflare.com c1")
        show = "B"
        rule.onNodeWithText(":3000 · next").performClick()
        waitFor("WEB https://x.trycloudflare.com c2")
        show = "A"
        waitFor("WEB https://x.trycloudflare.com c2")
    }

    // ---- Add to board (feature `boards`) ----

    private class Boards : dev.remotecontrol.ui.screens.board.BoardsSource {
        val calls = mutableListOf<String>()
        override val events = kotlinx.coroutines.flow.MutableSharedFlow<kotlinx.serialization.json.JsonObject>()
        override suspend fun list(cwd: String) = listOf(dev.remotecontrol.model.BoardSummary("b1", "Checkout flow", frames = 2)).also { calls += "list:$cwd" }
        override suspend fun create(cwd: String, title: String) = dev.remotecontrol.model.BoardRef("x")
        override suspend fun delete(cwd: String, boardId: String) {}
        override suspend fun page() = ""
        override suspend fun raw(type: String, body: kotlinx.serialization.json.JsonObject, timeoutMs: Long?) = body
        override suspend fun addImageFrame(cwd: String, boardId: String, title: String, dataUrl: String): dev.remotecontrol.model.BoardRef {
            calls += "add:$cwd:$boardId:$title:${dataUrl.startsWith("data:image/png;base64,")}"; return dev.remotecontrol.model.BoardRef(boardId)
        }
    }

    private fun openWithBoards(boardCwd: String?, b: Boards, capture: () -> android.graphics.Bitmap?) {
        val f = FakePreview()
        rule.smallPhone {
            PreviewTab(java.util.UUID.randomUUID().toString(), "Claude", listOf(next), onAsk = {}, onScreenshot = { _, _ -> }, source = f,
                webContent = { p, h -> h.capture = capture; Text("WEB ${p.url}") }, boardCwd = boardCwd, boards = b)
        }
        rule.onNodeWithText(":3000 · next").performClick()
        waitFor("WEB https://x.trycloudflare.com")
    }

    @Test fun addToBoardIsHiddenWithoutTheFeature() {
        openWithBoards(null, Boards()) { null }
        rule.onAllNodesWithContentDescription("Add to board").assertCountEquals(0)
    }

    @Test fun addToBoardSendsTheCapturedPageToTheChosenBoard() {
        val b = Boards()
        openWithBoards("/p/storefront", b) { android.graphics.Bitmap.createBitmap(40, 80, android.graphics.Bitmap.Config.ARGB_8888) }
        rule.onNodeWithContentDescription("Add to board").performClick()
        waitFor("Checkout flow")
        assertEquals(listOf("list:/p/storefront"), b.calls)
        rule.onNodeWithText("Checkout flow").performClick()
        waitFor("as a new frame")
        assertEquals("add:/p/storefront:b1:Screen from :3000:true", b.calls.last())
    }

    @Test fun aFailedCaptureSaysSo() {
        openWithBoards("/p/storefront", Boards()) { null }
        rule.onNodeWithContentDescription("Add to board").performClick()
        waitFor("Couldn't capture the page")
    }

    @Test fun captureIsAPngDataUrl() {
        val url = captureDataUrl(android.graphics.Bitmap.createBitmap(20, 20, android.graphics.Bitmap.Config.ARGB_8888))
        assertEquals(true, url?.startsWith("data:image/png;base64,"))
    }

    @Test fun turningThePhoneGivesThePageTheScreenAndKeepsIt() {
        val f = FakePreview()
        var made = 0
        var turned by androidx.compose.runtime.mutableStateOf(false)
        val counted: @androidx.compose.runtime.Composable (PreviewInfo, WebHooks) -> Unit = { _, _ -> androidx.compose.runtime.remember { ++made }; Text("WEB page") }
        rule.smallPhone { PreviewTab("turn-me", "Claude", listOf(next), onAsk = {}, onScreenshot = { _, _ -> }, source = f, webContent = counted, wide = turned, turned = turned, onTurn = { turned = it }) }
        rule.onNodeWithText(":3000 · next").performClick()
        waitFor("WEB page")
        rule.onNodeWithContentDescription("Landscape").assertIsDisplayed().performClick()
        rule.onNodeWithText("WEB page").assertIsDisplayed()
        rule.onAllNodesWithText("Console", substring = true).assertCountEquals(0)
        rule.onNodeWithContentDescription("Turn back").assertIsDisplayed().performClick()
        waitFor("Console")
        assertEquals("the page is not loaded again", 1, made)
    }
}
