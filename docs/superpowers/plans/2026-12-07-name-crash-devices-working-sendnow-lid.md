# Session name, crash fix, computer picker, working line, send-now, lid timeout — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship the six items of the spec: Android first (works against today's daemon), daemon last.

**Architecture:** Android reads a new `Machine.features` list to decide whether daemon-backed UI (send-now, lid timeout, title-on-create) is shown; everything else is phone-only. Daemon changes are additive handlers/fields.

**Tech Stack:** Kotlin, Jetpack Compose, kotlinx.serialization, DataStore, OkHttp, JUnit + Robolectric; Node 22 TypeScript daemon, `node --test`.

**Spec:** `docs/superpowers/specs/2026-12-07-session-name-lid-timeout-crash-devices-sendnow-design.md`

## Global Constraints

- Never restart / reinstall the running rc daemon; the user does that.
- Android build: `cd android && JAVA_HOME=$HOME/.local/jdk-21 ./gradlew -Dorg.gradle.java.home=$HOME/.local/jdk-21 :app:testDebugUnitTest :app:assembleDebug --console=plain -q`
- Daemon tests: `cd daemon && npm test`
- Feature flag strings: `"sendNow"`, `"lidTimeout"`, `"newSessionTitle"`.
- Lid timeout choices (minutes): `null` (Always, default), 15, 30, 60, 120.
- Working-line verb swap every 3000 ms; enter 320 ms (`Motion.SLOW`) fade + 6 dp rise; exit 200 ms (`Motion.MED`) fade + 4 dp; glyph breathing `tween(1400, FastOutSlowInEasing)` reverse; reduced motion → instant.
- Our own verb list; nothing copied from another product.
- No commits unless the user asks.

## Review Focus

1. Old daemon (no `features`): new APK must behave exactly as before for send-now/lid; name falls back to `renameSession`. Test: `Machine` decodes without `features` → empty list.
2. Upgrading the app with one saved pairing: it must appear in the computer list (migration). Test in `ComputersTest`.
3. Re-pairing the same computer (new tunnel URL) must replace, not duplicate. Test in `ComputersTest`.
4. Send-now on the last queued item while the turn is finishing: daemon must not drop it. Test in daemon `sessions` test.
5. Lid timeout must never release while an agent is working. Test in daemon `awake` test.

---

### Task 1: Android crash hardening + crash log + network-change reconnect

**Files:** Create `android/app/src/main/java/dev/remotecontrol/data/CrashLog.kt`; modify `RcApp.kt`, `state/Store.kt`, `service/Watcher.kt`, `service/LiveService.kt`, `net/RcClient.kt`, `ui/screens/SettingsScreen.kt`. Test: `android/app/src/test/java/dev/remotecontrol/data/CrashLogTest.kt`, `net/RcClientTest.kt`.

**Produces:** `object CrashLog { fun install(ctx: Context); fun record(t: Throwable, where: String); fun read(ctx): String?; fun clear(ctx); val handler: CoroutineExceptionHandler }`; `RcClient.networkChanged()` (reconnect now, reset backoff and `goneSince`).

- [ ] Test `CrashLogTest`: `format(t, where, nowMs)` contains `where`, exception class and first stack frame; file round-trips through `write`/`read`/`clear` in a temp dir.
- [ ] Implement CrashLog (writes `filesDir/crash.txt`, keeps last 16 KB; `install` chains `Thread.getDefaultUncaughtExceptionHandler`).
- [ ] Store/Watcher scopes `+ CrashLog.handler` (records and sets `Store.errors`); `networkUp` in `runCatching{}.getOrDefault(true)`; `LiveService.onStartCommand` startForeground in try/catch → `stopSelf()`.
- [ ] Store registers `registerDefaultNetworkCallback`; `onAvailable(network)` different from last → `client.networkChanged()`.
- [ ] Settings: "Last crash" group item (time + first line, tap copies full text, "Clear") only when log exists.
- [ ] Build + tests pass.

### Task 2: Feature flags + session name

**Files:** `model/Protocol.kt` (`Machine.features: List<String> = emptyList()`), `state/Store.kt`, `ui/screens/NewSessionSheet.kt`. Test: `model/ProtocolTest.kt`.

- [ ] Test: Machine JSON without `features` → `emptyList()`; with `["sendNow"]` → contains it.
- [ ] `NewSessionArgs.title: String = ""`; sheet adds single-line "Name" field (placeholder "Optional — e.g. Fix login bug") above Task; Task label stays, placeholder "Optional — first message to the agent…".
- [ ] `Store.newSession(..., title: String? = null)`: send `"title"` when `machine.features` has `newSessionTitle`; otherwise, if title non-blank, call `renameSession` after create (failure → `errors`, session kept).

### Task 3: Several computers + picker on launch

**Files:** Create `data/Computers.kt` (pure list ops), `ui/screens/ComputerPicker.kt`; modify `data/Prefs.kt`, `state/Store.kt`, `ui/AppNav.kt`, `ui/screens/SettingsScreen.kt`. Test: `data/ComputersTest.kt`.

**Produces:** `@Serializable data class SavedComputer(val pairing: Pairing, val lastUsedAt: Long = 0)`; `fun upsert(list, p, now): List<SavedComputer>` (by `pairing.id`, newest first); `fun forget(list, id)`; `fun migrate(list, legacy: Pairing?)`. Prefs: `computers: Flow<List<SavedComputer>>`, `saveComputers`. Store: `active: StateFlow<Pairing?>` (in-memory), `choose(id)`, `pair(p)` = upsert + choose, `forget(id)`, `disconnect()`.

- [ ] Tests: upsert replaces same id with new url; ordering by lastUsedAt; migrate adds legacy once; forget removes.
- [ ] Store connects only to `active`; cold start `active = null` → `Conn.Unpaired`-like "not connected" state but computers exist → AppNav shows picker sheet once per cold start. Switching clears session state.
- [ ] Banner "Not connected" action → opens picker (or pair screen if no computers). Settings Computer section lists computers (current marked), tap = switch, long-press/trailing = Forget, plus "Scan a new pairing code".

### Task 4: Live working line

**Files:** Create `ui/screens/session/WorkingLine.kt`; modify `ui/screens/session/ChatTab.kt` (pass `SessionUi`, render as last LazyColumn item). Test: `ui/WorkingLineTest.kt` (pure `workingPhase(s): String?`).

- [ ] Tests: `needs_you` → null (hidden); active tool → its title; last item thought → "thinking"; last item non-thought AgentText → "writing"; else null suffix.
- [ ] Composable per spec motion; ~40 verbs list in the same file.

### Task 5: Send-now UI + lid-timeout UI (flag-gated)

**Files:** `model/Protocol.kt` (`Event.Queued.queueId: String? = null`, `AwakeStatus.lidTimeoutMin: Int? = null`), `model/State.kt` (`Item.Queued.queueId`), `state/Reducer.kt`, `state/Store.kt` (`sendNow(id, queueId)`, `setLidTimeout(min: Int?)`), `ui/screens/session/ChatTab.kt`, `ui/screens/SettingsScreen.kt`. Test: `state/ReducerTest.kt`.

- [ ] Test: Queued event with queueId → `Item.Queued.queueId` set.
- [ ] QueuedBubble shows "Send now" when `features` has `sendNow` and `queueId != null`.
- [ ] Settings: "Keep awake after you leave" segmented (Always/15m/30m/1h/2h) under lid row when lid on and feature present; `lidSubtitle` handles reason `timed_out`.

### Task 5b: Question card + prose-question highlight (Android)

**Files:** `model/Protocol.kt` (`Event.Question(requestId, message, fields: List<QField>)`, `Event.QuestionResolved(requestId)`, `@Serializable QField(key, title?, description?, multi=false, options: List<QOption>, customKey?)`, `QOption(value, label, description?)`), `model/State.kt` (`SessionUi.questions: List<Event.Question>`), `state/Reducer.kt`, `state/Store.kt` (`answerQuestion(id, requestId, values: Map<String, List<String>>?)` — null = decline), create `ui/screens/session/QuestionCard.kt`, modify `SessionScreen.kt` (show card where ApprovalDock goes; placeholder "Answer…"), `ChatTab.kt` (prose highlight), `service/NotifierModel.kt` (question notification). Tests: `ReducerTest` (question add/resolve; hello merge keeps none), `QuestionCardTest` pure `canSend(fields, picks, other)` and `trailingQuestion(text): String?`.

- [ ] Tests: `trailingQuestion("Done.\n\nShould I also update tests?") == "Should I also update tests?"`; `trailingQuestion("All good.") == null`; `canSend` false until each field has a pick or other text.
- [ ] Implement card per spec; single-select sends `[value]` (or other text), multi sends list + other text appended.

### Task 6: Daemon

**Files:** `daemon/src/server.ts`, `sessions.ts`, `awake.ts`, `config.ts`, `types/protocol.ts`, `types/index.ts`, `constants/index.ts`; tests `daemon/test/{server,sessions,awake}.test.ts`.

- [ ] `machine()` adds `features: ['sendNow','lidTimeout','newSessionTitle']`.
- [ ] `newSession` accepts `title` → `create({ title })`, used before prompt-derived; worktree seed `title || prompt`.
- [ ] Queue items get `id` (`q<n>`); `queued` event carries `queueId`. `sendNow(id, queueId)`: move to front, set `s.keepQueue = true`, cancel pending approvals, `agent.cancel`. In `prompt`'s catch/end path, `clearQueue` is skipped once when `keepQueue`. If not busy, drain immediately.
- [ ] Awake: `setTimeoutMin(min|null)`, `setClients(n)`; when `lid && timeout && clients==0 && !active` start timer; on expiry `timedOut = true` → want treats lid as off; any client/active clears. Reason `timed_out`. Status includes `lidTimeoutMin`.
- [ ] Config `lidTimeoutMin`; handler `setLidTimeout { minutes }` validating {null,15,30,60,120}; server calls `awake.setClients(clients.size)` on connect/close.
- [ ] Questions: `acp.ts` advertises `elicitation: { form: {} }`, handles `methods.client.elicitation.create` → emits `'question'` (cancel if no listener or mode != form). `sessions.ts` keeps `questions` map, appends `question`/`question_resolved`, state `needs_you`; cancel/end resolve with `cancel`. `server.ts` handler `answerQuestion`; features add `'questions'`. Pure `parseQuestionSchema(req)` in new `src/questions.ts` with tests (`oneOf` single, `items.anyOf` multi, custom companion field).
- [ ] `npm test` green.
