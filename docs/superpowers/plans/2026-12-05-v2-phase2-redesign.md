# v2 Phase 2 — Design system and core redesign — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rebuild the app on the approved Graphite · azure design system (with Paper/System themes), redesign Home, Sessions, the session shell, Chat + composer, approval dock, Settings, New session and Reconnect, and remove the keyboard/overflow bug class — plus the daemon support these screens need (approval queue, queued follow-ups, image/file attachments, context usage).

**Architecture:** Theme tokens become state-backed so the whole app re-colours from one setting. A single screen scaffold (`RcScreen`: fixed header / weighted scrolling content / fixed bottom bar, IME + system-bar insets applied once) is used by every screen. Daemon gains a per-session prompt queue, a pending-approval list and ACP prompt content blocks.

**Tech Stack:** Kotlin, Jetpack Compose (Material3 base), Robolectric + compose-ui-test for JVM UI tests; Node/TS daemon with `node --test`.

**Spec:** `docs/superpowers/specs/2026-12-05-remote-control-v2-design.md` — Delivery order phase 2; sections "Keyboard and insets rules", "Design system (approved)", "Approval queue", "Attachments in prompts", Goals 9, 10, 13; approved prototype `.superpowers/brainstorm/81124-1796459544/content/prototype-v1.html` (screens Home, Sessions, New session, Settings, Can't reach, Chat, Approval, Agents).

## Global Constraints

- Palette Graphite (default) exactly: base `#0E0F12`, raised `#17191E`, raised2 `#1F2228`, sunken `#0A0B0D`, hair `#25282F`, text `#ECEDF0`, soft `#9A9DA8`, faint `#5E626D`, accent `#5B8CFF`, accentHi `#8FB0FF`, accentWash `#245B8CFF` (14 %), amber `#F2B45A`, mint `#4FD08F`, coral `#F07272`, sky `#6FC3E8`; syntax keyword `#C792EA`, string `#A5D6A7`, function `#82AAFF`, number `#F78C6C`, type `#FFCB6B`, comment = faint italic. Paper: base `#F7F6F3`, raised `#FFFFFF`, raised2 `#F0EFEB`, sunken `#EFEEEA`, hair `#E6E4DE`, text `#1A1B1E`, soft `#5F6168`, faint `#9A9CA3`, accent/accentHi `#2F62F5`, amber `#C27C12`, mint `#1E9E62`, coral `#D64545`, sky `#2B8FC2`, syntax keyword `#8A3FD1`, string `#2E7D32`, function `#1F5FD1`, number `#C2410C`, type `#A16207`. Midnight is dropped.
- Themes: `graphite` (default), `paper`, `system` (graphite/paper by system dark mode).
- Type: Instrument Sans UI, JetBrains Mono code; scale 11 / 11.5 / 12.5 / 13 / 16 / 22 sp × text-size setting (small 0.92, default 1.0, large 1.12); code size setting 10 / 11 / 12 sp (default 11). Sentence case; no all-caps, no pill badges, no letter tiles; status = small dots; one accent for live/tappable.
- Layout: 18 dp gutter, group radius 16 dp, control radius 12 dp, line icons 16 dp / 1.6 stroke.
- Insets rule: every screen root uses `RcScreen` (applies `systemBarsPadding` + `imePadding` once). Content is `weight(1f)` and scrolls; bottom bars/docks are outside the scroll and never taller than 45 % of the available height; any variable text inside them is capped and scrolls internally.
- Approval dock: command box ≤ 4 lines collapsed (≤ 2 while IME visible), tap to expand to ≤ 200 dp with internal scroll; Deny + Allow always visible.
- Motion: shimmer on running step, pulse on live dots, sheet/dock slides; all off when system "remove animations" is on (existing `animationsOff()`).
- Tunables live in `daemon/src/constants/index.ts` and `android/.../constants/Constants.kt`.
- Protocol changes are written to `docs/protocol.md` in the task that makes them.

## Review Focus

1. **A 60-line command on a 360×640 dp phone at font scale 1.3 with the keyboard open** → Deny and Allow still on screen and tappable. Test in Task 9.
2. **Prompt sent while the agent is working, then the phone disconnects** → the follow-up still runs after the current turn (queue lives on the daemon), and appears once in the chat after replay. Test in Task 2.
3. **Two sub-agents ask for approval at once** → both are answerable, in order, and answering one does not drop the other. Tests in Tasks 1 and 9.
4. **Image attached to a CLI without image support** → the prompt still goes through, with the saved file path in the text, and the attachment file never shows up in Changes / git status. Test in Task 3.
5. **Switching theme or text size while a session is streaming** → no crash, no lost scroll position, everything re-colours (no hard-coded colours left). Tests in Tasks 4 and 13.

---

### Task 1: Daemon — pending approval list

**Files:** Modify `daemon/src/types/protocol.ts`, `daemon/src/sessions.ts` (`view()`), `docs/protocol.md`. Test `daemon/test/sessions.test.ts`.

**Interfaces:** `SessionSummary.pending: PermissionRequest[]` (oldest first); `pendingPermission` stays = `pending[0]` for old notification code.

- [ ] **Step 1: Failing test** `two concurrent permission requests are both listed in order; answering the first leaves the second` — use `fakeAdapter` with a fake agent mode that issues two `session/request_permission` calls without waiting (extend `test/fake-agent.ts` with a `TWO_PERMS` prompt trigger), assert `view().pending.map(p => p.requestId)` has length 2, answer first → length 1 and remaining is the second.
- [ ] **Step 2:** `node --test test/sessions.test.ts` → FAIL.
- [ ] **Step 3:** Implement; document in `docs/protocol.md` SessionSummary.
- [ ] **Step 4:** Run → PASS. **Step 5:** Commit `daemon: list every pending approval`.

### Task 2: Daemon — queued follow-ups

**Files:** Modify `daemon/src/sessions.ts`, `daemon/src/server.ts` (`prompt` handler), `daemon/src/types/protocol.ts`, `docs/protocol.md`. Test `daemon/test/sessions.test.ts`, `daemon/test/server.test.ts`.

**Interfaces:**
- `SessionManager.prompt(id, text, attachments?)` — if a turn is running, push onto `s.queue` (max `PROMPT_QUEUE_MAX = 5`, else `ConflictError('queue full')`), append event `{kind:'queued', text, position}` and return; when a turn ends (any stop reason except error/ended), shift the next queued prompt and start it.
- `cancel(id)` clears the queue and appends `{kind:'queue_cleared', count}`.
- `SessionSummary.queued: number`.
- Server `prompt` no longer throws "still working"; still `conflict` for ended sessions.

- [ ] **Step 1: Failing tests:** prompt during a running turn → `queued` event with position 1, `summary.queued === 1`, and after the first turn ends a `user` event for the queued text follows and runs; cancel during a turn with 2 queued → `queue_cleared {count:2}`, queued 0, nothing else runs; 6th queued → conflict. Server test: client sends prompt, disconnects, queued prompt still runs (events present in `sessions.log(id)`), and a reconnecting client replaying from 0 sees exactly one `user` event for that text.
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** Run → PASS.
- [ ] **Step 5:** Commit `daemon: queue follow-up prompts while a turn runs`.

### Task 3: Daemon — attachments in prompts

**Files:** Create `daemon/src/attachments.ts`. Modify `daemon/src/acp.ts` (`prompt` takes content blocks; record `promptCapabilities` from `initialize`), `daemon/src/sessions.ts`, `daemon/src/server.ts` (`prompt`, `newSession` accept `attachments`), `daemon/src/constants/index.ts` (`WS_MAX_PAYLOAD = 8 * 1024 * 1024`, `ATTACHMENT_MAX_BYTES = 5 * 1024 * 1024`, `ATTACH_DIR = '.remote-control/attachments'`), `docs/protocol.md`. Test `daemon/test/attachments.test.ts`, `daemon/test/acp.test.ts`.

**Interfaces:**
- `type Attachment = { kind: 'image'; mime: string; dataB64: string; name?: string } | { kind: 'file'; path: string }`.
- `toContentBlocks(text: string, atts: Attachment[], o: { cwd: string; imageOk: boolean }): ContentBlock[]` — text block first; image → `{type:'image', mimeType, data}` if `imageOk`, else write `<cwd>/.remote-control/attachments/<random>.<ext>`, append `\n\n[Attached image: <relative path>]` to the text, and make sure `.remote-control/` is listed in `<git dir>/info/exclude` (append once); file → `{type:'resource_link', uri:'file://<abs>', name:<basename>}` after `safeResolve(cwd, path)`. Reject images over `ATTACHMENT_MAX_BYTES` or non-`image/*` mime with `BadRequest`.
- `AcpAgent.prompt(sessionId, blocks: ContentBlock[])`; `AcpAgent.imageOk: boolean` from `agentCapabilities.promptCapabilities.image`.
- The `user` event gains `attachments: {kind, name?, path?}[]` (no image data) so the phone shows chips.

- [ ] **Step 1: Failing tests:** image with `imageOk:true` → image block with same base64; `imageOk:false` → file written under `.remote-control/attachments/`, path in text, `.git/info/exclude` contains `.remote-control/` exactly once after two calls, and `git status --porcelain` in that repo is empty; 6 MB image → BadRequest; `../x` file path → BadRequest; fake agent receives the blocks (acp.test).
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** Run `npm test && npm run typecheck` → PASS.
- [ ] **Step 5:** Commit `daemon: image and file attachments in prompts`.

### Task 4: Android — themeable tokens, Graphite/Paper, text and code size

**Files:** Rewrite `android/.../ui/theme/Tokens.kt`, `Type.kt`, `Theme.kt`; modify `data/Prefs.kt` (keys `theme`, `textSize`, `codeSize`, `haptics`), `MainActivity.kt` (collect prefs → `RcTheme(theme, textScale, codeSp)`), `diff/Highlight.kt` (use `Rc.syntax*`). Test `ui/theme/TokensTest.kt` (rewrite).

**Interfaces:**
- `data class RcPalette(base, raised, raised2, sunken, hair, text, soft, faint, accent, accentHi, accentWash, amber, amberWash, mint, mintWash, coral, coralWash, sky, synKeyword, synString, synFunction, synNumber, synType, onAccent: Color, dark: Boolean)`; `val Graphite: RcPalette`, `val Paper: RcPalette`.
- `object Rc` keeps every existing property name (so call sites compile) but each colour is a getter reading `Rc.palette` (a `mutableStateOf(Graphite)` set by `RcTheme`); new: `raised2`, `onAccent`, `syn*`. `keyword` maps to `synKeyword`.
- `object RcType` styles become getters that apply `Rc.textScale` / `Rc.codeSp` and current colours. Add `mono(sizeSp)` helper.
- `enum class ThemePref { graphite, paper, system }`, `enum class TextSize(val scale: Float) { small(0.92f), default(1f), large(1.12f) }`.
- `@Composable fun RcTheme(theme: ThemePref, textSize: TextSize, codeSp: Int, content)` — resolves system dark mode, sets palette/scale, Material colour scheme, status/nav bar icon colours (light icons on Graphite, dark on Paper).

- [ ] **Step 1: Failing tests:** Graphite and Paper values equal the Global Constraints hex values; `Rc.base` follows `Rc.palette` after switching to Paper; `RcType.body13.fontSize == 13.sp * 1.12` with `TextSize.large`; `RcType.mono11.fontSize == 12.sp` when codeSp = 12; layout tokens unchanged.
- [ ] **Step 2:** `./gradlew :app:testDebugUnitTest --tests '*TokensTest*'` → FAIL.
- [ ] **Step 3:** Implement; replace any raw `Color(0x…)` in `ui/` with tokens (`grep -rn "Color(0x" app/src/main/java/dev/remotecontrol/ui` → only Tokens.kt).
- [ ] **Step 4:** Run → PASS. **Step 5:** Commit `android: Graphite and Paper themes, text and code size`.

### Task 5: Android — UI test harness and RcScreen scaffold

**Files:** Modify `gradle/libs.versions.toml`, `app/build.gradle.kts` (add `testImplementation` robolectric `4.14.1`, `androidx.test.ext:junit:1.2.1`, compose `ui-test-junit4`; `debugImplementation` compose `ui-test-manifest`; `testOptions { unitTests.isIncludeAndroidResources = true }`). Create `ui/components/RcScreen.kt`. Test `ui/components/RcScreenTest.kt`.

**Interfaces:**
- `@Composable fun RcScreen(header: @Composable () -> Unit = {}, bottom: (@Composable () -> Unit)? = null, maxBottomFraction: Float = 0.45f, content: @Composable ColumnScope.() -> Unit)` — Column(fillMaxSize, background base, systemBarsPadding, imePadding): header; Box(weight 1f) { content }; bottom wrapped in `Modifier.heightIn(max = maxHeight * maxBottomFraction)` measured with `BoxWithConstraints`.
- Test helper `fun ComposeContentTestRule.smallPhone(fontScale = 1.3f, content)` — sets `LocalDensity` font scale and a 360×640 dp root via Robolectric `@Config(qualifiers = "w360dp-h640dp")`.

- [ ] **Step 1: Failing test:** content with 200 lines + a bottom with a button tagged `"bottom-btn"` on a 360×640 small phone → `onNodeWithTag("bottom-btn").assertIsDisplayed()`; bottom with 100 lines of text never exceeds 45 % of root height (assert bounds).
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** Run → PASS.
- [ ] **Step 5:** Commit `android: compose UI test harness and RcScreen scaffold`.

### Task 6: Android — component kit and icons

**Files:** Rewrite `ui/components/Basics.kt`, `Controls.kt`, `Sheet.kt`, `BottomNav.kt`; create `ui/components/Tabs.kt`; add vector drawables `ic_mic, ic_image, ic_at, ic_spark, ic_bell, ic_cloud, ic_qr, ic_lock, ic_expand, ic_globe, ic_eye, ic_msg, ic_copy, ic_trash, ic_refresh, ic_x, ic_right, ic_left, ic_zap, ic_play, ic_cup, ic_signal` (24-unit paths from the prototype's `P` map, stroke 1.6, `strokeLineCap/Join round`, tint applied in code). Test `ui/components/ComponentsTest.kt`.

**Interfaces (new or changed):**
- `StatusDot(state, pulse = state == working || needs_you)` — 6 dp dot with 3 dp halo wash; pulse via infinite transition unless `animationsOff()`.
- `Chip(text, icon: Int? = null, selected = false, dropdown = false, onClick)` — selected uses accent wash/hi.
- `IconBtn(res, contentDescription, onClick, tint = Rc.soft)` — 34 dp touch target, 10 dp radius.
- `Segmented(options, selected, onSelect)` — sunken track, raised2 selected (prototype `.seg`).
- `ScrollTabs(tabs: List<TabSpec(id, label, count: Int? = null, alert: Boolean = false)>, selected, onSelect)` — horizontally scrollable strip, accent 2 dp underline, faint count, coral alert dot.
- `ActionBar(content: RowScope.() -> Unit)` — hairline top, base background, 10 dp vertical padding (bottom bars).
- `RcSheet(onDismiss, title, actions: (@Composable RowScope.() -> Unit)? = null, content)` — scrolling body, actions pinned under it and above IME.
- `RcButton` gains `ButtonKind.Danger` (coral wash/coral), icon slot.
- `BottomNav(selected, onSelect)` — Home · Sessions · Settings, accent icon tint on selected.

- [ ] **Step 1: Failing tests** (Robolectric): `ScrollTabs` shows count and alert dot and calls `onSelect("git")`; `Segmented` selection callback; `RcSheet` pinned action visible with 100-line body on small phone; `StatusDot` renders with animations off (no infinite transition when `animationsOff()` true — assert `mainClock.autoAdvance` idle succeeds).
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** Run → PASS.
- [ ] **Step 5:** Commit `android: component kit and icons for the redesign`.

### Task 7: Android — model, reducer and Store for v2 session data

**Files:** Modify `model/Protocol.kt` (SessionSummary `pending: List<PermissionRequest>`, `queued: Int`; `Event.Queued(text, position)`, `Event.QueueCleared(count)`; `Event.User` gains `attachments`), `model/State.kt` (`SessionUi.pending: List<PermissionRequest>`, `queued: Int`, `context: ContextUse? (used, size)`, `costUsd: Double?`; `Item.UserMsg.attachments: List<AttachmentChip>`; `Item.Queued(id, text)`), `state/Reducer.kt`, `state/HelloMerge.kt`, `state/Store.kt` (`prompt(id, text, attachments: List<OutAttachment> = emptyList())`, `newSession(..., attachments)`), `service/Notifier*.kt` (use `pending.firstOrNull()`), all UI references to `pending`. Tests `state/ReducerTest.kt`, `model/ProtocolTest.kt`.

**Interfaces:** `data class OutAttachment(kind: String, mime: String? = null, dataB64: String? = null, path: String? = null, name: String? = null)`; reducer handles `usage_update` (`used`, `size`, optional `cost.amount` USD → `costUsd` running total), `queued` → append `Item.Queued` and `queued = position`, `queue_cleared` → drop `Item.Queued` items, `queued = 0`; a `user` event whose text matches the oldest `Item.Queued` replaces it (so a queued prompt shows once).

- [ ] **Step 1: Failing tests:** two `permission` events → `pending.size == 2`, `permission_resolved` for the first → only the second remains; `queued` then `user` with same text → exactly one `UserMsg`, no `Queued`; `queue_cleared` removes queued items; `usage_update {used:29314,size:1000000}` → `context.used == 29314`; hello summary with `pending` array parses.
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** Run → PASS.
- [ ] **Step 5:** Commit `android: pending list, queued prompts, attachments and context usage in state`.

### Task 8: Android — session shell and Chat

**Files:** Rewrite `ui/screens/session/SessionScreen.kt`, `ChatTab.kt`, `ToolLine.kt`, `SlashMenu.kt`, `ui/components/Composer.kt`; create `ui/screens/session/AttachSheet.kt`. Test `ui/screens/session/ChatTest.kt`.

**Interfaces:**
- `SessionScreen(id, onBack)` uses `RcScreen`: header = back · title/“project · branch · tool” · overflow (Stop, End session); `ScrollTabs` with tabs Chat · Changes(count fromSession) · Files · Agents(count) — later phases add Git, Preview, Terminal by appending `TabSpec`s to `sessionTabs(state)` (a function in `SessionScreen.kt`).
- Chat body: day label, user bubble (raised, 16/16/4/16 radius, attachment chips above text), agent markdown, tool lines (one line, kind icon, mono path, +/−, tap expands output; running step shimmers), plan block (left hairline, done struck-through faint, current with live dot), `Item.Queued` shown as a faint bubble "Queued · will send after this turn".
- `Composer(state)`: chips row = model chip, mode chip, context ring (`ContextRing(used, size)` 12 dp conic) + "N% context", Stop chip while working; input row = `+` (opens `AttachSheet`: Photo — `PickVisualMedia` image → JPEG/PNG bytes ≤ 5 MB re-encoded at ≤ 1600 px long edge; File — @ picker over `Store.listFiles` from session root, search box filters), multi-line field (max 6 lines then scrolls), send. Attachments show as removable chips above the input. Placeholder: ended → "This session has ended"; working → "Queue a follow-up…"; else "Reply, @ a file, / for commands". Send is enabled while working (queues). `/` opens SlashMenu above the input (max 5 rows, scrolls).
- Mic is not shown until Phase 7.

- [ ] **Step 1: Failing tests:** composer send enabled while working and calls `onSend`; with 3 attachments chips render and remove works; queued item text renders; tool line tap expands output; header shows `storefront · feat/checkout · Claude Code`.
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** Run → PASS.
- [ ] **Step 5:** Commit `android: redesigned session shell, chat and composer with attachments and queueing`.

### Task 9: Android — approval dock (the bug fix) with queue

**Files:** Rewrite `ui/screens/session/ApprovalDock.kt`; create `ui/screens/session/RiskHints.kt`. Test `ui/screens/session/ApprovalDockTest.kt`, `RiskHintsTest.kt`.

**Interfaces:**
- `ApprovalDock(pending: List<PermissionRequest>, cwdName: String, onAnswer: (requestId, optionId) -> Unit, onReplyInstead: (requestId, rejectOptionId, text) -> Unit)` — header dot + `approvalTitle(kind)` + "i of N ›" stepping (tap advances; index clamps when list shrinks); command box per Global Constraints with fade + "Show all N lines" / "Show less"; `riskHints(req, cwdName): List<Hint(icon, text)>` row; buttons Deny (ghost) · Allow (primary, weight 1.4); secondary row "Always allow <first word>" and "Reply instead". "Reply instead" or IME visible → a single-line field "Tell <agent> what to do instead…" with send; send = reject + prompt.
- `riskHints`: folder name always; `execute` kind with `curl|wget|http|npm (i|install)|pip install|git push` → "uses network"; `rm -rf|git reset --hard|DROP ` → "destructive"; edit/delete/move kinds → "writes <first path>"; kind `fetch` → "uses network".
- Amber 40 % border, 20 dp radius, shadow; entrance slide-up (respects animations off).

- [ ] **Step 1: Failing tests (Review Focus 1 and 3):** 60-line command on `smallPhone(fontScale = 1.3f)` with IME simulated (wrap in a Box with `Modifier.windowInsetsPadding` fake: set `WindowInsets.ime` via `LocalWindowInsets`-free approach — host the dock in `RcScreen` inside a 360×380 dp root to model the keyboard-reduced space) → `Allow` and `Deny` `assertIsDisplayed()` and clickable; expanded command keeps buttons displayed; pending list of 2 → shows "1 of 2", answering the first shows the second's command; `riskHints` cases for `npm install x` (network), `rm -rf build` (destructive), edit kind (writes path).
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement and wire into `SessionScreen` (dock replaces composer while `pending` is non-empty).
- [ ] **Step 4:** Run → PASS. **Step 5:** Commit `android: approval dock that never hides Allow; approval queue and risk hints`.

### Task 10: Android — Home and Sessions

**Files:** Rewrite `ui/screens/HomeScreen.kt`, `ui/HomeModel.kt` (keep tested functions, add new), `ui/UsageChart.kt`, `ui/screens/SessionsScreen.kt`. Tests `ui/HomeModelTest.kt` (extend), `ui/screens/HomeScreenTest.kt`.

**Interfaces:**
- Home (`RcScreen`): header = machine name + status dot, subline `homeSubline(machine, conn)` e.g. "Cloudflare tunnel · 48 ms · lid-close protected" / "keep the lid open"; sections Needs you (amber dot, first pending detail in mono, "Review" link), Running (live/ok dots, activity line, +/−), Today (cost or credits big number, "tokens · sessions · tool calls" line, 7-bar chart with today's bar accent); bottom = quick bar "New task in <last project>…" (tap → New session sheet). "Running on your laptop" section is added in Phase 5 (leave a `// Phase 5` hook-free omission; do not render an empty section).
- Sessions: title + "+" icon; search field filtering titles/projects client-side; `Segmented` Active (count) / History; Active grouped by project with dot, title, "tool · state · age", Review link for needs_you; History rows with Resume / Retry links.
- `fun homeSubline(m: Machine?, c: Conn): String`, `fun sessionMeta(s: SessionSummary, now: Long): String`.

- [ ] **Step 1: Failing tests:** `homeSubline` for online+lidProtected → "Cloudflare tunnel · 48 ms · lid-close protected", online+!lid → "… · keep the lid open", unreachable addressGone → the reconnect copy; `sessionMeta` for needs_you → "Claude Code · needs approval · 6m"; Home screen with one needs_you session shows "Review" and tapping calls `onOpen(id)`; Sessions search "cart" filters to matching rows.
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** Run → PASS.
- [ ] **Step 5:** Commit `android: redesigned Home and Sessions`.

### Task 11: Android — New session sheet and Agents tab

**Files:** Rewrite `ui/screens/NewSessionSheet.kt`, `ui/screens/FolderPicker.kt`, `ui/screens/session/AgentsTab.kt`. Test `ui/screens/NewSessionSheetTest.kt`.

**Interfaces:**
- New session (`RcSheet`, 84 % height): Project chips (recent + Browse → FolderPicker), Tool `Segmented` (installed CLIs from `machine.clis`), Model chips (from `agentInfo` of last session for that tool if known, else hidden), Ask before `Segmented` (Everything / Risky actions / Nothing, default from Settings), Task field (min 3 lines, max 8 then scroll) with attachment row (Screenshot/Photo, @ File), pinned "Start session". Worktree toggle arrives in Phase 7.
- Agents tab: grouped list — Working now (main + indented sub-agents with dot, activity, mono elapsed), Session group (tokens in/out if known, cost, context bar).

- [ ] **Step 1: Failing tests:** Start disabled without project; with 100-line task text on small phone the Start button stays displayed; Tool segment lists only installed CLIs.
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** Run → PASS.
- [ ] **Step 5:** Commit `android: redesigned new-session sheet and agents tab`.

### Task 12: Android — Settings, Reconnect and pairing screens

**Files:** Rewrite `ui/screens/SettingsScreen.kt`, `pairing/PairScreens.kt` (restyle only); create `ui/screens/ReconnectScreen.kt`; modify `ui/AppNav.kt` (show Reconnect full-screen when `conn` is `Unreachable(addressGone = true)` or `Rejected`, with "Scan new code" → Scan, "Try again" → reconnect). Test `ui/screens/SettingsScreenTest.kt`, `ReconnectScreenTest.kt`.

**Interfaces:**
- Settings groups (prototype): Computer (name · os · paired; tunnel host + latency; "Scan a new pairing code"), caption about address changes; Keep awake (while tasks run — status only; lid-close: "On (<method>)" mint or "Keep the lid open"); Notify me when (approval, finished, failed); Appearance (Theme picker sheet Graphite/Paper/System, Text size Small/Default/Large, Code font size 10/11/12, Haptics switch); Coding tools (each CLI: version · logged in dot); Defaults (Ask before default → stored pref used by New session); Battery exemption row (existing); About (app version).
- `ReconnectScreen(name, lastSeen, reason: AddressGone|Rejected, onScan, onRetry)` — coral dot, title "Can't reach <name>", body per reason, two steps (`rc pair`, scan), buttons Scan new code (primary) / Try again (ghost), footnote "Tasks keep running on the computer while you're away."

- [ ] **Step 1: Failing tests:** choosing Paper in the theme sheet writes `theme=paper` to prefs (fake Prefs via in-memory DataStore); lid row shows "Keep the lid open" when `lidProtected=false`; Reconnect shows "Scan new code" and calls `onScan`.
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** Run → PASS.
- [ ] **Step 5:** Commit `android: redesigned settings with appearance options; reconnect screen`.

### Task 13: Insets audit, theme switch under load, and build

**Files:** Modify any screen failing the audit. Test `ui/InsetsAuditTest.kt`.

- [ ] **Step 1: Failing/guard tests:** for each screen with an input or bottom bar — Chat composer, Approval dock, New session sheet, Manual pair, Settings (theme sheet), Sessions search — render on `smallPhone(1.3f)` in a 360×380 root (keyboard-reduced) and assert the primary action is displayed. Theme switch test: a ChatTab with 2,000 streamed items, switch `Rc.palette` to Paper mid-composition → no exception and first visible item index unchanged (Review Focus 5). `grep -rn "Color(0x" app/src/main/java/dev/remotecontrol/ui | grep -v Tokens.kt` → empty.
- [ ] **Step 2:** Run → note failures. **Step 3:** Fix each by moving content into `RcScreen` content / capping bottom content. **Step 4:** `./gradlew :app:testDebugUnitTest` → all PASS; `./gradlew :app:assembleRelease` → APK < 15 MB.
- [ ] **Step 5:** Commit `android: insets audit across screens`.
