# Knowledge graph — written notes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let the user (phone, Obsidian) and Claude sessions (MCP tools) create Markdown notes with `[[links]]` that appear in the knowledge graph, with personal projects the AI can only read.

**Architecture:** Written notes are `.md` files under `<vault>/<project>/`, the source of truth. A new daemon module scans and parses them (mtime cache) and merges them into the extracted graph (`graph.json`) at read time. Writes go through one daemon module, used by the phone's WebSocket requests and by an HTTP MCP endpoint that every rc session gets. The phone adds an editor and actions on the existing Knowledge screens, all behind feature flag `notes`.

**Tech Stack:** Daemon: Node ≥ 22.18 TypeScript (run directly, `node --test`), `@modelcontextprotocol/sdk` 1.32 + `zod` 4 (both already in `node_modules`, add to `dependencies`). Android: Kotlin, Jetpack Compose, kotlinx.serialization, JUnit.

**Spec:** `docs/superpowers/specs/2026-12-12-knowledge-graph-written-notes-design.md` (extends `2026-12-11-knowledge-graph-design.md`).

## Global Constraints

- Never restart, reinstall or `rc update` the running daemon; never run `rc start`. The user drives this session through rc.
- Order: Android tasks (1–4) before daemon tasks (5–9).
- New APK + old daemon: no `notes` in `machine.features` → no notes UI at all. Old APK + new daemon: `knowledgeGraph` without `notes: true` → no `note` nodes, no `links` edges.
- Vault path = existing `settings.vault.path` (default `~/rc-knowledge`, must resolve inside `$HOME` via `vaultDir()`). Written notes work whenever `settings.enabled`, regardless of `vault.enabled`; `vault.enabled` now only controls the export of extracted nodes, which moves to `<vault>/_rc/`.
- Note id: `written:<path relative to vault, forward slashes>`; ghost id: `ghost:<project>/<lowercased title>`. Node type `note`; edge kind `links`. Note colour `#7CC4F5`; ghosts drawn at 40% opacity, dashed outline.
- Personal project = folder containing `.rcproject.json` with `{"personal": true}`. The AI may read personal notes, never write them.
- Skipped when scanning: `_rc/`, `.rc-trash/`, any dot-folder. Caps: 5,000 notes (`KNOWLEDGE_NODES_MAX`); file > 256 KB (`KNOWLEDGE_NOTE_BYTES`) is a node but its links are not parsed. Summary = first ~200 chars of the body with front matter and Markdown syntax stripped.
- Deletes and overwritten conflict versions go to `<vault>/.rc-trash/<project>/<title> <yyyyMMdd-HHmmss>.md`; trash older than 30 days is pruned at daemon start.
- Titles pass through `safeName()` (`daemon/src/knowledgevault.ts`); the phone mirrors it to warn before saving.
- Refused AI write text: `"<project>" is the user's personal notes project; you can read it but not change it.`
- Chat line for a blocked file write: `Blocked: personal notes are read-only for the AI`.
- Settings copy for personal projects: "The AI can read these notes. rc blocks its note tools from changing them, and blocks file edits it asks permission for. In 'Accept edits' or 'Bypass permissions' mode, file edits are not blocked."
- Conflict copy on phone: "This note was also changed on the computer. The other version is in the trash folder."
- Android build in WSL: `cd android && JAVA_HOME=$HOME/.local/jdk-21 ./gradlew -Dorg.gradle.java.home=$HOME/.local/jdk-21 :app:testDebugUnitTest --console=plain -q`; run `:app:assembleDebug` as a separate command. Daemon: `cd daemon && npm test` and `node_modules/.bin/tsc -p .`.

## Review Focus

1. **Path escape through names:** a project or title like `../x`, `a/b`, `.rc-trash` or an absolute path must never read or write outside `<vault>/<project>/`, or into `_rc/` and `.rc-trash/`. Pinned in Task 6.
2. **Same title in two projects, and case:** `[[Setup]]` from project A resolves to A's "Setup" even when B also has one; on case-insensitive filesystems "setup.md" vs "Setup.md" must not create two notes. Pinned in Task 5 (resolution) and Task 6 (case-insensitive taken check).
3. **Notes edited in Obsidian between scans:** a file whose content changed but whose mtime didn't (fast edits, coarse mtime on WSL drvfs) must still be re-read; size is part of the cache key, plus a content hash on save. Pinned in Task 5.
4. **Empty or huge vaults:** vault folder missing → empty notes list, no error, no folder created by a read; > 5,000 files → first 5,000 by path, no crash. Pinned in Task 5.
5. **Rename into an existing title / rename relinking with aliases:** `[[Old|shown text]]` keeps its alias after rename; renaming onto a taken title is refused with nothing changed. Pinned in Task 6.

---

### Task 1: Android — wire types, bodies and source for notes

**Files:**
- Modify: `android/app/src/main/java/dev/remotecontrol/model/Knowledge.kt`, `model/Protocol.kt` (Feature), `knowledge/Knowledge.kt` (KnowledgeBodies, typeLabel/typePlural), `knowledge/KnowledgeSource.kt`
- Test: `android/app/src/test/java/dev/remotecontrol/knowledge/KnowledgeTest.kt`

**Interfaces:**
- Produces:
  - `KType.NOTE = "note"`; `KType.ALL` gains `NOTE` last. `typeLabel(NOTE) = "Note"`, `typePlural(NOTE) = "My notes"`.
  - `KNode` gains `personal: Boolean = false`, `ghost: Boolean = false`.
  - `Feature.NOTES = "notes"`.
  - `@Serializable data class NotesProject(val name: String, val personal: Boolean = false, val notes: Int = 0)`, `NotesProjectsReply(val projects: List<NotesProject> = emptyList())`
  - `@Serializable data class NoteDoc(val id: String, val title: String, val project: String, val body: String = "", val mtime: Long = 0, val hash: String = "", val personal: Boolean = false)`
  - `NoteSaveReply(val id: String, val mtime: Long = 0, val hash: String = "", val conflict: Boolean = false)`, `NoteRenameReply(val id: String, val relinked: Int = 0)`, `NoteIdReply(val id: String)`, `NoteDraftReply(val body: String = "")`, `NameReply(val name: String)`
  - `KnowledgeSource` adds: `graph(project: String? = null, notes: Boolean = false)` (replaces the 1-arg form), `projects(): List<NotesProject>`, `createProject(name: String): String`, `readNote(id: String): NoteDoc`, `saveNote(project: String, title: String, body: String, id: String? = null, baseMtime: Long? = null, baseHash: String? = null): NoteSaveReply`, `renameNote(id: String, title: String): NoteRenameReply`, `deleteNote(id: String)`, `keepNote(nodeId: String, project: String? = null): String`, `draftNote(project: String, title: String, body: String, prompt: String): String`
  - Request names exactly as the spec's protocol table: `notesProjects`, `notesCreateProject`, `noteRead`, `noteSave`, `noteRename`, `noteDelete`, `noteKeep`, `noteDraft`; `knowledgeGraph` gets `notes: true` only when asked. `noteKeep` sends `project` only when given (topics). `noteDraft` timeout `GRAPH_TIMEOUT_MS`.

- [ ] **Step 1: Write failing tests** in `KnowledgeTest`:
  - `notesBodies` — `KnowledgeBodies.graph("rc", notes = true)` == `{"project":"rc","notes":true}`; `graph(null, false)` == `{}`; `saveNote("My learning","Coroutines","x", id=null, baseMtime=null, baseHash=null)` == `{"project":"My learning","title":"Coroutines","body":"x"}`; with id/base values all keys present; `keepNote("topic:x", null)` == `{"nodeId":"topic:x"}`.
  - `decodesNoteNodes` — decoding `{"nodes":[{"id":"written:rc/A.md","type":"note","label":"A","personal":true},{"id":"ghost:rc/b","type":"note","label":"B","ghost":true}],"edges":[{"from":"written:rc/A.md","to":"ghost:rc/b","kind":"links"}]}` yields `personal`/`ghost` true and edge kind `links`.
  - `requestKnowledgeSendsNoteRequests` — a fake `request` lambda records `(type, body)`; calling each new source method records the request names above.
- [ ] **Step 2: Run** the Android unit tests (command in Global Constraints). Expected: compile FAIL on the missing names.
- [ ] **Step 3: Implement** the Produces list. Bodies live in `KnowledgeBodies` (`graph(project, notes)`, `saveNote(...)`, `noteId(id)`, `rename(id, title)`, `createProject(name)`, `keepNote(nodeId, project)`, `draft(project,title,body,prompt)`). Update existing callers of `graph(project)` to pass `notes = state.machine?.has(Feature.NOTES) == true`.
- [ ] **Step 4: Run** tests. Expected: PASS.
- [ ] **Step 5: Commit** `android: notes wire types and requests`.

### Task 2: Android — pure editor helpers

**Files:**
- Create: `android/app/src/main/java/dev/remotecontrol/knowledge/NoteText.kt`
- Test: `android/app/src/test/java/dev/remotecontrol/knowledge/NoteTextTest.kt`

**Interfaces:**
- Produces:
  - `fun linkQuery(text: String, cursor: Int): String?` — the text after the last unclosed `[[` before `cursor` on the same line (no `]]`, no newline between); null otherwise.
  - `fun linkSuggestions(g: KGraph, query: String, project: String?, limit: Int = 8): List<String>` — distinct labels of non-ghost nodes containing `query` case-insensitively; current-project nodes first, then prefix matches before substring matches, then alphabetical.
  - `fun insertLink(text: String, cursor: Int, title: String): Pair<String, Int>` — replaces the open `[[query` with `[[title]]`; returns new text and cursor after `]]`.
  - `fun safeTitle(title: String): String` — exact port of daemon `safeName()` (same regex, 100-char cap, `"note"` fallback).
  - `fun noteLinks(body: String): List<String>` — targets of `[[T]]` / `[[T|alias]]` in order (used for the Note screen's tappable body).

- [ ] **Step 1: Write failing tests:** `linkQuery("see [[Disp", 10) == "Disp"`; `linkQuery("[[A]] b", 7) == null`; `linkQuery("[[a\nb", 5) == null`; `insertLink("see [[Disp", 10, "Dispatchers") == ("see [[Dispatchers]]" to 19)`; `safeTitle(" a/b ") == "a-b"` and `safeTitle("") == "note"` and a 150-char title has length 100; `linkSuggestions` ordering case with nodes in two projects; `noteLinks("[[A]] and [[B|bee]]") == listOf("A","B")`.
- [ ] **Step 2: Run** tests → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `android: note editor text helpers`.

### Task 3: Android — note editor screen and Knowledge tab entry points

**Files:**
- Create: `android/app/src/main/java/dev/remotecontrol/ui/screens/knowledge/NoteEditorScreen.kt`
- Modify: `ui/AppNav.kt` (route `Routes.NOTE_EDIT = "knowledge/edit?project={project}&id={id}&title={title}"`), `ui/screens/knowledge/KnowledgeScreen.kt` (New note `+` button, project chip with personal projects and "New personal project…", "My notes" chip, ghosts), `ui/screens/knowledge/GraphView.kt` (note colour, ghost style), `ui/screens/knowledge/KnowledgeParts.kt` (colour map)
- Test: `android/app/src/test/java/dev/remotecontrol/knowledge/NoteEditorStateTest.kt`

**Interfaces:**
- Consumes: Task 1 source methods; Task 2 helpers.
- Produces: `class NoteEditorState(source: KnowledgeSource, project: String, id: String?, initialTitle: String = "")` with `title`, `body`, `cursor` state, `suspend fun load()`, `suspend fun save(): SaveResult`, `suspend fun draft(prompt: String)`, `val suggestions: List<String>` (from Task 2 against the cached graph); `sealed interface SaveResult { data class Saved(val id: String, val conflict: Boolean); data class Error(val message: String) }`. Composable `NoteEditorScreen(state: AppState, project: String, id: String?, title: String?, onDone: (savedId: String?) -> Unit)`.

- [ ] **Step 1: Write failing tests** for `NoteEditorState` with an in-memory fake `KnowledgeSource`: `load()` fills title/body from `readNote`; `save()` on an existing note passes `baseMtime`/`baseHash` from the load; a reply with `conflict = true` returns `Saved(conflict = true)`; `save()` with blank title returns `Error("Give the note a title")`; `draft("say hi")` replaces `body` with the reply and does not call `saveNote`; when `safeTitle(title) != title.trim()` `save()` first returns `Error("Saved as \"<safe>\" — some characters can't be in a file name. Save again to confirm.")` and the second `save()` proceeds.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement** state + composable. Layout per spec sketch: top bar (back, "New note"/"Edit note", Draft, Save), project line, title field, monospace `BasicTextField` body, suggestion popup under the field when `linkQuery` is non-null, picking calls `insertLink`. Draft opens a one-line field "What should this note say?". On `Saved(conflict=true)` show the conflict copy as a snackbar. Knowledge tab: `+` opens the editor for the scope project (or asks via the project picker when "All projects"); "New personal project…" opens a name dialog calling `createProject`. All gated on `Feature.NOTES`.
- [ ] **Step 4: Run** tests → PASS; run `:app:assembleDebug` separately → BUILD SUCCESSFUL.
- [ ] **Step 5: Commit** `android: note editor, New note, personal projects`.

### Task 4: Android — Note screen actions and settings copy

**Files:**
- Modify: `ui/screens/knowledge/NoteScreen.kt`, `ui/screens/knowledge/KnowledgeSettingsScreen.kt`, `knowledge/Knowledge.kt` (groups), the chat's `permission_resolved` event model and row (find with `grep -rn permission_resolved android/app/src/main`)
- Test: `KnowledgeTest.kt`

**Interfaces:**
- Consumes: Task 1, Task 3 route.
- Produces: `fun noteActions(n: KNode, notes: Boolean): List<NoteAction>` with `enum class NoteAction { Edit, Rename, Delete, KeepAsMine, CreateThis }` — `note` non-ghost → Edit, Rename, Delete; ghost → CreateThis; `decision`/`topic` → KeepAsMine; nothing when `notes` false. Connection groups gain "Notes" and "Backlinks" (edges of kind `links` pointing at this node).

- [ ] **Step 1: Write failing tests** for `noteActions` (all five cases above plus `notes=false` → empty) and for the group builder: an edge `links` from note A to note B puts A under "Backlinks" on B's screen and B under "Notes" on A's.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** Note body for `note` nodes: fetch with `readNote`, render via the existing chat Markdown renderer with `[[links]]` tappable (resolve label → node id from the graph; ghosts open CreateThis). Delete confirmation names the note ("Delete "<title>"? It moves to the trash folder."). Rename dialog shows `relinked` count afterwards. KeepAsMine on a topic while scope is "All projects" opens the project picker. Settings: "Keep an Obsidian vault" row becomes "Notes folder" (path field, always used) + switch "Also export rc's notes to the vault" (`vault.enabled`), and the personal-projects copy from Global Constraints shown under it when `Feature.NOTES`. Chat: a `permission_resolved` event with a non-null `reason` shows that text as a small muted line (decode `reason: String? = null`; add a decode test).
- [ ] **Step 4: Run** tests → PASS; `:app:assembleDebug` → BUILD SUCCESSFUL.
- [ ] **Step 5: Commit** `android: note actions, backlinks, notes folder settings`.

### Task 5: Daemon — scan, parse and merge written notes

**Files:**
- Create: `daemon/src/knowledgenotes.ts`
- Modify: `daemon/src/knowledge.ts` (`KType` adds `'note'`, `EdgeKind` adds `'links'`, `KNode` adds `personal?: boolean; ghost?: boolean`; vault `FOLDER` map gets `note: 'Notes'`), `daemon/src/constants/index.ts`
- Test: `daemon/test/knowledgenotes.test.ts`

**Interfaces:**
- Produces:
  - `export type WrittenNote = { id: string; title: string; project: string; rel: string; abs: string; body: string; mtimeMs: number; size: number; personal: boolean; links: string[]; summary: string; createdAt: string; updatedAt: string; frontMatter: string }`
  - `export class NoteScanner { constructor(vaultDir: () => string | null); scan(): WrittenNote[] }` — cache keyed by `rel` with `(mtimeMs, size)`; returns `[]` (and creates nothing) when the folder is missing; first `KNOWLEDGE_NODES_MAX` files sorted by `rel`.
  - `export function parseNote(text: string): { frontMatter: string; body: string; links: string[]; summary: string; created?: string; updated?: string }`
  - `export function isPersonal(vault: string, project: string): boolean`
  - `export function mergeNotes(g: KGraph, notes: WrittenNote[]): KGraph` — implements the spec's "Notes in the graph" rules: note nodes, `links` edges by resolution order (same project title → any project title → extracted label same project first → any), ghosts for unresolved, decision override (same project, case-insensitive title; hide decision, re-point its edges, dedupe), topic → `links` edge, no hiding.
  - `export function filterWithNotes(g: KGraph, project?: string): KGraph` — `filterGraph` plus that project's notes/ghosts and other projects' notes linked to/from them.
  - Constants: `KNOWLEDGE_TRASH_DIR = '.rc-trash'`, `KNOWLEDGE_EXPORT_DIR = '_rc'`, `KNOWLEDGE_PROJECT_MARKER = '.rcproject.json'`, `KNOWLEDGE_NOTE_SUMMARY = 200`, `KNOWLEDGE_TRASH_DAYS = 30`.

- [ ] **Step 1: Write failing tests** (temp vault dirs):
  - `parseNote` keeps front matter verbatim, extracts `[[A]]`, `[[B|alias]]` → `['A','B']`, strips `#`, `*`, links' brackets from the summary, caps at 200.
  - scan skips `_rc/`, `.rc-trash/`, `.obsidian/`; nested `sub/x.md` is found with id `written:P/sub/x.md`; project = top folder; files directly in the vault root are ignored; a > 256 KB file has `links: []`.
  - Cache: rewriting a file with the same mtime (use `utimesSync` to restore it) but different size is re-read.
  - Missing vault → `[]` and the folder still doesn't exist.
  - `mergeNotes`: `[[Setup]]` from A resolves to A/Setup when B/Setup exists; unresolved → `ghost:A/missing` node with `ghost: true`; note "Use WAL" in project rc hides decision "use wal" of project rc and its `decided` edge now points at the note; same title as a topic → topic kept + `links` edge.
  - `filterWithNotes(g, 'A')` includes A's notes, ghosts, and B's note that A links to.
- [ ] **Step 2: Run** `cd daemon && node --test test/knowledgenotes.test.ts` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** → PASS; `node_modules/.bin/tsc -p .` → no errors.
- [ ] **Step 5: Commit** `daemon: scan and merge written notes into the knowledge graph`.

### Task 6: Daemon — note writes (save, rename, delete, projects, keep, trash)

**Files:**
- Create: `daemon/src/knowledgenotewrite.ts`
- Test: `daemon/test/knowledgenotewrite.test.ts`

**Interfaces:**
- Consumes: Task 5 (`parseNote`, `isPersonal`, constants), `safeName` from `knowledgevault.ts`, `BadRequest` from `errors.ts`.
- Produces (all take `vault: string` first; all throw `BadRequest` on invalid input):
  - `projectDir(vault, project): string` — validates project name (`safeName(project) === project`, not starting with `.` or `_rc`), returns `<vault>/<project>`.
  - `noteFile(vault, id): string` — `written:` id → absolute path, must stay inside a project folder and outside `_rc`/`.rc-trash`.
  - `listProjects(vault, known: string[]): { name: string; personal: boolean; notes: number }[]` — vault folders ∪ `known` basenames, sorted by name.
  - `createProject(vault, name): string` — refuses existing folder; writes marker `{"personal": true}`.
  - `readNote(vault, id): { id; title; project; body; mtime: number; hash: string; personal: boolean }` — `body` is the full file text including front matter; `hash` = sha256 hex of the file text.
  - `saveNote(vault, o: { project: string; title: string; body: string; id?: string; baseMtime?: number; baseHash?: string }, now: Date): { id; mtime; hash; conflict: boolean }` — new note: refused if a file with that title exists case-insensitively in the project ("A note called "<t>" already exists"); existing: if disk hash ≠ `baseHash` (or mtime ≠ `baseMtime` when no hash), copy disk version to trash first and set `conflict: true`. Sets `updated:` in front matter (adds front matter only if the file already had it or is new).
  - `renameNote(vault, id, title): { id; relinked: number }` — refuses taken title; rewrites `[[Old]]` → `[[New]]` and `[[Old|x]]` → `[[New|x]]` (case-insensitive match on Old) in every note of the same project.
  - `deleteNote(vault, id, now): void` — move to trash.
  - `trashPath(vault, project, title, now): string` and `pruneTrash(vault, now): number`.
  - `assertWritable(vault, project, by: 'user' | 'ai'): void` — `ai` + personal → `BadRequest` with the exact refusal text from Global Constraints.

- [ ] **Step 1: Write failing tests:** each Produces item, plus the Review Focus cases: projects `'../x'`, `'a/b'`, `'.rc-trash'`, `'_rc'`, `'/etc'` all throw; id `written:../../etc/passwd.md` and `written:_rc/Chats/x.md` throw; saving "setup" when "Setup.md" exists throws; rename onto a taken title throws and leaves both files unchanged; rename keeps aliases; conflict save puts the old text under `.rc-trash/<project>/` and returns `conflict: true`; `pruneTrash` removes a file with mtime 31 days old and keeps a 29-day one; `assertWritable(v,'My learning','ai')` throws the exact text, `'user'` passes.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS; tsc clean.
- [ ] **Step 5: Commit** `daemon: save, rename, delete and trash for written notes`.

### Task 7: Daemon — Knowledge integration, protocol requests, feature flag

**Files:**
- Modify: `daemon/src/knowledge.ts` (Knowledge class), `daemon/src/server.ts` (handlers), `daemon/src/constants/index.ts` (`FEATURE.notes = 'notes'`, appended to `FEATURES`), `daemon/src/knowledgevault.ts` callers, `docs/protocol.md`
- Test: `daemon/test/knowledge.test.ts`, `daemon/test/server.test.ts`

**Interfaces:**
- Consumes: Tasks 5–6.
- Produces on `Knowledge`: `notesVault(): string | null` (null when `!enabled`; `mkdir` only on write paths), `graph(project?: string, notes = false)`, `notes: { projects(); createProject(name); read(id); save(o, by: 'user'|'ai'); rename(id, title); delete(id); keep(nodeId, project?) ; draft(o) }`, `searchNotes(query: string, project?: string, limit = 20): { title; project; id; snippet }[]` (word-overlap scoring as `memoryBlock`). `memoryBlock` also scores written notes as `Note:` (excluding `personal`), same-project ×2. Rebuild/delete never touch notes. Export: `writeVault(join(vault, '_rc'), graph)`; one-time cleanup: if `<vault>/<KNOWLEDGE_VAULT_MANIFEST>` exists, delete the files it lists (inside the vault only) and the manifest. `start()` calls `pruneTrash`.
- Server handlers per the spec's protocol table; all refuse with `BadRequest('Turn on the knowledge graph in Settings first')` while `!enabled`. `noteDraft` uses `deps.ai` with a prompt containing the project, title, current body, the request and the 10 best `searchNotes` hits; reply `{ body }` = trimmed AI text; `null` ai → `BadRequest('Claude Code is not available on this computer')`.

- [ ] **Step 1: Write failing tests:**
  - knowledge.test: `graph(undefined, false)` has no `note` nodes while a note file exists; `graph(undefined, true)` has it; `rebuild` and `deleteGraph` leave `<vault>/P/A.md` in place; export lands under `_rc/Chats/` and an old root manifest's files are removed; `memoryFor` includes `- Note: A — …` for a matching note and never a personal note.
  - server.test: features list includes `'notes'` (update the existing exact-list assertion at `server.test.ts:318`); round trip `notesCreateProject` → `noteSave` → `knowledgeGraph {notes:true}` shows the node → `noteRename` → `noteRead` → `noteDelete`; requests while disabled are refused with the exact text.
- [ ] **Step 2: Run** `cd daemon && npm test` → the new tests FAIL.
- [ ] **Step 3: Implement**; document every request in `docs/protocol.md` beside the other `knowledge*` requests.
- [ ] **Step 4: Run** `npm test` → all PASS; tsc clean.
- [ ] **Step 5: Commit** `daemon: notes requests, merged graph, export moves to _rc`.

### Task 8: Daemon — MCP note tools for sessions

**Files:**
- Create: `daemon/src/notesmcp.ts`
- Modify: `daemon/package.json` (add `"@modelcontextprotocol/sdk": "^1.32.2"`, `"zod": "^4.6.7"` to dependencies; run `npm install` — no version change expected), `daemon/src/acp.ts` (`newSession(cwd, mcpServers: object[] = [])`, `loadSession(sessionId, cwd, mcpServers: object[] = [])`), `daemon/src/sessions.ts` (pass servers from an injected `mcpFor?: (sessionKey: string, cwd: string) => object[]` dep), `daemon/src/server.ts` (route `POST/GET/DELETE /mcp` to `notesMcp.handle(req, res)` in the http handler; wire `mcpFor`)
- Test: `daemon/test/notesmcp.test.ts`

**Interfaces:**
- Consumes: Task 7 `Knowledge.notes` / `searchNotes`.
- Produces:
  - `export class NotesMcp { constructor(k: Knowledge, port: () => number); serverFor(sessionKey: string, cwd: string): object[]; forget(sessionKey: string): void; handle(req, res): Promise<boolean> }` — `serverFor` returns `[]` when the knowledge graph is off, else `[{ type: 'http', name: 'rc-notes', url: 'http://127.0.0.1:<port>/mcp', headers: [{ name: 'authorization', value: 'Bearer <secret>' }] }]` with a fresh 32-byte random hex secret mapped to `{ project, cwd }`. `handle` returns false for other paths; 401 for unknown secrets; otherwise a stateless `StreamableHTTPServerTransport` (`sessionIdGenerator: undefined`) per request around an `McpServer` with the five tools from the spec table (names, params and rules exactly as there; descriptions include "use when the user asks to note/remember something, or when you learn something worth keeping for future sessions").
  - `export function sessionProject(cwd: string): string` — `basename(cwd)`, except when `cwd` is inside a `.rc-worktrees` folder: `basename(dirname(git rev-parse --path-format=absolute --git-common-dir))`; falls back to `basename(cwd)` on any git error.
  - Write tools call `Knowledge.notes.save(..., 'ai')` so `assertWritable` refuses personal projects; they also refuse any `project` ≠ the session's project with `You can only write notes in "<project>" from this session.`

- [ ] **Step 1: Write failing tests** using the SDK's `Client` + `StreamableHTTPClientTransport` against a real `NotesMcp` on an ephemeral `http` server with a temp vault: `listTools` returns exactly the five names; `note_create` in the session's project creates `<vault>/<project>/<title>.md`; `note_create` with `project: 'My learning'` (personal) returns `isError` with the exact refusal text; `note_read` on a personal note succeeds; `notes_search` finds by body word; wrong bearer → HTTP 401; `serverFor` returns `[]` while disabled; `sessionProject` maps a worktree created with `git worktree add ../.rc-worktrees/repo-x` back to `repo`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement**; `forget` on session close. Kiro: pass the same servers only if its `initialize` reply has `agentCapabilities.mcpCapabilities.http === true` (check `caps.raw`), else `[]`.
- [ ] **Step 4: Run** `npm test` → PASS; tsc clean.
- [ ] **Step 5: Commit** `daemon: note tools for Claude sessions over MCP`.

### Task 9: Daemon — block file-tool writes into personal notes

**Files:**
- Modify: `daemon/src/sessions.ts` (`onPermission`, new dep `personalDirs?: () => string[]`), `daemon/src/policy.ts` (new pure function), `daemon/src/server.ts` (wire `personalDirs` from Knowledge)
- Test: `daemon/test/policy.test.ts`, `daemon/test/sessions.test.ts`

**Interfaces:**
- Produces: `export function touchesPersonal(kind: string, raw: any, locations: string[], personal: string[]): boolean` in `policy.ts` — true when `kind` ∈ {`edit`, `delete`, `move`} and any of `raw.file_path`, `raw.path`, `raw.notebook_path`, `locations` resolves inside a personal dir; or `kind === 'execute'` and `raw.command` contains a personal dir path (or its `~/`-form) **and** matches `/(^|[\s;&|])(rm|mv|cp|tee|truncate|touch|mkdir|rmdir|ln)\b|sed\s+-i|>{1,2}/`.
- `onPermission`: before `decide()`, if `touchesPersonal(...)`, respond with the `reject_once` option (or `null`), append `{ kind: 'permission_resolved', requestId, optionId, by: 'policy', reason: 'Blocked: personal notes are read-only for the AI' }` (there is no generic notice event kind; older apps ignore the extra field), and return — regardless of `askBefore`.

- [ ] **Step 1: Write failing tests:** `touchesPersonal` true for Edit of `<p>/x.md`, Write via `locations`, `execute` with `echo hi > <p>/x.md`, `rm ~/rc-knowledge/My learning/x.md` (with home expanded in the test); false for Read kind, `cat <p>/x.md`, Edit outside. sessions.test: with `askBefore: 'nothing'` and a fake agent asking to edit a personal file, the reply is the reject option and the logged `permission_resolved` event has the exact `reason` text.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** `npm test` → PASS; tsc clean.
- [ ] **Step 5: Commit** `daemon: block AI file edits in personal notes projects`.

---

Final check after Task 9: full Android unit tests, `:app:assembleDebug`, daemon `npm test` and tsc, all green. Do not install the APK or restart rc; tell the user both are ready to install when they choose.
