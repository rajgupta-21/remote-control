# Session name, lid timeout, network-switch crash, device picker, send-now, working line — design

Date: 2026-12-07 · Status: draft for approval

## Why

The user drives their laptop from the phone, often away from the desk and on the move. Five pain points:

1. Starting a session forces the first message to double as its name; they want to **name** a session.
2. Close-lid protection keeps the laptop awake forever; they want it to **time out** when they're not using rc.
3. Switching phone networks (Wi-Fi ↔ mobile data) **crashes the app** (process dies — confirmed by the user: the app disappears to the home screen).
4. The app auto-connects to the one remembered computer; they want to **choose among all paired computers** on launch.
5. A message typed while the agent works is queued; they want **"Send now"** (like the Claude Code client) instead of pressing Stop and retyping.

## Constraints

- **The user talks to Claude through rc itself.** Restarting the daemon cuts the conversation. So: plan → all Android work → daemon work last; the user restarts rc themselves.
- Android work must run against today's daemon. Features that need new daemon code stay hidden until the daemon advertises them.
- Keep existing patterns: `Store` actions, `Reducer` pure folds, `Sheet` components, `ToggleRow`/settings rows, daemon handlers in `server.ts`, constants files on both sides.

## Goals / non-goals / anti-goals

- Goals: the five items above; a crash log so future crashes are diagnosable from the phone.
- Non-goals: mid-turn message injection (ACP can't do it); waking a sleeping laptop remotely; syncing paired computers across phones.
- Anti-goals: an Android build that breaks against the current daemon; a "send now" that silently drops the rest of the queue; a lid timeout that lets the laptop sleep while an agent is working.

## Capability flags (shared mechanism)

- Daemon adds `features: string[]` to `Machine` (sent in `hello` and `machine` events). Values introduced here: `"sendNow"`, `"lidTimeout"`, `"newSessionTitle"`.
- Android `Machine.features: List<String> = emptyList()`. UI for a feature shows only when its flag is present. Today's daemon sends none → old behaviour.

## 1. Session name

**Today:** `NewSessionSheet` has one "Task" field → `newSession.prompt`; daemon derives `title` from it (`sessions.ts:119`), sends it as the first prompt (`:157`) and seeds the worktree branch from it (`server.ts:208`).

**Design:**
- Sheet gets a single-line **"Name"** field (optional) above **"Task"** (optional). Start is enabled when a project is chosen (as today); blank task → session starts idle (daemon already supports `prompt` absent).
- `NewSessionArgs` gains `title: String?`. `Store.newSession(..., title)`:
  - If machine has `newSessionTitle`: send `title` in the `newSession` body.
  - Else (today's daemon): create, then call existing `renameSession(id, title)` when title is non-blank. Rename failure is shown via `Store.errors` but the session stays open.
- Daemon: `newSession` accepts optional `title`; `create()` uses `title || prompt-derived || basename(cwd)` (trimmed, `TITLE_MAX_CHARS`); worktree slug seeds from `title || prompt || 'session'`.

## 2. Lid-protection timeout

**Today:** `Awake` engages lid protection for the daemon's whole life when the switch is on (`awake.ts` reconcile: `want = lid || active`).

**Design:**
- New config `lidTimeoutMin: number | null` (null = Always, the default — today's behaviour). Choices offered: Always, 15, 30, 60, 120 minutes.
- "In use" = a phone is connected **or** an agent turn is active. When neither holds, a timer of `lidTimeoutMin` starts; on expiry `Awake` treats lid wish as off (releases; the computer may sleep). Any client connect or activity cancels the timer and re-engages.
- `Awake` gains `setTimeout(min|null)` and `setClients(n)`; server calls `setClients` on WS connect/close. Reason `"timed_out"` added to `AwakeStatus.reason` so the phone can say "Paused — no phone for 30 min".
- Handler `setLidTimeout { minutes: number|null }` validates against the allowed set, saves config, broadcasts machine.
- Android: under the close-lid row, a "Keep awake after you leave" choice row (only when `lidTimeout` feature present and lid switch on). Subtitle warns: "After this, the laptop can sleep — open the lid to reach it again." `AwakeStatus` gains `lidTimeoutMin: Int? = null`.

## 3. Network-switch crash

**Confirmed:** the process dies (user observation). **Not yet confirmed:** which throw. Static review ruled out UI-launched coroutines (all guarded) and terminal offsets (both sides use UTF-16 lengths).

**Candidates, by likelihood:**
1. An uncaught exception in a `Store`/`Watcher` scope coroutine (`SupervisorJob` with no `CoroutineExceptionHandler` → default handler → process crash). The `RcClient.run` loop calls `networkUp()` → `ConnectivityManager.getNetworkCapabilities`, which only runs on a DNS failure (exactly a network switch) and is known to throw `SecurityException` on some Android 11 builds.
2. `LiveService.onStartCommand` → `startForeground` can throw `ForegroundServiceStartNotAllowedException` (Android 12+ from background; Android 15 once the daily dataSync budget is used). A reconnect re-merges session states, which can re-trigger `LiveService.update`.

**Design:**
- **Crash log first:** `RcApp` installs a default uncaught-exception handler that writes the stack trace + timestamp to `filesDir/crash.txt`, then chains to the previous handler. Settings shows "Last crash" (time + first lines, copy button) when the file exists. Next crash gives us the real cause.
- **Harden:**
  - `Store` and `Watcher` scopes get a `CoroutineExceptionHandler` that logs to the crash log and reports via `Store.errors` instead of killing the app.
  - `networkUp()` wrapped in `runCatching { … }.getOrDefault(true)`.
  - `LiveService.onStartCommand` wraps `startForeground` in try/catch → `stopSelf()` on failure.
- **Fast recovery:** `Store` registers `ConnectivityManager.registerDefaultNetworkCallback`; on `onAvailable` of a *different* network than the last one, call `client.reconnect()` (drop the dead socket, reset backoff, reset `goneSince`). This also prevents a handover DNS blip from counting toward "address changed".

## 4. Choose a computer on launch

**Today:** one pairing (`Prefs.pairing_enc`); pairing again overwrites; app auto-connects on start.

**Design:**
- `Prefs` stores `computers_enc`: encrypted JSON list of `SavedComputer(pairing: Pairing, lastUsedAt: Long)`, keyed by `pairing.id` (re-pairing the same computer replaces its entry — covers a changed tunnel URL). One-time migration moves `pairing_enc` into the list.
- `Prefs.active` (in-memory selection, not persisted across cold starts) drives `client.connect`. Cold start: **no auto-connect**; Home shows a **"Choose a computer"** bottom sheet: rows (name, OS-less, "last used 2 h ago"), tap to connect; "Pair a new computer" at the bottom. Dismissing leaves the app offline with the existing "Not connected" banner, whose action reopens the picker.
- Single computer: still shown (one tap) — the user explicitly doesn't want auto-connect.
- Switching while connected: Settings "Computer" row → same picker; picking another closes the socket, clears session state (as unpair does today), connects to the new one.
- Settings: per-computer "Forget" (long-press row in picker or in Settings list).
- `Store.reconnect()` uses the active computer, not "the" pairing.

## 5. Send now

**Today:** follow-ups during a turn queue on the daemon (`PROMPT_QUEUE_MAX`); `cancel` clears the queue.

**Design:**
- Daemon: queue items get ids (`QueuedPrompt.id`, included in the `queued` event as `queueId`). New handler `sendNow { sessionId, queueId }`: moves that item to the front, sets a flag so the ending turn does not clear the queue, calls `agent.cancel`. When the turn ends (`stopReason: cancelled`), `drain` sends it next and the rest follow in order. Pending permission requests are cancelled as with Stop. If the turn already ended, it is just the next to drain. Unknown id → `not_found`.
- Android: `Event.Queued` gains `queueId: String? = null`; `Item.Queued` carries it. `QueuedBubble` shows a **"Send now"** text button when the machine has `sendNow` and the item has an id. Tap → `Store.sendNow(id, queueId)`; the bubble shows "Sending…" until the reducer replaces it.

## 6. Live "working" line

**Today:** while a turn runs, the chat shows nothing until the first text, thought or tool line arrives; then it just stops growing while the agent works. Thought chunks already render as faint text (`ChatTab.kt:60`); the only live hint is the status dot.

**Design (Android only, no daemon change):**
- While the session state is `working` or `starting`, a single line pinned as the last row of the chat timeline: a small animated glyph + a **playful verb** + elapsed time, e.g. `✻ Untangling… · 14s`.
- Verbs are our own list (~40, e.g. Tinkering, Untangling, Sketching, Brewing, Rummaging, Pondering, Whittling, Mulling), picked at random, swapped every ~3 s (animated, see Motion). Not copied from any other product.
- When the latest event tells us more, a quiet suffix says what is actually happening:
  - latest item is a thought → `· thinking`
  - a tool is in progress (`activeToolId`) → `· <tool title>` (e.g. `· Editing Store.kt`)
  - agent text is streaming → `· writing`
  - `needs_you` → the line is replaced by the existing approval dock (no spinner).
- Elapsed time counts from the turn's start (`user` event timestamp, or when the line first appeared).
- **Motion** (all ease-in-out, `FastOutSlowInEasing`, using `Motion` duration tokens):
  - Line enter: fade in + rise 6 dp over `Motion.SLOW` (320 ms). Exit: fade out + settle down 4 dp over `Motion.MED` (200 ms), so the turn's last message doesn't jump.
  - Verb swap: `AnimatedContent` — old word fades out while sliding up ~8 dp, new word fades in rising from below; `Motion.SLOW`, slight stagger (outgoing first) so they never overlap legibly. Width changes animate with `animateContentSize` so the suffix glides instead of jumping.
  - Glyph: slow "breathing" — alpha 0.45 ↔ 1.0 and scale 0.9 ↔ 1.05 on an infinite `tween(1400, FastOutSlowInEasing)` with `RepeatMode.Reverse`, plus a gentle quarter-turn rotation each cycle.
  - Suffix change (thinking → Editing Store.kt → writing): cross-fade over `Motion.MED`.
  - Elapsed seconds: no animation (a ticking number that fades every second is noise).
- Reduced motion (existing `ANIMATOR_DURATION_SCALE == 0` check in `Composer.kt:81`): all of the above become instant swaps; glyph static at full opacity; the verb still changes.
- Disappears on `turn_end`/`done`/`idle`/`error`. Auto-scroll keeps it in view when the user is at the bottom.

## 7. Agent questions: highlighted, with selectable options

**Today (confirmed):** the daemon's ACP `initialize` advertises no `elicitation` capability (`acp.ts:76`). claude-agent-acp then puts `AskUserQuestion` in `disallowedTools` (`claude-agent-acp/dist/v1/acp-agent.js:8064`), so Claude can only ask in plain prose — no options can ever reach the phone. Plain-text questions also look like any other agent text.

**Design:**
- Daemon: advertise `clientCapabilities.elicitation = { form: {} }`; handle `elicitation/create` (mode `form`) like permission requests — store as a pending **question** on the session, append a `question` event `{ requestId, message, fields: [{ key, title, description, multi, options: [{ value, label, description }], customKey? }] }` (parsed from `requestedSchema.properties`: `oneOf`/`items.anyOf` → options; a plain string field whose key is the companion "Other" field → `customKey`), set state `needs_you`.
  - New handler `answerQuestion { sessionId, requestId, action: "accept"|"decline", values?: { [key]: string | string[] } }` → resolves ACP with `{ action: "accept", content: values }` or `{ action: "decline" }`; appends `question_resolved`. Cancel/Stop/end → `{ action: "cancel" }`.
  - Feature flag `"questions"`; unsupported (url mode) → `cancel`.
- Android: `Event.Question` / `Event.QuestionResolved`; `SessionUi.questions`. A **question card** in the approval-dock slot (above the composer), visually distinct: accent left border, "Claude is asking" header with a `?` icon, the question in larger text, options as tappable rows (radio for single, checkbox for multi) showing label + description, an "Other…" text field when `customKey` exists, buttons **Send answer** (enabled when every field has a value) and **Skip**. Multiple questions in one request render stacked in one card. Notification text: "Question: <message>".
- Plain-text questions (any agent, or older daemon): when a turn ends and the last agent text's final paragraph ends with `?`, that paragraph is shown in a highlighted "Waiting for your answer" callout and the composer placeholder becomes "Answer…". No options (none exist in prose).

## Order of work

1. Android: capability flags plumbing → crash log + hardening + network callback (3) → session name with rename fallback (1) → multi-computer storage + picker (4) → live working line (6) → question card + prose-question highlight (7) → send-now UI (5) and lid-timeout UI (2), both hidden behind flags.
2. Build + unit tests; user installs the APK.
3. Daemon (last): `features`, elicitation/questions (7), `newSession.title`, `sendNow`, lid timeout; plus the already-uncommitted tunnel "not found" restart and WSL distro quoting fixes. Daemon tests. User restarts rc.

## Left to the builder

Exact copy text, row layouts within the existing design tokens, test names, and how the picker sheet animates (use existing `Sheet`).

## Revisions after prototype review (2026-12-07)

- **Prototype approved** (`docs/prototype/2026-12-07-batch/index.html`) with these changes:
- **Question card follows Claude's own question picker:**
  - numbered options (`1.`, `2.`, …), each with its description indented under the label
  - a `❯` marker and accent colour on the chosen option
  - a last option, "Type something…", which opens an inline text box
  - multi-select rows show `[ ]` / `[✓]`
  - more than one question → a header row of question tabs (`☐ Database  ☐ Checks  ✓ Submit`); answering a single-select question moves to the next tab automatically
  - a final **Submit** tab lists the answers, with **Submit answers** and **Cancel** buttons
  - one single-select question with no text: tapping an option sends the answer straight away
- **"Send now"** is a plain text button with no icon.
- **8. Chat opens at the latest output.**
  - **Cause (from code, `ChatTab.kt:49-52`):** auto-scroll only runs while `atBottom`, i.e. the last visible index ≥ total − 2. When a session opens, its history arrives in bursts, and one recomposition can add many items. `atBottom` then turns false and scrolling stops near the start. Also, `scrollToItem(lastIndex)` puts the *top* of the last item at the top of the screen, so a long final message is shown from its first line.
  - **Fix:** a "follow" mode that starts on. While it is on, every timeline change scrolls to the very end (the last item plus the working line). It turns off only when the user drags upward, and turns back on when they scroll back to the bottom. While it is off, a small "↓ Latest" pill (bottom-right, above the composer) jumps to the end and turns it back on.
