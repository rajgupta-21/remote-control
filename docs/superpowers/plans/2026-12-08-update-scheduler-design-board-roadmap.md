# Update, Scheduler and Design Board — Roadmap and Plan (draft for approval)

> Status: **Phases 0–7 built on branch `feat/foundations` (2026-12-10), not yet committed or tried on a device; Figma import not started (see Phase 7).** Written 2026-12-08 after the "what else could we add" discussion. Each phase below becomes its own spec + task plan (same format as `2026-12-07-name-crash-devices-working-sendnow-lid.md`) when it is about to start. This file fixes the scope, the order, the shared rules and the open decisions.

## 1. Goal

Make Remote Control a place where the owner can (a) keep it up to date with one tap, (b) have agents work on a schedule or on events, and (c) design screens and wireframes with a client on a shared board, then turn approved designs into code.

Three confirmed headline features:

| # | Feature | One-line description |
|---|---|---|
| U | One-click `rc update` | Update the daemon from the app or the command line, with a health check and automatic rollback. |
| S | Scheduler | Recurring and event-triggered tasks, chains, budgets and a morning report. |
| B | Design Board | A Figma-like canvas of our own: screens and wireframes, saved comments, client link, approvals, build-from-design. |

## 2. What exists today (verified in the repo)

- Daemon: `daemon/src/*` (about 4,000 lines), requests dispatched in `server.ts`, wire types in `types/protocol.ts`, constants in `constants/index.ts`, `rc` commands in `bin/rc.ts` (`start`, `tunnel`, `supervise`, `pair`, `status`, `install`, `uninstall`).
- Optional protocol features are announced in `Machine.features` (`FEATURES` in `server.ts`). The Android app uses them to show or hide UI. **Every new capability below must add a feature string.**
- Design Studio: `artifacts.ts` (versions under `<cwd>/.rc/artifacts/<id>/v<N>`), `designShare` (a separate tunnel and read-only server per share, expiry, revoke), pin comments held in memory in `DesignScreen.kt`.
- Android: bottom nav `Home · Sessions · Design · Settings` (`BottomNav.kt`), store in `state/Store.kt`, protocol in `net/RcClient.kt`.
- Worktrees, one-shot agent calls, usage data, notifications, voice input and a preview proxy already exist and are reused below.
- There is no scheduler, no update command and no `daemon/web/` folder yet.

## 3. Global constraints (apply to every phase)

1. **Protocol first.** Change `docs/protocol.md` before code, as the file itself says. Bump `PROTOCOL_VERSION` only for breaking changes; additive requests use `features` strings.
2. **Old and new must interoperate.** A new app with an old daemon hides the new UI. An old app with a new daemon sees nothing new. Test both (the same "Review Focus" style as the 2026-12-07 plan).
3. **Reuse before inventing.** Use `constants/index.ts` for constants, the existing tunnel helpers for tunnels, `RcError` classes for errors, and the existing Compose components for UI.
4. **UI work shows 2 or 3 alternative layouts first** (`docs/prototype/…`, same as earlier batches). The owner picks one, then we build it.
5. **Loading, empty and error states** for every new screen.
6. **Untrusted input.** Anything that comes from a client link, a webhook or a Figma file is data, never HTML, never a command. Size and rate limits on all of it.
7. **No database or file migration without a backup path.** New stores are new files under `~/.remote-control/` or `<project>/.rc/`. Existing files are never rewritten in a new format without keeping a copy.
8. **Do not restart or reinstall the running daemon during development.** The owner does that.
9. **No commits unless the owner asks.** Work on one feature branch per phase (for example `feat/rc-update`), never directly on `main`. Never commit `.env` files, tokens or `~/.remote-control` contents.
10. **Tests per task.** Daemon: `cd daemon && npm test` and `npm run typecheck`. Android: the Gradle test and assemble command in the 2026-12-07 plan. A feature is "done" only when its own tests pass, not only when old tests still pass.
11. **Docs.** Each phase updates `docs/protocol.md` and `docs/setup.md` in the same change.

## 4. Order of work and why

```
Phase 0  Foundations ──► Phase 1  Safe update ──► Phase 2  Scheduler
                                   │
                                   └────────────► Phase 3  Board core + comments ──► Phase 4 Client collaboration
                                                                │                              │
                                                                └──► Phase 5 Wireframe editor ─┴──► Phase 6 Board to code
                                                                                                         │
                                                                                                         └──► Phase 7 Extras + Figma import
```

- **Phase 0b is independent.** It is an Android-only bug fix and can ship before or alongside anything else.
- **Phase 1 first** (for daemon work). Every later phase ships daemon changes. A safe one-tap update with rollback makes each following release cheap and low-risk.
- **Phase 2 before the Board's build features.** "Build all approved screens" (Phase 6) uses the scheduler's run, budget and chain engine.
- **Phases 2 and 3 can run in parallel** if two people (or two agent sessions) work on them. They touch different daemon files. They share only `server.ts`, `protocol.ts` and `constants`, so merge conflicts are limited to registration lines.
- **Phase 3 before 5.** Comments, approvals and the client link are valuable on their own, using today's AI-made HTML screens, before the editor exists.

## 5. Phase 0 — Foundations (small)

**Purpose:** shared plumbing so later phases do not each invent their own.

| Task | Files | Notes |
|---|---|---|
| 0.1 Data folder helper for new stores | `daemon/src/store.ts` (new), uses `rcHome()` from `config.ts` | Atomic JSON read and write (write to temp file, then rename), a schema version field, and a backup copy on format change. Tests: crash in the middle of a write leaves the old file intact. |
| 0.2 Feature flag registry | `daemon/src/constants/index.ts`, `server.ts` | Constants for `"update"`, `"schedules"`, `"boards"`, `"boardShare"` and so on, so strings are not repeated. |
| 0.3 Machine version | `types/protocol.ts`, `server.ts`, `Machine` | Add `version` (git short sha and package version) to `Machine`. Phase 1 needs it. |
| 0.4 Android feature helper | `state/Store.kt` | `fun Machine.has(feature)` if not already present, and a test that a `Machine` without `features` decodes to an empty list (already required by the 2026-12-07 plan, so reuse). |
| 0.5 Notification channel types | `service/Notifier*.kt`, daemon event kinds | Add generic kinds `schedule_run`, `board_comment`, `update_available` so notifications for later phases are one-line additions. |

**Done when:** tests for 0.1 pass, an old app still connects, no behavior change visible to the user.

## 5b. Phase 0b — Copy text from the chat (Android only, bug fix)

**Problem (reported 2026-12-08):** text in the chat cannot be selected or copied, for example a file name in a tool line.

**Confirmed cause (read from the code):**
- `grep` finds no `SelectionContainer` anywhere in `android/app/src/main`. Compose `Text` is not selectable unless it is wrapped in one.
- `ChatTab.kt` shows messages with plain `Text` and `MarkdownView` (`md/MarkdownView.kt` uses plain `Text` for paragraphs, headings, bullets and code blocks). Your own messages, thought lines and notices are plain `Text` too.
- `ToolLine.kt` makes the whole row `clickable` to open or close the output, so a tap is already used. The title (which holds the file name or command) is one line with `maxLines = 1` and an ellipsis, so even the full name is not visible.
- Other screens (Terminal, Diff, File view, Git) already copy through `LocalClipboardManager`. The chat is the one place that does not.

**Not yet confirmed (check when building):** `ChatTab` uses a `LazyColumn`. A selection that crosses message items is limited in a lazy list, because items that scroll out of view are removed. So one `SelectionContainer` around the whole list may only select inside one message. We should test that on the device before choosing.

**Options**

| Option | What the user does | Pros | Cons |
|---|---|---|---|
| A. `SelectionContainer` around each message | Long-press a word, drag the handles, tap Copy. | Normal Android behavior, small change. | Cannot select across messages. A long-press on a tool line might clash with its tap. |
| B. Copy actions on each item | Long-press a message or tool line, a small menu shows "Copy text", and on tool lines also "Copy file name" and "Copy command". | Always works, one tap, no handles needed. Solves the file-name case directly. | Copies the whole piece, not a part of it. |
| C. "Select text" sheet | Long-press, choose "Select text", and a sheet shows that message in a selectable view. | Allows partial copy of long messages and code. | One extra step. |

**Recommendation:** A and B together. Messages become selectable in place (A). Tool lines get a long-press menu with the file name or path, the command and the full title (B), and a small copy icon next to code blocks. C is the fallback if A does not behave inside the `LazyColumn`. This follows the existing pattern, because other screens already copy with `LocalClipboardManager`. Per the global rules, this needs 2 or 3 layout options for the menu before building.

**Files:** `ui/screens/session/ChatTab.kt`, `ToolLine.kt`, `md/MarkdownView.kt`, `ui/components/` (a shared small "copy menu" component, so every screen uses the same one).

**Behavior details**
- Show a short "Copied" confirmation.
- Tool lines show the full title when long-pressed, not the ellipsis version.
- Keep the tap-to-expand action unchanged.
- Screen readers get a "Copy" custom action.

**Tests (Compose, Robolectric, as in `ChatTest.kt`):** long-press on a tool line shows the menu and the clipboard receives the full file name; a message with a long path copies without the ellipsis; tap still expands the output; the markdown code block copy icon copies the exact code.

**Size:** small. Android only, no daemon or protocol change, so it can ship at any time, including before Phase 1.

## 6. Phase 1 — Safe one-click update (feature `update`)

**Behavior**
- App: Settings → "Computer software" shows the current version, "Check for updates", and **Update now** when a newer commit exists on the tracked branch. Shows what changed (commit subjects).
- CLI: `rc update` does the same on the computer and `rc update --check` only reports.
- Update steps in the daemon (`daemon/src/update.ts`):
  1. Find the repo root from the daemon's own location. If it is not a git checkout, reply `unsupported` with a clear message.
  2. Refuse with `conflict` if the working tree has local changes, or if an agent is working (unless the owner confirms "update anyway").
  3. `git fetch`, then `git pull --ff-only` (never a merge or force).
  4. Run `npm ci` or `npm install` only if `package-lock.json` changed.
  5. Run `npm run typecheck`, then start the new code on a spare port with a temporary config and check `GET /healthz`.
  6. If any step fails, go back to the previous commit (`git reset --hard <previous sha>`, safe here because step 2 guaranteed a clean tree) and report the real reason to the phone.
  7. If it passes, restart through the existing service layer (`platform/service*.ts` or `supervise`), then the phone reconnects (existing backoff) and shows "Updated to <sha>".
- **Android app update** (APK) is a stretch task: the daemon serves the newest built APK behind the same authentication, the app downloads it and Android asks the owner to confirm the install (needs the `REQUEST_INSTALL_PACKAGES` permission). Silent install is not possible outside the Play Store. Decision needed (section 13).

**Protocol additions:** `updateCheck` → `{current, latest?, behind, commits[], dirty, busy}`; `updateApply` → `{from, to}` then events `update_progress {step, ok?, message?}`; `Machine.version`.

**Files:** daemon `update.ts` (new), `server.ts`, `bin/rc.ts`, `constants`; Android `SettingsScreen.kt`, `net/RcClient.kt`, `state/Store.kt`, new `UpdateSheet`.

**Tests:** git operations against a temporary repo (fast-forward, dirty tree, diverged history, failed typecheck leading to rollback, lockfile change leading to install step); `rc update` CLI argument parsing; Android sheet states (checking, available, updating, failed, done).

**Risks:** an update that breaks startup. Mitigation is step 5 plus rollback. A second risk is the daemon killing the connection that asked for the update, so the reply is sent before the restart and the phone treats the next disconnect as expected.

## 7. Phase 2 — Scheduler (feature `schedules`)

**Behavior**
- A **Schedule** has: name, project, agent (kiro or claude), prompt, ask-before level, worktree on or off, a rule, a budget, and an on-or-off switch.
- **Rule types:**
  - Time: structured presets (every N minutes, daily at HH:MM, weekdays, weekly on days) plus a custom 5-field cron expression. Time zone is the computer's, shown in the app.
  - Event: new commit or push on a branch (checked by polling the repo's HEAD and remotes every 60 s, which needs no webhook), file or folder change, a test script failing, and later an incoming webhook.
- **Chains:** a schedule has ordered steps (for example generate, then test, then open a PR). Each step has "continue on failure: yes or no". A step can pass its summary to the next prompt.
- **Budgets:** maximum minutes and, where usage data exists, maximum cost or credits per run and per day. When a limit is reached the run is cancelled and the owner is notified.
- **Unattended safety:**
  - The default ask-before level for scheduled runs is "risky". "Nothing" is allowed only inside a worktree, and the app says so in plain words.
  - If a run waits on an approval for more than a set time (default 30 minutes), it is cancelled and marked "needs you" with a notification. It never waits forever.
  - Missed runs (computer asleep): per schedule, "skip" or "run once when back".
- **Morning report:** a built-in schedule that, at a chosen time, collects last night's runs (what ran, result, files changed, cost, what is waiting) into one notification and one screen. A template is the default, and an optional one-shot agent summary can be enabled.
- **Runs** appear as normal sessions in the Sessions list, tagged with the schedule name, so every existing tool works on them.

**Protocol additions:** `listSchedules`, `saveSchedule`, `deleteSchedule`, `runScheduleNow`, `listRuns {scheduleId?}`, `setScheduleEnabled`; events `schedule_run {scheduleId, runId, state}`; `Machine.nextRun`.

**Files:** daemon `schedules.ts`, `cron.ts` (own small parser, to avoid a new dependency; tested with DST changes and leap days), `triggers.ts`, `runs.ts`, wiring in `server.ts`; storage `~/.remote-control/schedules.json` via Phase 0's store. Android: `ui/screens/SchedulesScreen.kt`, `ScheduleEditSheet`, `Store.kt`, `RunsList`.

**Where it lives in the app:** to be decided with the mockups. Options are a section in the Sessions tab, a screen opened from Settings, or a fifth nav item. The earlier UI cleanup plan wants one entry point each and no duplicates, so it should be one.

**Tests:** cron next-run calculation (including DST and month ends), missed-run policy, budget cancellation, approval timeout, chain stop on failure, trigger de-duplication (one commit triggers one run), a daemon restart in the middle of a run (the run is marked "interrupted", not lost).

**Risks:** runaway cost (budgets plus a global "pause all schedules" switch, and a hard cap on concurrent scheduled runs, default 2). Overlapping runs of the same schedule (skip if the last run is still going, with a notice).

## 8. Phase 3 — Board core and saved comments (feature `boards`)

**Data model** (stored in the project at `<cwd>/.rc/boards/<boardId>/`):

```
board.json      { id, title, createdAt, frames: Frame[], links: Link[], version }
comments.json   Comment[]
versions/       snapshots (board.json copies) for history and restore
```

- `Frame` = `{id, title, x, y, w, h, device, source: {kind:"html", artifactId, version} | {kind:"wireframe", nodes}, status}`. Phase 3 supports only `html` frames, taken from existing Design Studio artifacts, so the board is useful before the editor exists.
- `Link` = an arrow between two frames (a flow), also reused later for prototype mode.
- `Comment` = `{id, frameId, anchor: {selector? , x, y}, author {name, role, device?}, text, createdAt, resolved, replies[], voiceNote?}`. Anchors use the same element-selector idea as current pins, with x and y as a fallback so the pin survives when the element changes.
- `status` = `draft | in_review | changes_requested | approved`.
- **Approval record:** `{frameId, version, by, at, note}` appended and never edited (this is the sign-off history).

**Behavior**
- A new **Board** page. Per section 4 of the global rules it gets 2 or 3 layout options first. Likely home: inside the Design tab (a "Designs / Boards" switch), so the bottom nav stays at four tabs.
- Pan and pinch-zoom canvas, frames at their real sizes, arrows between frames, a comment list with open and resolved filters, per-frame status.
- **Send open comments to the agent:** gathers open comments for a frame into one prompt and calls the existing `designStart` with `notes`, producing a new version. Comments get marked "sent", and resolve when the owner confirms.
- **Comment to task (#5):** a comment can create a GitHub issue through `gh`, or a queued session, and keeps the link.
- **Voice note on a comment (#6):** reuses the voice recorder. Stored as text from the phone's recognizer (no audio is kept unless the owner turns it on).
- **Approval record export (#7):** a "sign-off sheet" as PDF or HTML listing frames, versions, who approved and when.

**Protocol additions:** `boardList`, `boardGet`, `boardCreate`, `boardDelete`, `boardApply {ops[]}` (add or move frame, add link, set status), `commentAdd`, `commentReply`, `commentResolve`, `commentsSend {frameId}`, `commentToTask {commentId, kind}`, `approvalRecord`, `boardExport`.

**Files:** daemon `boards.ts`, `comments.ts`, `approvals.ts`, `server.ts`; Android `ui/screens/board/*`, `state/Board*.kt`.

**Tests:** operations on a board are atomic (two quick edits do not lose one), comment anchors keep working after a new version, send-to-agent builds the exact expected prompt, a deleted artifact leaves a frame with a "source missing" state, not a crash.

**Risks:** pin anchors drifting between versions (fallback coordinates and a "might have moved" label); a very large board (limit frames per board, limit comment size).

## 9. Phase 4 — Client collaboration (feature `boardShare`)

This phase opens a door to the internet, so it is the most security-sensitive part of the roadmap.

**Behavior**
- "Share board" creates a link with a **role** (`viewer`, `commenter`, `editor`), an expiry (default 7 days, max 30) and a revoke button. The list of active links and recent visitors is visible in the app.
- The client opens it in any browser. No app and no account. Optional extra: the owner sets a short passcode that the client enters, so a forwarded link alone is not enough.
- The client sees the board, adds comments with a name they type, replies, and presses **Approve** or **Request changes** on a frame. Presence (who is viewing) is shown. The owner gets a notification for each new comment and each approval.
- **Suggest mode (later in this phase):** client edits are held as suggestions until the owner accepts them.
- **Client status page (D):** a read-only page, with the same link system, showing frame statuses and build progress.

**How it is served**
- A **separate board server and a separate tunnel**, like `designShare` today, never the main control tunnel. A leaked board link must not reach sessions, terminals, files or git.
- The server serves a small web app from `daemon/web/` (built output) and one WebSocket per visitor on `/b/<token>`.
- The same web app is shown inside the Android app in a WebView for the owner, so there is **one** board UI to maintain.

**Security checklist (must pass before release)**
- Token per link, 256-bit random, stored hashed; role enforced on the server for every operation, not only in the UI.
- Comment and name text are rendered as text only. A test posts `<script>`, HTML and very long text and verifies nothing executes and size limits hold.
- Limits: max message size, max comments per visitor per minute, max visitors per link, max total comments per board. Failed token attempts are throttled and counted like the main server (`authguard.ts`).
- Strict `Content-Security-Policy`, no third-party scripts, no cookies shared with the control server.
- The board server can read only `<cwd>/.rc/boards/<id>/` and the referenced artifact folders. A path traversal test is required.
- Links expire and stop on daemon restart unless the owner re-opens them (or, as an option, are restored from a saved list).
- Clear in-app warning on creating an `editor` link: "Anyone with this link can change the board."

**Concurrency:** operations are applied in order by the daemon with "last change wins per element" and a version counter, plus live cursors and presence. A full CRDT is not planned unless real conflicts show up.

**Limit to state in the UI:** the board is reachable only while the computer is on and awake. The share sheet says so.

**Protocol additions:** `boardShare {boardId, role, hours, passcode?}`, `boardUnshare`, `boardShares`, events `board_visitor`, `board_comment`, `board_approval`.

**Tests:** role matrix (every operation under every role), rate limit, expiry and revoke closing live sockets, injection cases, traversal cases, two clients editing the same frame, reconnect and resume.

## 10. Phase 5 — Wireframe editor and AI helpers

**Editor** (inside the web app, so owner and client use the same tool):
- Scene graph of nodes `{id, type, x, y, w, h, props, children}`; renderer in SVG; tools for select, move, resize, align, duplicate, group, text (edit in place), rectangle, line, freehand, arrow, and layer list; undo and redo; snapping; touch-friendly handles.
- **Wireframe kit:** header, nav bar, tabs, button, input, checkbox, card, list, table, image placeholder, modal, empty-state block. Grey low-fidelity style on purpose.
- **Components from code (#9):** an agent scan of the project's real components adds them to the kit, matching what will be built.
- **Library decision:** custom SVG editor, or embed an open-source canvas for freehand only. Licence and size must be checked first (section 13).

**AI helpers** (all reuse `designStart` and one-shot agent calls):
- **Fill a frame from a prompt**, **wireframe to hi-fi** using `designTokens()`.
- **State variants (#4):** loading, empty and error versions next to a frame, linked by arrows.
- **Capture from running app (#1):** "Add to board" in the Preview tab creates a frame from the current page (a DOM snapshot with scripts removed, or a screenshot as a fallback).
- **Sitemap from code (#2):** the agent reads routes and creates a board with one frame per page and arrows for links.
- **Screenshot or sketch to wireframe (#3):** an image attachment is turned into nodes by a model that can read images. Needs a check that the chosen CLI supports image input (the protocol doc says it varies).
- **AI review (#11):** contrast, tap-target size, spacing consistency and missing states, reported as comments from "Reviewer".

**Tests:** scene graph operations and undo, serialization round trip, kit components render at all device sizes, and the agent prompt builders (asserting exact prompt text, as `prompt.test.ts` does today).

**Risks:** the editor is the largest single piece of work. Mitigation is to ship it in slices (select and move, then text, then kit, then drawing) behind the `boards` feature.

## 11. Phase 6 — From board to code

- **Build all approved screens (#12):** one session per approved frame, each in its own worktree and branch (existing worktree code), started through the scheduler's run engine so budgets and concurrency limits apply. A progress list shows working, needs you, ready to merge. Frames link to their session and PR ("implemented in PR #…").
- **Board to task plan (#13):** the agent reads the board and writes an ordered plan (shared components first, then screens). Each step can become a queued or scheduled session.
- **Design vs live overlay (#14):** the design and the Preview side by side or overlaid at the same width, with a list of visible differences (already described in the v3 follow-ups plan, section 3, and delivered here).
- **Design tokens sync (#8):** edits to tokens on the board are applied to the project's Tailwind config or CSS variables through an agent session, shown as a normal diff to review.
- **Presentation and export:** click-through "Present" mode using frame links; export PNG, PDF and HTML or zip.

**Tests:** build-all respects the concurrency limit and budgets; one failed frame does not stop the others; session to frame linking survives a daemon restart.

## 12. Phase 7 — Extras

| Item | Notes |
|---|---|
| Figma import as reference (#10) | Import frames as read-only images using a Figma personal token. **Not started until we verify Figma's current API terms, rate limits and image export rules.** |
| Session board view | A Kanban of sessions (Working, Needs you, Review, Merged). Most useful once Phases 2 and 6 create many sessions at once. |
| Recap on return | Two or three lines per session about what happened while the app was closed. |
| Webhook trigger for the scheduler | Needs a new authenticated endpoint on a separate path with an HMAC secret per schedule. Only after the security review in Phase 4 is reused. |

## 13. Open decisions (need the owner's answer before the matching phase starts)

| # | Decision | Needed before | Default if no answer |
|---|---|---|---|
| 1 | Order of Phases 2 and 3 (scheduler first or board first), or both in parallel | Phase 2 | Update, then Scheduler, then Board |
| 2 | Android app update via the daemon (APK download and install prompt), or only daemon update | Phase 1 | Daemon only; APK later |
| 3 | Client identity: secret link only, or link plus passcode | Phase 4 | Link plus optional passcode |
| 4 | Can the client edit directly, or comment only at first | Phase 4 | Commenter first, editor later |
| 5 | Is it acceptable that boards are reachable only while the computer is on | Phase 4 | Yes, and say so in the UI |
| 6 | Editor technology: custom SVG, or open-source canvas for freehand (licence check) | Phase 5 | Custom SVG |
| 7 | Web build tooling for `daemon/web/` (a bundler as a dev dependency, committed build output or built on install) | Phase 3 | A single bundler as a dev dependency, output built on `rc update` |
| 8 | Where Schedules and Boards live in the navigation | Phase 2 and 3 mockups | Boards inside the Design tab; Schedules inside the Sessions tab |
| 9 | Do scheduled runs ever get ask-before "nothing" | Phase 2 | Only inside a worktree |
| 10 | Which agent CLIs support image input for sketch-to-wireframe | Phase 5 | Test kiro and Claude before promising it |

## 14. Review Focus (for every phase)

1. New app with an old daemon: new UI is hidden, nothing crashes.
2. Old app with a new daemon: existing flows unchanged.
3. Anything reachable from a link or webhook cannot reach the control tunnel, files outside its folder, or any shell.
4. Every long-running automatic action has a budget, a timeout, and an off switch.
5. Every failure shows a readable reason in the app, not a silent stop.
6. No new file or setting rewrites existing user data without a backup.

## 15. Milestone checklist

- [x] Phase 0 foundations
- [x] Phase 0b copy text in chat (Android only, independent, can go first)
- [x] Phase 1 safe update (daemon and CLI), then app sheet, then optional APK path
- [x] Phase 2 scheduler: time rules and runs, then budgets and safety, then triggers and chains, then morning report
- [x] Phase 3 board core: model and storage, board screen, comments, send-to-agent, comment-to-task, approvals
- [x] Phase 4 client link: server and tunnel, roles, security tests, web client, notifications, suggest mode, status page
- [x] Phase 5 editor: scene graph, kit, tools, AI helpers, capture, sitemap, sketch import, AI review
- [x] Phase 6 board to code: build all approved, plan, overlay, tokens sync, present and export
- [x] Phase 7 extras (session board, recap, webhook trigger) — Figma import not started
