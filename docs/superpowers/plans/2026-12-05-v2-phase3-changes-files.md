# v2 Phase 3 — Changes, Diff and Files — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make reviewing the agent's work on a phone pleasant: Changes grouped by folder with per-file "reviewed" progress, a full-screen diff with word-level highlights, unified/split view, per-hunk revert and ask, line comments sent as one review; Files with name and content search, a better viewer, blame and file history.

**Architecture:** Daemon gets four read-only git/file helpers (search files, grep, blame, file log) and one write (revert one hunk, guarded by a hash of the hunk the phone saw). The phone computes word-diffs and split pairing locally. Diff and file viewers are full-screen overlays inside the session screen (not nav routes) so the composer/approval dock keeps working.

**Tech Stack:** Node/TS daemon (`git`, optional `rg`), Kotlin/Compose app, Robolectric UI tests.

**Spec:** `docs/superpowers/specs/2026-12-05-remote-control-v2-design.md` — Goal 6 and 7; "Diff" and "Search" sections; prototype screens Changes, Diff, Files, File viewer.

## Global Constraints

- All file/git requests take `sessionId`; paths are relative to the session folder and go through `safeResolve` (escapes → `bad_request`).
- Payload caps: diff/file 256 KB (existing `DIFF_CAP`/`FILE_READ_CAP`); `grep` ≤ `GREP_MAX_MATCHES = 200` matches and ≤ `GREP_TIMEOUT_MS = 5000`; `searchFiles` ≤ `SEARCH_MAX_RESULTS = 50`; file list cache `FILE_LIST_CAP = 20000` entries, refreshed after 30 s (`FILE_LIST_TTL_MS`).
- `git` runs with `GIT_TERMINAL_PROMPT=0` (add to the shared `git()` helper now).
- Reviewed state and draft comments live on the phone only (Store memory, per session); nothing is sent until the user taps Send.
- Split view: side by side when the screen is ≥ 600 dp wide; on phones the toggle shows split with each side horizontally scrollable.
- Copy: "Mark reviewed", "Next file", "Revert", "Ask", "Comment", "Send review (N)".
- Design tokens only; syntax colours: keyword `Rc.keyword`, string `Rc.synString`, number `Rc.synNumber`, function `Rc.synFunction`, type `Rc.synType`, comment faint italic; added word bg mint 28 % alpha, removed word bg coral 30 % alpha.

## Review Focus

1. **Reverting a hunk after the agent changed the file again** → refused with a clear "the file changed — reload the diff" (hash mismatch), nothing reverted. Test in Task 1.
2. **Huge or binary files in search/grep** (minified bundles, node_modules, images) → skipped quickly, results capped; `.gitignore` respected. Test in Task 2.
3. **A 5,000-line diff** → opens without freezing (word-diff computed off the main thread and only for paired lines ≤ 500 chars). Test in Task 5.
4. **Leaving the diff with unsent comments** → comments are kept for the session and the Changes tab shows "Send review (N)". Test in Task 6.
5. **File with CRLF line endings or no trailing newline** → diff parser and viewer show correct line numbers and no stray `\r`. Test in Task 4.

---

### Task 1: Daemon — revert one hunk

**Files:** Modify `daemon/src/git.ts` (+`GIT_TERMINAL_PROMPT=0` env in `git()`), `daemon/src/server.ts`, `daemon/src/constants/index.ts`, `docs/protocol.md`. Test `daemon/test/git.test.ts`, `daemon/test/server.test.ts`.

**Interfaces:**
- `splitHunks(unified: string): { header: string; text: string; hash: string }[]` — `text` is the file header (`diff --git…` through `+++`) + that hunk; `hash` = sha1 hex of the hunk lines (from `@@` to the end of the hunk) — the phone computes the same hash (Task 4).
- `revertHunk(cwd: string, path: string, index: number, hash: string): Promise<void>` — recompute `diff(cwd, path)`; if `index` is out of range or the hash differs → `ConflictError('the file changed — reload the diff')`; else `git apply -R --whitespace=nowarn` the hunk's `text` via stdin (untracked new file: hunk index 0 deletes the file only if it is the only hunk).
- Request `revertHunk{sessionId, path, hunk, hunkHash}` → `{}`; afterwards the session's `changes` event is re-emitted (call the existing refresh).

- [ ] **Step 1: Failing tests:** repo with a 2-hunk modification → reverting hunk 1 leaves hunk 0 and removes hunk 1 (`git diff` shows one hunk); stale hash → ConflictError and file unchanged; server request path escape → `bad_request`.
- [ ] **Step 2:** `node --test test/git.test.ts test/server.test.ts` → FAIL. **Step 3:** Implement. **Step 4:** PASS + `npm run typecheck`.
- [ ] **Step 5:** Commit `daemon: revert a single diff hunk`.

### Task 2: Daemon — search files and grep

**Files:** Create `daemon/src/search.ts`. Modify `server.ts`, constants, `docs/protocol.md`. Test `daemon/test/search.test.ts`.

**Interfaces:**
- `listProjectFiles(cwd): Promise<string[]>` — in a git repo `git ls-files -co --exclude-standard -z`; otherwise a walk skipping `HIDDEN_ENTRIES`, capped at `FILE_LIST_CAP`; cached per cwd for `FILE_LIST_TTL_MS`.
- `fuzzyScore(path: string, q: string): number | null` — subsequence match (case-insensitive); score favours matches in the basename, consecutive characters and shorter paths; null if no match.
- `searchFiles(cwd, q): Promise<{ path: string }[]>` — top `SEARCH_MAX_RESULTS` by score.
- `grep(cwd, q, o: { regex?: boolean; caseSensitive?: boolean }, rgPath = whichBin('rg')): Promise<{ matches: { path: string; line: number; text: string }[]; truncated: boolean }>` — with `rg`: `rg --json --max-count 20 --max-columns 300 --max-filesize 1M [-F] [-i] -- q` parsed from JSON lines (`type == "match"`); without: Node scan of `listProjectFiles` skipping files > 1 MB or containing NUL in the first 8 KB. Stops at `GREP_MAX_MATCHES` (truncated true) or `GREP_TIMEOUT_MS`. `text` trimmed to 300 chars.
- Requests: `searchFiles{sessionId, query}` → `{files}`; `grep{sessionId, query, regex?, caseSensitive?}` → `{matches, truncated}`.

- [ ] **Step 1: Failing tests:** gitignored `dist/` and `node_modules/` excluded; `fuzzyScore('src/lib/cart.ts','cart')` > `fuzzyScore('src/cartography/x.ts','cart')`; grep finds `calcTotal` in two files with line numbers (run once with real `rg` if present and once with `rgPath = null`); 300 matches → 200 + truncated; binary file skipped; a 2 MB file skipped.
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** PASS.
- [ ] **Step 5:** Commit `daemon: fuzzy file search and grep`.

### Task 3: Daemon — blame and file history

**Files:** Modify `git.ts`, `server.ts`, `docs/protocol.md`. Test `daemon/test/git.test.ts`.

**Interfaces:**
- `blame(cwd, path): Promise<{ line: number; sha: string; author: string; time: number; summary: string }[]>` from `git blame --line-porcelain -- path` (uncommitted lines: sha `0000000`, author "Not committed yet").
- `fileLog(cwd, path, limit = 30): Promise<{ sha: string; author: string; time: number; subject: string }[]>` from `git log --follow -n limit --format=%h%x1f%an%x1f%at%x1f%s -- path`.
- Requests `gitBlame{sessionId, path}` → `{lines}`; `gitFileLog{sessionId, path}` → `{commits}`.

- [ ] **Step 1: Failing tests:** two commits by different authors → blame maps lines to the right author/sha; an uncommitted edit shows "Not committed yet"; fileLog lists both commits newest first and follows a rename.
- [ ] **Step 2–4:** FAIL → implement → PASS. **Step 5:** Commit `daemon: blame and file history`.

### Task 4: Android — diff model: word diff, split pairing, hunk hash, richer highlighting

**Files:** Create `android/.../diff/WordDiff.kt`, `diff/Pairing.kt` (`pairLines`), `diff/HunkHash.kt`. Modify `diff/DiffParser.kt` (keep raw hunk text; strip `\r`), `diff/Highlight.kt` (functions and types), `model/Diff.kt` (`Hunk.raw: String`). Tests `diff/WordDiffTest.kt`, `diff/PairingTest.kt`, `diff/DiffParserTest.kt`, `diff/HighlightTest.kt`.

**Interfaces:**
- `fun wordDiff(old: String, new: String): Pair<List<IntRange>, List<IntRange>>` — tokenise into words / punctuation / whitespace runs; LCS over tokens (bail out to whole-line when either side > 500 chars or > 200 tokens); return changed char ranges on each side, merged when adjacent.
- `data class Row(val left: DLine?, val right: DLine?)`; `fun pairLines(h: Hunk): List<Row>` — context lines pair with themselves; within each run of consecutive Del then Add lines, pair i-th Del with i-th Add, leftovers alone.
- `fun hunkHash(h: Hunk): String` — sha1 hex of `h.raw` (the `@@` line through the hunk's last line, joined with `\n`), identical to the daemon's.
- `TokKind` gains `Function`, `Type`; C-like languages: identifier followed by `(` → Function; capitalised identifier (not all caps) → Type.

- [ ] **Step 1: Failing tests:** `wordDiff("return sum.toFixed(3);", "return formatCents(cents);")` marks `sum.toFixed(3)` vs `formatCents(cents)` and leaves `return ` and `;` unmarked; 600-char lines → whole line marked; `pairLines` on [-a,-b,+c] → rows (a,c),(b,null); CRLF diff → no `\r` in text and correct numbers; `hunkHash` of a known hunk equals the sha1 computed by the daemon test fixture (copy the expected hex from Task 1's test); highlight marks `calcTotal(` as Function and `CartItem` as Type.
- [ ] **Step 2–4:** FAIL → implement → PASS. **Step 5:** Commit `android: word diff, split pairing, hunk hash, function/type highlighting`.

### Task 5: Android — full-screen Diff view

**Files:** Create `ui/screens/session/DiffScreen.kt`; rewrite `ui/DiffView.kt` (unified + split renderers); modify `state/Store.kt` (`revertHunk`, `reviewed`, `comments`), `model/Protocol.kt` (replies). Tests `ui/screens/session/DiffScreenTest.kt`.

**Interfaces:**
- `Store.reviewed: StateFlow<Map<String, Set<String>>>` (sessionId → paths) with `toggleReviewed(id, path)`; `Store.comments: StateFlow<Map<String, List<ReviewComment>>>` with `addComment`, `removeComment`, `clearComments`; `data class ReviewComment(path: String, line: Int, text: String)`; `fun reviewPrompt(list: List<ReviewComment>): String` → "Review comments:\n- path:line — text" lines.
- `Store.revertHunk(id, path, index, hash)`.
- `DiffScreen(id, files: List<ChangeFile>, startPath, onClose, onAsk: (String) -> Unit)` — `RcScreen`: header back · file name (mono) · "dir · i of N · +a −r" · Unified/Split `Segmented`; content: hunks with sticky-looking header row (`@@ … context` + Revert · Ask), lines with old/new numbers, sign, highlighted code with word ranges; long-press a line → popover Ask about line N / Comment / Copy; bottom `ActionBar`: ‹ previous · Mark reviewed (✓ when reviewed) · Next file ›. Parsing + word diff run in `produceState` on `Dispatchers.Default`.
- Revert asks for confirmation ("Revert this hunk?") then calls Store; conflict shows the error copy and reloads.

- [ ] **Step 1: Failing tests:** with a 2-file list, "Next file" shows the second file name; "Mark reviewed" toggles Store.reviewed; a 5,000-line diff renders its first hunk header within the test's idle wait (Review Focus 3); Ask on a hunk calls `onAsk` with "In src/lib/cart.ts around line 12: ".
- [ ] **Step 2–4:** FAIL → implement → PASS. **Step 5:** Commit `android: full-screen diff with word highlights, split view, hunk revert and ask`.

### Task 6: Android — Changes tab redesign and review comments

**Files:** Rewrite `ui/screens/session/ChangesTab.kt`. Modify `SessionScreen.kt` (open DiffScreen overlay; "Send review (N)" sends `reviewPrompt` as a prompt and clears). Tests `ui/screens/session/ChangesTabTest.kt`, `state/ReviewTest.kt`.

**Interfaces:**
- `fun groupByFolder(files: List<ChangeFile>): List<Pair<String, List<ChangeFile>>>` — folder = path up to the last `/` ("./" for root), session files first, folders sorted, files by name.
- Changes (prototype): summary row "N files +a −r" + `Segmented` This session / All; progress bar "k of N reviewed"; folder labels (mono faint); rows: reviewed circle (tap toggles), file name mono, "new file" mint caption for `A`, ratio bar, +/−; tap opens DiffScreen; "not from this session" group dimmed (only in All). Bottom `ActionBar`: Discard (ghost, existing confirm flow) · "Commit N files" (existing commit sheet; Phase 4 redirects to Git); when comments exist a third primary "Send review (N)".

- [ ] **Step 1: Failing tests:** `groupByFolder` ordering; `reviewPrompt` formatting; UI: toggling a reviewed circle updates "1 of 2 reviewed"; with 2 comments "Send review (2)" shows and tapping calls `onSendReview` with the formatted text (Review Focus 4: comments added in DiffScreen persist after it closes).
- [ ] **Step 2–4:** FAIL → implement → PASS. **Step 5:** Commit `android: changes grouped by folder with review progress and comments`.

### Task 7: Android — Files tab: search, tree markers, viewer with blame and history

**Files:** Rewrite `ui/screens/session/FilesTab.kt`; create `ui/screens/session/FileViewScreen.kt`. Modify `Store.kt` (`searchFiles`, `grep`, `blame`, `fileLog`), `model/Protocol.kt`. Tests `ui/screens/session/FilesTabTest.kt`.

**Interfaces:**
- Files tab: search field ("Search files and code"); typing ≥ 2 chars shows two groups — Files (`searchFiles`, debounced 250 ms) and Code (`grep`, debounced 400 ms; rows `path:line` mono + trimmed text); `Segmented` Tree · Changed; Tree = current folder listing with breadcrumb, git marker letter (amber `M`, mint `A`, coral `D`) from `s.changes`; Changed = changed files list. Long-press a file: Ask about this file · Add to chat (@) · Copy path.
- `FileViewScreen(id, path, highlightLine: Int?, onClose, onAsk, onAttach)` — `Segmented` Code · Changes · Blame · History. Code: line numbers + highlighting, tap a line to start a selection, tap another to extend; selection bar "Ask about lines a–b" / "@ in chat" / Copy. Changes: the file's diff via `DiffView`. Blame: author + short sha + age per line in a 92 dp column. History: commit rows (subject, sha · author · age). Opening from a grep result scrolls to `highlightLine`.

- [ ] **Step 1: Failing tests:** typing "cart" shows file results from a fake `Store` seam (`FilesTab(id, search = FakeSearch)` — inject a `FileSearch` interface with `files(q)`, `code(q)` defaulting to Store); selecting lines 6–8 shows "Ask about lines 6–8"; Blame tab renders author names from a fake.
- [ ] **Step 2–4:** FAIL → implement → PASS. **Step 5:** Commit `android: files search, viewer with selection, blame and history`.

### Task 8: Wire-up, protocol doc, build

- [ ] **Step 1:** `docs/protocol.md`: add `revertHunk`, `searchFiles`, `grep`, `gitBlame`, `gitFileLog` with fields/results and caps.
- [ ] **Step 2:** `cd daemon && npm test && npm run typecheck`; `cd android && ./gradlew :app:testDebugUnitTest :app:assembleRelease` → all pass, APK < 15 MB.
- [ ] **Step 3:** Commit `docs: protocol for diff, search, blame and history`.
