package dev.remotecontrol.ui.screens.board

import dev.remotecontrol.net.reasonOf
import dev.remotecontrol.net.errorText
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.BoardPageReply
import dev.remotecontrol.model.BoardRef
import dev.remotecontrol.model.BoardReply
import dev.remotecontrol.model.BoardSummary
import dev.remotecontrol.model.BoardsReply
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.state.BoardBodies
import dev.remotecontrol.state.BoardBridge
import dev.remotecontrol.state.Store
import dev.remotecontrol.state.boardSubtitle
import dev.remotecontrol.state.boardTitleProblem
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.ErrorAction
import dev.remotecontrol.ui.components.ErrorState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** Everything the board screens ask the computer (feature `boards`). Tests pass a fake. */
interface BoardsSource {
    /** Board events as the daemon sent them (`board_*` and `schedule_run`). */
    val events: Flow<JsonObject>
    suspend fun list(cwd: String): List<BoardSummary>
    /** Boards of every project, each with its cwd (feature `globalLists`). */
    suspend fun listAll(): List<BoardSummary> = emptyList()
    suspend fun create(cwd: String, title: String): BoardRef
    suspend fun delete(cwd: String, boardId: String)
    /** The board web page (daemon/web/board.html). */
    suspend fun page(): String
    /** A raw request from the board page; returns the whole reply object, throws [dev.remotecontrol.net.RcException] on failure. */
    suspend fun raw(type: String, body: JsonObject, timeoutMs: Long?): JsonObject
    /** Adds a captured image as a new phone frame. */
    suspend fun addImageFrame(cwd: String, boardId: String, title: String, dataUrl: String): BoardRef
}

/** [BoardsSource] over raw requests: builds the documented bodies ([BoardBodies]) and decodes the replies. */
class RequestBoards(
    override val events: Flow<JsonObject>,
    private val request: suspend (type: String, body: JsonObject, timeoutMs: Long?) -> JsonObject,
) : BoardsSource {
    override suspend fun list(cwd: String) = RcJson.decodeFromJsonElement(BoardsReply.serializer(), request("boardList", BoardBodies.list(cwd), null)).boards
    override suspend fun listAll() = RcJson.decodeFromJsonElement(BoardsReply.serializer(), request("boardList", BoardBodies.listAll(), null)).boards
    override suspend fun create(cwd: String, title: String) = RcJson.decodeFromJsonElement(BoardReply.serializer(), request("boardCreate", BoardBodies.create(cwd, title), null)).board
    override suspend fun delete(cwd: String, boardId: String) { request("boardDelete", BoardBodies.delete(cwd, boardId), null) }
    override suspend fun page() = RcJson.decodeFromJsonElement(BoardPageReply.serializer(), request("boardPage", JsonObject(emptyMap()), null)).html
    override suspend fun raw(type: String, body: JsonObject, timeoutMs: Long?) = request(type, body, timeoutMs)
    /** An image of up to ~1.9 MB travels in the request: give it longer than a normal one. */
    override suspend fun addImageFrame(cwd: String, boardId: String, title: String, dataUrl: String) =
        RcJson.decodeFromJsonElement(BoardReply.serializer(), request("boardApply", BoardBodies.addImageFrame(cwd, boardId, title, dataUrl), BoardBridge.SLOW_TIMEOUT_MS)).board
}

val StoreBoards: BoardsSource by lazy { RequestBoards(Store.boardEvents) { t, b, ms -> Store.request(t, b, ms) } }


/**
 * Design → Boards: the boards of project [cwd] (or of every project when [all]) with frames, open comments and last
 * change; create (in [cwd]) and delete.
 * Refreshes live on board events. Shown only when the computer has [dev.remotecontrol.model.Feature.BOARDS].
 * [creating] opens the "New board" sheet (the Design header's + button); [onCreateDone] closes it.
 */
@Composable
fun BoardsPane(
    cwd: String?,
    online: Boolean,
    onOpen: (BoardSummary) -> Unit,
    creating: Boolean,
    onCreate: () -> Unit,
    onCreateDone: () -> Unit,
    source: BoardsSource = StoreBoards,
    all: Boolean = false,
) {
    var boards by remember(cwd, all) { mutableStateOf<List<BoardSummary>?>(null) }
    var error by remember(cwd, all) { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf<BoardSummary?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun load() {
        try { boards = if (all) source.listAll() else source.list(cwd ?: return); error = null }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (boards == null) error = reasonOf(e) else Store.fail("Couldn't refresh the boards", e) }
    }
    LaunchedEffect(cwd, all, online, attempt) { if (online) load() }
    LaunchedEffect(cwd, all, online, source) {
        if (online) source.events.collect { e -> if (BoardBridge.refreshesList(e)) load() }
    }

    val list = boards
    when {
        cwd == null && !all -> ErrorState("No project yet", "Pick a project above. Boards belong to a project.", Modifier.testTag("boards-noproject"), icon = R.drawable.ic_folder)
        !online && list == null -> ErrorState("Not connected", "Boards live on your computer. Connect to it to see them.", Modifier.testTag("boards-offline"), icon = R.drawable.ic_cloud)
        error != null -> ErrorState("Couldn't load boards", error!!, Modifier.testTag("boards-error"), icon = R.drawable.ic_image,
            primary = ErrorAction("Try again") { error = null; boards = null; attempt++ })
        list == null -> Row(Modifier.fillMaxWidth().padding(Rc.gutter).testTag("boards-loading"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), color = Rc.accentHi, strokeWidth = 2.dp)
            Text("Loading boards…", style = RcType.body13.copy(color = Rc.soft))
        }
        list.isEmpty() -> ErrorState(
            "No boards yet",
            "A board puts your screens side by side with arrows, comments and approvals. Share it with a client for feedback.",
            Modifier.testTag("boards-empty"), icon = R.drawable.ic_image,
            primary = ErrorAction("Create a board", onCreate),
        )
        else -> LazyColumn(Modifier.fillMaxSize().testTag("boards-list")) {
            item { SectionTitle("Boards") }
            item {
                Group {
                    list.forEachIndexed { i, b ->
                        GroupItem(
                            b.title.ifBlank { "Untitled board" }, Modifier.testTag("board-${b.id}"), divider = i > 0,
                            subtitle = listOfNotNull(b.project?.takeIf { all }, boardSubtitle(b.frames, b.openComments, b.updatedAt)).joinToString(" · "),
                            leading = { RcIcon(R.drawable.ic_image, tint = if (b.openComments > 0) Rc.accent else Rc.faint) },
                            trailing = { IconBtn(R.drawable.ic_trash, "Delete ${b.title}", { deleting = b }, Modifier.testTag("board-delete-${b.id}"), tint = Rc.faint) },
                            onClick = { onOpen(b) },
                        )
                    }
                }
            }
            item { Spacer(Modifier.size(24.dp)) }
        }
    }

    if (creating && cwd != null) NewBoardSheet(
        onDismiss = onCreateDone,
        onCreate = { title, done ->
            scope.launch {
                try {
                    val b = source.create(cwd, title)
                    val row = BoardSummary(b.id, b.title.ifBlank { title }, b.updatedAt)
                    boards = listOf(row) + boards.orEmpty().filterNot { it.id == b.id }
                    onCreateDone()
                    onOpen(row)
                } catch (e: CancellationException) { throw e } catch (e: Exception) { done(errorText("Couldn't create the board", e)) }
            }
        },
    )
    deleting?.let { b ->
        var busy by remember(b.id) { mutableStateOf(false) }
        var problem by remember(b.id) { mutableStateOf<String?>(null) }
        RcSheet(onDismiss = { deleting = null }, title = "Delete “${b.title.ifBlank { "Untitled board" }}”?", actions = {
            RcButton("Cancel", ButtonKind.Ghost, Modifier.weight(1f)) { deleting = null }
            RcButton("Delete “${b.title.ifBlank { "board" }.take(24)}”", ButtonKind.Danger, Modifier.weight(1f).testTag("board-delete-confirm"), enabled = !busy && online) {
                val c = b.cwd ?: cwd ?: return@RcButton
                busy = true
                scope.launch {
                    try { source.delete(c, b.id); boards = boards?.filterNot { it.id == b.id }; deleting = null }
                    catch (e: CancellationException) { throw e } catch (e: Exception) { problem = errorText("Couldn't save the change", e) }
                    busy = false
                }
            }
        }) {
            Text("This deletes the board, its ${b.frames} frame${if (b.frames == 1) "" else "s"}, comments and approval history from .rc/boards on your computer. Designs it shows are kept.",
                style = RcType.body13.copy(color = Rc.soft))
            problem?.let { Text(it, style = RcType.small11_5.copy(color = Rc.coral), modifier = Modifier.padding(top = 8.dp).testTag("board-delete-problem")) }
        }
    }
}

/** Name a new board. [onCreate] gets the title and a callback for the daemon's error. */
@Composable
internal fun NewBoardSheet(onDismiss: () -> Unit, onCreate: (String, (String) -> Unit) -> Unit) {
    var title by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    RcSheet(onDismiss, title = "New board", actions = {
        RcButton("Create board", modifier = Modifier.weight(1f).testTag("board-create"), enabled = !busy && title.isNotBlank()) {
            boardTitleProblem(title)?.let { problem = it; return@RcButton }
            busy = true
            onCreate(title.trim()) { e -> problem = e; busy = false }
        }
    }) {
        Text("Name", style = RcType.small11_5, modifier = Modifier.padding(bottom = 6.dp))
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Rc.sunken).padding(12.dp)) {
            if (title.isEmpty()) Text("Checkout flow", style = RcType.body13.copy(color = Rc.faint))
            BasicTextField(title, { title = it; problem = null }, singleLine = true, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent),
                modifier = Modifier.fillMaxWidth().testTag("board-title"))
        }
        problem?.let { Text(it, style = RcType.small11_5.copy(color = Rc.coral), modifier = Modifier.padding(top = 8.dp).testTag("board-create-problem")) }
    }
}
