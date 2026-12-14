# Board tools for sessions Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Sessions create and update Design boards through rc's MCP server, and boards are found from any folder that has them.

**Architecture:** A small `BoardFolders` store remembers every folder with boards; `server.ts` uses it for listing and for
the `projectCwd` check on board requests. Board tools live in a new `boardmcp.ts`, registered on the existing per-request
`McpServer` in `notesmcp.ts`, and call `Boards` / `artifacts.ts` plus an injected change callback (the same `changedIn`
broadcast the phone requests use). Sessions carry a `boardTools` flag so rc's own design / Board AI sessions don't get them.

**Tech Stack:** Node 22 + TypeScript (run directly, `node --test`), `@modelcontextprotocol/sdk`, `zod`.

**Spec:** `docs/superpowers/specs/2026-12-14-session-board-tools-design.md`

## Global Constraints

- MCP server wire name stays `rc-notes`.
- `DESIGN_HTML_MAX = 2 * 1024 * 1024` (UTF-8 bytes of the HTML). `MCP_MAX_BODY = 2 * max(KNOWLEDGE_NOTE_BYTES + 0, DESIGN_HTML_MAX) + 64 * 1024`.
- Writes only in the caller's board home; reads in any board folder or known project.
- Board store file: `~/.remote-control/board-folders.json` via `store.ts` (`{schema: 1, data: {folders: string[]}}`).
- Tests must use `tempDir()` with an existing prefix from `TEMP_PREFIXES` (or add the new prefix there).
- The daemon is never restarted by the implementer.

## Review Focus

- A `project` name matching two folders → error listing both paths (Task 3 test `project name ambiguity`).
- `design_add` with a `frameId` from another board or a non-html frame → clear error, nothing written (Task 3 test `bad frameId`).
- `design_add` HTML just over 2 MB, multi-byte characters → refused by the tool, not the transport (Task 3 test `size limit`).
- Board folder deleted from disk → silently dropped from the list, no crash in `boardList all` (Task 1 test `prunes gone folders`).
- Worktree session → board lands in the main repo folder (Task 2 test `boardHome maps worktrees`).

---

### Task 1: Board-folder store and server wiring

**Files:**
- Create: `daemon/src/boardfolders.ts`
- Modify: `daemon/src/server.ts` (boardList all, boardCreate, projectCwd), `daemon/src/constants/index.ts` (`BOARD_FOLDERS_FILE = 'board-folders.json'`)
- Test: `daemon/test/boardfolders.test.ts`

**Interfaces:**
- Produces: `class BoardFolders { constructor(file: string); add(dir: string): void; list(): string[] /* real paths that still have .rc/boards with ≥1 board; prunes others and saves */; seed(dirs: string[]): void /* adds those with boards */ }`
- Produces (server.ts, local): `boardFolders: BoardFolders`, `boardProjects(): string[]` = known ∪ `boardFolders.list()`; `projectCwd(m, {boards: true})` accepts those.

- [ ] **Step 1: Failing tests** — `add then list returns the real path`; `list prunes gone folders` (rm the folder → `[]`, file rewritten); `list drops folders whose boards were all deleted`; `seed only adds folders with boards`; `survives a corrupt file` (returns `[]`).
- [ ] **Step 2:** `node --test test/boardfolders.test.ts` → fails (module missing).
- [ ] **Step 3:** Implement with `readStore`/`writeStore`; "has boards" = `new Boards(dir).list().length > 0`.
- [ ] **Step 4:** Wire in `server.ts`: create at `join(rcHome(), BOARD_FOLDERS_FILE)`, `seed(knownProjects())` once at start; `boardCreate` calls `add(cwd)`; `boardList {all}` uses `boardProjects()`; board/comment/frameDecision/suggestions/boardExport/design-read handlers call `projectCwd(m, {boards: true})`.
- [ ] **Step 5:** Add a server test: a board folder not in recent projects appears in `boardList {all:true}` and `boardGet` on it succeeds. Run `npm test` → all pass.
- [ ] **Step 6:** Commit `daemon: remember every folder with boards`.

### Task 2: MCP server always offered; board home; body limit

**Files:**
- Modify: `daemon/src/notesmcp.ts`, `daemon/src/constants/index.ts` (`DESIGN_HTML_MAX`)
- Test: `daemon/test/notesmcp.test.ts`

**Interfaces:**
- Produces: `boardHome(cwd: string): string` (worktree → main repo path via `git rev-parse --path-format=absolute --git-common-dir` dirname; else `cwd`); `sessionProject(cwd)` = `basename(boardHome(cwd))`.
- Produces: `serverFor(sessionKey: string, cwd: string, o?: { boardTools?: boolean }): object[]` — always one entry; `Caller` gains `home: string; boardTools: boolean`.
- Produces: `NotesMcp` constructor gains optional third arg `boards?: BoardToolDeps` (defined in Task 3).

- [ ] **Step 1:** Change the test `serverFor: [] while the knowledge graph is off` to: one entry while off; note tools absent from `listTools()` while off and present when on. Add `boardHome maps worktrees to the main repo` and `MCP_MAX_BODY fits a 2 MB design after JSON escaping` (`>= 2 * DESIGN_HTML_MAX`).
- [ ] **Step 2:** Run → fails.
- [ ] **Step 3:** Implement; register note tools only when `this.k.enabled`.
- [ ] **Step 4:** `node --test test/notesmcp.test.ts` → pass.
- [ ] **Step 5:** Commit `daemon: offer rc's MCP server even with the knowledge graph off`.

### Task 3: Board tools

**Files:**
- Create: `daemon/src/boardmcp.ts`
- Modify: `daemon/src/notesmcp.ts` (call `registerBoardTools` when `caller.boardTools && this.boards`)
- Test: `daemon/test/boardmcp.test.ts`

**Interfaces:**
- Produces: `type BoardToolDeps = { folders(): string[]; changed(cwd: string, boardId: string, version?: number): void; added(cwd: string): void }`
- Produces: `registerBoardTools(s: McpServer, caller: { home: string; cli?: string; sessionId?: string }, d: BoardToolDeps): void` registering `board_list`, `board_create`, `design_add`, `board_link`, `board_read` as in the spec.
- Produces: `resolveFolder(project: string | undefined, home: string, folders: string[]): string` — path or unique basename; throws listing paths when ambiguous, "No boards folder called …" when none.

- [ ] **Step 1: Failing tests** (via the MCP client, like `notesmcp.test.ts`):
  - `board_create then board_list shows it with its path`; `changed` and `added` called with the home.
  - `design_add adds an html frame in_review, auto-placed right of the last frame (x += 520)`; artifact `index.html` equals the HTML; meta `agent` set.
  - `design_add with frameId makes the next version of the same artifact`, marks that frame's open comments sent, status back to `in_review`.
  - `bad frameId` (unknown / wireframe frame) → `isError`, no new artifact version folder left.
  - `size limit`: HTML of `DESIGN_HTML_MAX + 1` bytes (use `'é'` repeated) → `isError` naming 2 MB; empty HTML → `isError`.
  - `board_link` adds a link; unknown frame → error.
  - `board_read` lists frames and open comments; sent-but-unresolved listed under "already handled".
  - `project name ambiguity`: two folders named `app` → error containing both paths; full path works.
  - `writes stay in the board home`: `board_create` from a worktree caller lands in the main repo.
- [ ] **Step 2:** Run → fails.
- [ ] **Step 3:** Implement. `design_add`: validate size/empty → `newVersion()` → write `index.html` (on failure `rmSync` the version dir and drop it from meta) → `apply` addFrame or (`frameId`) `markSent(boardId, frameId, version)`; call `changed`.
- [ ] **Step 4:** Run → pass.
- [ ] **Step 5:** Commit `daemon: board tools for sessions`.

### Task 4: Session flag and server wiring

**Files:**
- Modify: `daemon/src/types/daemon.ts` (`CreateSessionOpts.boardTools?: boolean`), `daemon/src/sessions.ts` (`SessionMcp.serverFor(key, cwd, o?)`, store flag on `Sess`, pass on create/resume/revive), `daemon/src/server.ts` (pass `BoardToolDeps`; `boardTools: false` in `startDesign`, Board AI `start`, `commentToTask`, `boardApplyTokens`), `docs/protocol.md` (board-folder list; MCP tools note)
- Test: `daemon/test/sessions.test.ts`

- [ ] **Step 1:** Failing test `boardTools: false reaches serverFor on create and on revive` using a stub `SessionMcp` and the fake agent with http MCP caps.
- [ ] **Step 2:** Run → fails. **Step 3:** Implement. **Step 4:** `npm test` and `node_modules/.bin/tsc -p .` → clean.
- [ ] **Step 5:** Commit `daemon: keep board tools out of rc's own design sessions`.
