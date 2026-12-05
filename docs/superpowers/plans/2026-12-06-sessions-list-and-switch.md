# Sessions — list everything, switch fast — Plan (draft, not started)

> Status: draft for later. Confirm the open questions at the bottom before building.
> When building: superpowers:executing-plans, TDD, one ledger, final review.

**Goal:** From the phone, see every session on the computer (live, ended, and past ones from both kiro-cli and Claude Code), and jump between sessions in one or two taps without going back to the list.

## What exists today

- **Sessions screen:** Active / History / Worktrees tabs. History shows sessions ended on this computer, plus kiro's saved sessions from `listSaved`.
- **Saved sessions:** only kiro-cli implements `listSaved` (`daemon/src/adapters/kiro.ts`). Claude Code's past sessions (`~/.claude/projects/<dir>/*.jsonl`) are **not listed**.
- **Resume:** `resume{savedSessionId}` brings a saved session back as a live one.
- **Command palette:** searches titles and prompts (`searchSessions`) and resumes past hits.
- **Inside a session:** there's no way to move to another session except Back → list → tap.

## Scope

1. **One "All sessions" list.**
   - Live, ended and saved sessions from every tool, newest first.
   - Grouped by project, with filters: tool (kiro / Claude), project, state (running · needs you · idle · ended).
   - Each row shows title, project, tool, branch, relative time, and a state dot. "Needs you" sessions are pinned on top.
2. **Claude Code past sessions.**
   - Add `listSaved` to the Claude adapter by reading `~/.claude/projects/*/*.jsonl` headers: session id, cwd, first user prompt as the title, mtime. Make it work on macOS and Linux/WSL.
   - Resume them through ACP `loadSession`.
3. **Fast switching inside a session.**
   - Tapping the session title in the header opens a switcher sheet: recent sessions (last 8), with "needs you" first.
   - Swiping left or right on the header moves to the previous or next recent session.
   - The tab you were on (Chat / Git / …) is kept per session.
4. **Paging.**
   - `listSessions{cursor, limit}` and `listSaved{cursor, limit}`: 50 per page, infinite scroll.
   - Cache the last list on the phone so it shows instantly offline, marked "offline".
5. **Housekeeping.** Rename a session, and hide it from the list (hiding only removes it on the phone; it doesn't delete the tool's own history).

## Tasks

### Task 1 — Daemon: Claude Code saved sessions
- `adapters/claude.ts`: `listSaved()` reads `~/.claude/projects/*/*.jsonl`. Read only the first ~64 KB of each file; cap at 500 files sorted by mtime.
- Each entry: `{id, cwd, title, updatedAt, cli:'claude'}`.
- Tests: fixture dir with 3 sessions; a corrupt line is skipped; the title comes from the first user message; the cap is respected.

### Task 2 — Daemon: unified, paged listing
- `listAllSessions{cursor?, limit?, cli?, project?, state?}` → `{sessions: Row[], next?}`.
- `Row = {sessionId?, savedId?, cli, title, cwd, project, branch?, state, updatedAt, needsYou}`, merging live + ended + saved.
- De-duplication: a saved session that is currently live shows once (match by `savedId`).
- Tests: merge, de-dup, filters, cursor paging, a slow adapter times out after 3 s, and the others still return.

### Task 3 — Android: All sessions list
- Replace the History tab with an "All" tab backed by `listAllSessions`, with filter chips (Tool · Project · State) and infinite scroll.
- Tapping a row opens it if it's live, otherwise resumes it and then opens it.
- Cache the last page in prefs.
- Tests (fake source):
  - filters change the request
  - paging appends
  - tapping a saved row calls resume, then opens
  - offline shows the cached list with "offline"

### Task 4 — Android: in-session switcher
- Header title → `SessionSwitcherSheet(recent, onPick)`; header swipe → previous/next.
- `Store.recentSessions` holds the MRU (most recently used) list, last 8, updated on open; the selected tab is remembered per session.
- Tests:
  - the sheet lists MRU with "needs you" first
  - picking switches the session id and keeps that session's tab
  - a swipe moves to the next session

### Task 5 — Rename / hide
- `renameSession{sessionId, title}`; hide is kept on the phone only (a set of hidden ids in prefs) with an "Show hidden" toggle.
- Tests: the rename round trip; hidden rows are filtered out and come back when shown.

### Task 6 — Docs, build
- Add the protocol rows, run both full suites, build the release APK. Check on an Android 15 device or emulator.

## Review focus

1. Hundreds of Claude/kiro sessions → the list stays fast (paging, header-only reads).
2. Resuming a saved session that another live session already uses → one live copy, no duplicate.
3. A switch during a running turn → the old session keeps running and its approvals still notify.
4. The phone is offline → the cached list is shown, actions say "offline".
5. A session whose folder was deleted → the row shows "folder missing", resume gives a readable error.

## Open questions (decide before building)

1. Should "All sessions" include **only this computer**, or later several paired computers?
2. Is **hide** enough, or do you want **delete** too? Delete would remove the tool's own history file, which can't be undone.
3. Header **swipe** to switch: wanted, or is the switcher sheet enough? (A swipe can clash with horizontal scrolling in Git/Files.)
