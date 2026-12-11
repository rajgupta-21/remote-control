package dev.remotecontrol.model

import kotlinx.serialization.Serializable

// Design boards (features `boards`, `boardShare`, `boardAi`; docs/protocol.md "## Boards"). The board itself is drawn by
// the board web page (daemon/web/board.html) in a WebView, so the app only needs the list and a few reply shapes.

/** One row of `boardList`. [updatedAt] is ISO time. */
@Serializable data class BoardSummary(
    val id: String, val title: String = "", val updatedAt: String = "", val frames: Int = 0, val openComments: Int = 0,
    /** The board's project folder and its name, set when listed across every project (`{all: true}`). */
    val cwd: String? = null, val project: String? = null,
)
@Serializable data class BoardsReply(val boards: List<BoardSummary> = emptyList())

/** The part of a `Board` the app reads (`boardCreate` → `{board}`, `boardApply` → `{board}`). */
@Serializable data class BoardRef(val id: String, val title: String = "", val updatedAt: String = "", val version: Int = 0)
@Serializable data class BoardReply(val board: BoardRef)

/** `boardPage` → the board web page. */
@Serializable data class BoardPageReply(val html: String = "")
