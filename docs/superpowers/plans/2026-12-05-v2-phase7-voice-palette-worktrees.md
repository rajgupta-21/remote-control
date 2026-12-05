# v2 Phase 7 — Voice, command palette, worktree sessions, notifications — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Talk instead of type in every composer, search everything from one palette, run a session in its own git worktree, and get notified when a previewed app's requests fail.

**Architecture:** Daemon: `worktrees.ts` (create on `newSession{worktree:true}`, finish on `endSession{worktree:"keep"|"merge"|"delete"}`), `searchSessions` over event logs. Phone: `VoiceInput` (interface over `SpeechRecognizer`, fake in tests) wired into `ChatComposer` and the new-session prompt; `CommandPalette` overlay (actions · sessions · files); worktree toggle, Sessions "Worktrees" segment, end-session choice sheet; preview-error notifications from `preview_net` (5xx/failed) when enabled.

**Tech Stack:** Node/TS, Kotlin/Compose, Android `SpeechRecognizer`.

**Spec:** `docs/superpowers/specs/2026-12-05-remote-control-v2-design.md` — Goals 8, 11, 12; "Worktrees", "Search", "Voice", "Settings additions".

## Global Constraints

- Worktree path `<repo-parent>/.rc-worktrees/<repo>-<slug>`, branch `rc/<slug>` (slug from the first prompt or title: lowercase, `[a-z0-9-]`, ≤ 40 chars, suffix `-2`, `-3` … on collision), base = the repo's current branch. Not a git repo → `bad_request`.
- End choices: keep (leave worktree and branch), merge (`git merge --no-ff rc/<slug>` into the base in the main checkout; refuse with `conflict` if the main checkout is dirty or the merge conflicts — aborted), delete (`git worktree remove --force` + `git branch -D`).
- `searchSessions{query}` → `{ hits: { sessionId?, savedId?, title, snippet, cwd }[] }`, max 30, case-insensitive over titles and user prompts in event logs.
- Voice: `EXTRA_PREFER_OFFLINE`, partial results streamed into the field, language from Settings (default device locale), on-device-only setting, `RECORD_AUDIO` on first use, tap ✓ inserts, long-press mic speaks and sends, mic hidden when no recognizer.
- Palette sections: Actions (New session, Settings, Sessions, and for an open session: Chat, Changes, Git, Preview, Terminal, Files), Sessions (titles client-side + `searchSessions`), Files (`searchFiles` in the current session). Debounce 250 ms.
- Preview-error notification: off by default; one notification per preview per 30 s: "Preview :3000 — POST /api/cart returned 500".

## Review Focus

1. **Worktree merge when the main checkout has uncommitted work or the merge conflicts** → refused, nothing changed. Test in Task 1.
2. **Two sessions with the same first prompt** → distinct worktrees/branches. Test in Task 1.
3. **Voice: permission denied or recognizer error** → field keeps what was typed; a short error. Test in Task 3.
4. **Palette with nothing connected** → actions still work; searches show "offline". Test in Task 4.
5. **Notification flood from a failing page** → rate-limited per preview. Test in Task 6.

---

### Task 1: Daemon — worktrees
`createWorktree(cwd, seed) → { path, branch, base }`, `finishWorktree(info, action)`. `newSession{worktree}` runs the session in the worktree; `SessionSummary.worktree?: {path, branch, base, repo}`; `endSession{worktree?: 'keep'|'merge'|'delete'}`. Tests: create (path/branch/base), collision suffix, merge happy path, merge refused when main dirty and when conflicting (aborted), delete removes both, non-repo → bad_request.

### Task 2: Daemon — searchSessions
Scan live sessions and saved event logs. Tests: matches title and prompt text, case-insensitive, cap 30, snippet around the match.

### Task 3: Android — voice input
`interface VoiceEngine { val available: Boolean; fun start(lang: String?, offline: Boolean, onPartial, onFinal, onError); fun stop() }`, `AndroidVoice` (SpeechRecognizer), `VoiceButton` in `ChatComposer` (mic → listening state with live partial text and ✓/✕; long-press → speak and send). Settings: voice language (System / list), on-device only. Tests with a fake engine: partials appear, ✓ inserts after existing text, long-press final sends, error keeps text, unavailable hides mic.

### Task 4: Android — command palette
`CommandPalette(state, currentSession, onAction, source)` overlay from a search icon on Home and the session header. Tests: typing "git" shows "Open Git" for the open session; a session title match opens it; files section shows `searchFiles` hits; offline → "offline" for search sections.

### Task 5: Android — worktree sessions
New-session toggle "Separate worktree" (git projects), Sessions segment "Worktrees", end-session sheet Keep / Merge into <base> / Delete for worktree sessions. Tests: toggle sends `worktree:true`; ending a worktree session shows the three choices and sends the pick.

### Task 6: Android — preview-error notifications
Setting (off by default); `previewErrorNotice(entry, port, lastAt, now)` pure decision (5xx or error, 30 s per preview); LiveService posts it. Tests: decision rules and rate limit.

### Task 7: Docs, build.
