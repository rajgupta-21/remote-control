package dev.remotecontrol.ui.screens.board

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.BoardRef
import dev.remotecontrol.model.BoardSummary
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Feature
import dev.remotecontrol.model.Machine
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.net.RcException
import dev.remotecontrol.ui.components.smallPhone
import dev.remotecontrol.ui.screens.design.DesignScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A computer that answers from memory and records what it was asked. */
internal class FakeBoards(var boards: List<BoardSummary> = emptyList()) : BoardsSource {
    override val events = MutableSharedFlow<JsonObject>(extraBufferCapacity = 16)
    val calls = mutableListOf<String>()
    var listGate: CompletableDeferred<Unit>? = null
    var listError: Exception? = null
    var lists = 0
    override suspend fun list(cwd: String): List<BoardSummary> { lists++; listGate?.await(); listError?.let { throw it }; return boards }
    var allBoards: List<BoardSummary> = emptyList()
    override suspend fun listAll(): List<BoardSummary> { calls += "listAll"; return allBoards }
    override suspend fun create(cwd: String, title: String): BoardRef { calls += "create:$cwd:$title"; return BoardRef("new1", title) }
    override suspend fun delete(cwd: String, boardId: String) { calls += "delete:$cwd:$boardId"; boards = boards.filterNot { it.id == boardId } }
    override suspend fun page() = "<html></html>"
    override suspend fun raw(type: String, body: JsonObject, timeoutMs: Long?) = JsonObject(emptyMap())
    override suspend fun addImageFrame(cwd: String, boardId: String, title: String, dataUrl: String): BoardRef { calls += "add:$boardId:$title"; return BoardRef(boardId) }
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class BoardsPaneTest {
    @get:Rule val rule = createComposeRule()
    private val checkout = BoardSummary("b1", "Checkout flow", "2026-12-10T10:00:00Z", frames = 3, openComments = 2)

    private fun waitFor(tag: String) = rule.waitUntil(3_000) { rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForText(t: String) = rule.waitUntil(3_000) { rule.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun pane(src: FakeBoards, opened: MutableList<String> = mutableListOf(), cwd: String? = "/p/shop", online: Boolean = true) {
        rule.smallPhone {
            var creating by remember { mutableStateOf(false) }
            BoardsPane(cwd, online, onOpen = { opened += it.id }, creating = creating, onCreate = { creating = true }, onCreateDone = { creating = false }, source = src)
        }
    }

    // ---- where it lives (feature gating) ----

    @Test fun oldDaemonHasNoBoardsSwitch() {
        rule.smallPhone {
            DesignScreen(AppState(conn = Conn.Unreachable(0, asleepLikely = true), machine = Machine("m", "mac")), lastProject = "/p/shop", onNavigate = {}, onOpenSession = {}, boardsSource = FakeBoards())
        }
        rule.onAllNodesWithTag("design-switch").assertCountEquals(0)
        rule.onAllNodesWithText("Boards").assertCountEquals(0)
    }

    @Test fun boardsSwitchShowsTheProjectsBoards() {
        val f = FakeBoards(listOf(checkout))
        rule.smallPhone {
            DesignScreen(AppState(conn = Conn.Online(10), machine = Machine("m", "mac", features = listOf(Feature.BOARDS))), lastProject = "/p/shop", onNavigate = {}, onOpenSession = {}, boardsSource = f)
        }
        rule.onNodeWithTag("design-switch").assertIsDisplayed()
        rule.onNodeWithText("Boards").performClick()
        waitForText("Checkout flow")
        rule.onNodeWithText("3 frames · 2 open comments", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("new-board").assertIsDisplayed()
    }

    // ---- list states ----

    @Test fun loadingThenList() {
        val f = FakeBoards(listOf(checkout)).apply { listGate = CompletableDeferred() }
        val opened = mutableListOf<String>()
        pane(f, opened)
        waitFor("boards-loading")
        f.listGate!!.complete(Unit)
        waitFor("board-b1")
        rule.onNodeWithText("Checkout flow").performClick()
        assertEquals(listOf("b1"), opened)
    }

    @Test fun emptyStateOffersToCreate() {
        pane(FakeBoards())
        waitFor("boards-empty")
        rule.onNodeWithText("Create a board").performClick()
        waitFor("board-title")
    }

    @Test fun errorStateRetries() {
        val f = FakeBoards(listOf(checkout)).apply { listError = RcException("internal", "Disk is full") }
        pane(f)
        waitFor("boards-error")
        rule.onNodeWithText("Your computer's disk is full. Free some space, then try again.").assertIsDisplayed()
        f.listError = null
        rule.onNodeWithText("Try again").performClick()
        waitFor("board-b1")
    }

    @Test fun offlineSaysToConnect() {
        pane(FakeBoards(listOf(checkout)), online = false)
        waitFor("boards-offline")
    }

    @Test fun boardEventsRefreshTheList() {
        val f = FakeBoards(listOf(checkout))
        pane(f)
        waitFor("board-b1")
        f.boards = listOf(checkout, BoardSummary("b2", "Onboarding", "2026-12-10T11:00:00Z"))
        val before = f.lists
        runBlocking { f.events.emit(RcJson.parseToJsonElement("""{"kind":"board_visitor","boardId":"b1"}""").jsonObject) }
        rule.waitForIdle()
        assertEquals(before, f.lists) // visitors don't change the list
        runBlocking { f.events.emit(RcJson.parseToJsonElement("""{"kind":"board_changed","boardId":"b2","version":1}""").jsonObject) }
        waitFor("board-b2")
    }

    // ---- create and delete ----

    @Test fun createSendsTheNameAndOpensTheBoard() {
        val f = FakeBoards()
        val opened = mutableListOf<String>()
        pane(f, opened)
        rule.onNodeWithText("Create a board").performClick()
        rule.onNodeWithTag("board-title").performTextInput("  Checkout  ")
        rule.onNodeWithTag("board-create").performClick()
        rule.waitUntil(3_000) { opened.isNotEmpty() }
        assertEquals(listOf("create:/p/shop:Checkout"), f.calls)
        assertEquals(listOf("new1"), opened)
    }

    @Test fun deleteNeedsANamedConfirmation() {
        val f = FakeBoards(listOf(checkout))
        pane(f)
        waitFor("board-b1")
        rule.onNodeWithTag("board-delete-b1").performClick()
        rule.onNodeWithText("Delete “Checkout flow”?").assertIsDisplayed()
        assertTrue(f.calls.isEmpty())
        rule.onNodeWithTag("board-delete-confirm").performClick()
        rule.waitUntil(3_000) { f.calls.isNotEmpty() }
        assertEquals(listOf("delete:/p/shop:b1"), f.calls)
        waitFor("boards-empty")
    }

    // ---- request bodies over the raw request ----

    @Test fun requestBoardsSendsTheDocumentedBodies() = runBlocking {
        val sent = mutableListOf<Triple<String, JsonObject, Long?>>()
        val src = RequestBoards(MutableSharedFlow()) { t, b, ms ->
            sent += Triple(t, b, ms)
            RcJson.parseToJsonElement(when (t) {
                "boardList" -> """{"replyTo":1,"ok":true,"boards":[{"id":"b1","title":"A","frames":1}]}"""
                "boardPage" -> """{"replyTo":1,"ok":true,"html":"<p>board</p>"}"""
                "boardDelete" -> """{"replyTo":1,"ok":true}"""
                else -> """{"replyTo":1,"ok":true,"board":{"id":"b9","title":"New"}}"""
            }).jsonObject
        }
        assertEquals("b1", src.list("/p").single().id)
        assertEquals("b9", src.create("/p", "New").id)
        src.delete("/p", "b9")
        assertEquals("<p>board</p>", src.page())
        src.addImageFrame("/p", "b9", "Shot", "data:image/png;base64,AA")
        assertEquals(listOf("boardList", "boardCreate", "boardDelete", "boardPage", "boardApply"), sent.map { it.first })
        assertEquals(RcJson.parseToJsonElement("""{"cwd":"/p","title":"New"}"""), sent[1].second)
        assertEquals(RcJson.parseToJsonElement("""{"cwd":"/p","boardId":"b9"}"""), sent[2].second)
        assertEquals("addFrame", sent[4].second["ops"].toString().let { if ("\"addFrame\"" in it) "addFrame" else it })
        assertEquals(60_000L, sent[4].third)
        assertEquals(null, sent[0].third)
    }

    // ---- every project at once (feature globalLists) ----

    @Test fun allModeListsBoardsFromEveryProjectWithTheirProjectName() {
        val src = FakeBoards().apply { allBoards = listOf(checkout.copy(cwd = "/p/shop", project = "shop"), BoardSummary("b2", "Onboarding", "2026-12-09T10:00:00Z", cwd = "/p/app", project = "app")) }
        rule.smallPhone { BoardsPane(null, true, onOpen = {}, creating = false, onCreate = {}, onCreateDone = {}, source = src, all = true) }
        waitForText("Onboarding")
        rule.onNodeWithText("Checkout flow").assertIsDisplayed()
        rule.onAllNodesWithText("app ·", substring = true).assertCountEquals(1)
        assertEquals(listOf("listAll"), src.calls)
    }

    @Test fun deletingInAllModeUsesTheBoardsOwnProject() {
        val src = FakeBoards().apply { allBoards = listOf(BoardSummary("b2", "Onboarding", "2026-12-09T10:00:00Z", cwd = "/p/app", project = "app")) }
        rule.smallPhone { BoardsPane("/p/shop", true, onOpen = {}, creating = false, onCreate = {}, onCreateDone = {}, source = src, all = true) }
        waitFor("board-delete-b2")
        rule.onNodeWithTag("board-delete-b2").performClick()
        rule.onNodeWithTag("board-delete-confirm").performClick()
        rule.waitUntil(3_000) { src.calls.contains("delete:/p/app:b2") }
    }
}
