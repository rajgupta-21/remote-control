# Board tools for sessions + boards found from any folder — design

Date: 2026-12-14 · Size: small project (daemon only)

## Intent

Agents that make UI mockups for the user must put them on a Design board **through rc**, not by writing `.rc/boards`
files by hand. Today sessions have no board tools, so an agent wrote board files directly. That skipped version
snapshots, validation and the `board_changed` refresh. Separately, the Design tab only finds boards in "known projects"
(the 10 recent projects plus folders of open sessions), so boards drop out of the list even though their files still exist.

The user's words: rc "should know about the design regardless of their folder path".

## Goals

1. Sessions get board tools on rc's existing MCP server (the one serving the note tools), using the same code paths as the
   phone's board requests.
2. Every folder that has boards stays findable: the Design tab's "all boards" list and opening a board both work for
   any folder rc has ever seen boards in, until those boards are deleted or the folder is gone.
3. Worktree sessions keep their boards in the main project folder, so deleting a worktree never deletes designs.

## Non-goals

- Migrating or re-creating existing boards. The hand-written "Containers – design" board stays as it is.
- An `rc board …` terminal command for CLIs without HTTP MCP (approach B). It may come later.
- Any Android change. The Design tab already asks for `boardList {all: true}`.
- Tools for comment replies, approvals, sharing or board AI.

## Anti-goals

- Agents writing outside their own project. Same rule as notes: read any project, write only your session's project.
- Board tools disappearing when the knowledge graph is off.
- A design big enough to stall the daemon, or one that skips the 5 MB artifact limit.

## Approaches considered

| | Approach | Trade-off | Outcome |
|---|---|---|---|
| A | Board tools on rc's MCP server, calling `Boards` / `artifacts.ts` and the same change broadcast as the phone | Same rules and refresh as the phone; Claude Code today, other CLIs once they speak HTTP MCP | **Chosen** |
| B | `rc board …` CLI that agents run in the shell | Works with any CLI, but needs shell permission per call and HTML through argv/stdin | Later, maybe |
| C | Daemon watches `.rc/boards` and accepts hand-written files | Keeps the fragile path | Ruled out |

## Design

### 1. MCP server always offered; note tools gated inside

- `NotesMcp.serverFor()` returns the server entry **whether or not** the knowledge graph is on.
- Note tools are registered only while the knowledge graph is on. Board tools are always registered.
  Tool lists are built per request, so turning knowledge on or off takes effect on the agent's next tool listing.
- The server name stays `rc-notes`, so existing tool permissions keep working (`mcp__rc-notes__…`). The class may be renamed
  in code (e.g. `RcMcp`), but the wire name doesn't change.
- `MCP_MAX_BODY` grows to fit one design: `max(note limit, DESIGN_HTML_MAX) + 64 KB`, where `DESIGN_HTML_MAX` = 2 MB
  (a single self-contained HTML file; the 5 MB artifact limit still applies to the whole version).

### 2. Which folder a session's boards live in

- **The board home of a session** = its cwd, except rc worktrees (`…/.rc-worktrees/<repo>-<slug>`), which map to the main
  repo's folder. This extends the existing `sessionProject()` logic, which already resolves the main repo via
  `git rev-parse --git-common-dir` but returns only its name. A sibling returns the main repo **path**.
- Writes go to the board home only. Reads accept a `project` argument (a folder name from the board-folder list or known
  projects) and default to the board home.

### 3. The tools

All results are short text (like the note tools). Errors come back as tool errors with a plain message.

| Tool | Input | Does |
|---|---|---|
| `board_list` | `project?` (`"all"` for every folder) | Boards with id, title, frame count, open comments, and project |
| `board_create` | `title` | `Boards.create` in the board home → returns the board id |
| `design_add` | `boardId`, `title`, `html`, `device?` (`phone` default, `tablet`, `desktop`), `frameId?`, `x?`, `y?` | Saves `html` as a new artifact version (`newVersion()` + write `index.html`; kind `screen`; `agent` = the CLI id; `sessionId` attached). Without `frameId`: adds a frame (status `in_review`), auto-placed to the right of the last frame when `x`/`y` are missing. With `frameId`: points that frame at the **next version of its existing artifact** (`newVersion({id})`), so history and comments stay. Returns the frame id and version. |
| `board_link` | `boardId`, `from`, `to`, `label?` | `addLink` op |
| `board_read` | `boardId`, `project?` | Title, frames (id, title, status, device, artifact version), links, and **open comments per frame** (author, text, where), so the agent can act on feedback |

- Every write goes through `Boards.apply` / `Boards.create` and then the same `changedIn(cwd)` broadcast the phone requests
  use, so open Design tabs and client links refresh. `NotesMcp` gets this as an injected callback (`onBoardChanged(cwd, boardId, version)`).
- Board limits (200 frames, 500 links, titles ≤ 200 chars) are enforced by `Boards` as today.
- HTML over `DESIGN_HTML_MAX`, or empty HTML, is refused before anything is written. If writing `index.html` fails after
  `newVersion()`, that version folder is removed, so no empty version is left behind.

### 4. Board-folder list ("regardless of folder path")

- New store `~/.remote-control/board-folders.json` (`store.ts` `{schema, data}`): `{ folders: string[] }` (real paths).
- A folder is added whenever a board is created in it, from the phone (`boardCreate`) or a tool (`board_create`).
  On first start the list is seeded by scanning known projects for `.rc/boards`, so existing boards are covered.
- `acrossProjects()` for **boards** uses known projects ∪ board folders. Folders that no longer exist, or no longer have
  any board, are dropped from the file when the list is next read.
- `projectCwd()` accepts a folder from the board-folder list **for board and comment requests** (`board*`, `comment*`,
  `frameDecision`, `suggestions`, and the design/artifact reads a board frame needs). Terminals and everything else keep
  today's known-projects rule.

### 5. Calls made after the builder check (designer's calls)

- **Comments after an update.** `design_add {frameId}` acts like the phone's "send comments to agent" flow: it calls
  `Boards.markSent` for that frame's open comments and sets the frame back to `in_review`, even if it was `approved` or
  `changes_requested`, because the screen changed. `board_read` lists as open the same comments the phone's flow does
  (`openComments()`: unresolved and not yet sent). Comments that were sent but are still unresolved are shown separately
  as "already handled, waiting for the user". The different meaning of "open" in `Boards.list()` (it only checks resolved)
  already exists today and isn't changed here.
- **rc's own agent sessions don't get board tools.** Design-studio (`startDesign`), Board AI, board build, `commentToTask` and
  `boardApplyTokens` sessions already have their own write flow. Their prompts tell them where to write, and extra tools
  could produce duplicate frames. `CreateSessionOpts` gets a flag (e.g. `boardTools: false`) that those callers set.
  Note tools stay as they are.
- **The `project` argument** accepts a full folder path (as returned by `board_list`) or a folder name. A name that matches
  more than one folder is refused with an error listing the matching paths. `board_list` always returns each board's path.
  Writing tools take no `project`: they always write in the board home, and their reply names that folder.
- **The size limit** is measured in UTF-8 bytes of the HTML: `DESIGN_HTML_MAX` = 2 MB. The MCP body limit allows for the
  worst case of JSON escaping: `2 × max(note limit, DESIGN_HTML_MAX) + 64 KB`. So any HTML under the limit gets through
  and is checked by `design_add` itself, which returns a clear message.

## Constraints

- The running daemon is never restarted by the agent. The tools appear after the user restarts it.
- Same auth as today: a per-session bearer secret; unknown secrets get 401. The port can be reachable through the tunnel.

## Left to the builder

- Exact tool descriptions (they must say when to use them: "when the user asks for a mockup/UI design, put each screen
  on a board with design_add instead of writing files").
- Auto-placement spacing (the phone uses 520 px steps for phone frames).
- Whether `board_read` caps comment text.
- Test layout (`test/notesmcp.test.ts` already drives the MCP server; board tool tests can follow it).
