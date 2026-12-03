# Remote Control Android App Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A small native Android app that pairs with the rc daemon over Tailscale and gives full remote control of kiro sessions, using the approved Midnight Indigo design.

**Architecture:** Single-activity Compose app. `RcClient` (OkHttp WebSocket) speaks `docs/protocol.md`; a pure `reduce(state, event)` function builds all UI state; `Store` (process singleton in `RcApp`) exposes `StateFlow<AppState>` and persists pairing + `lastSeq`. `LiveService` (foreground service) runs only while a session is `working`/`needs_you`, keeping the socket open and posting notifications with Allow/Deny actions. Screens are thin Compose functions over `AppState`.

**Tech Stack:** Kotlin 2.1.0, AGP 8.7.3, Gradle 8.11.1 wrapper, JDK 21, compileSdk/targetSdk 35, minSdk 26, Compose BOM 2024.12.01 (Material3 as base only), navigation-compose 2.8.5, lifecycle 2.8.7, OkHttp 4.12.0, kotlinx-serialization-json 1.7.3, datastore-preferences 1.1.1, CameraX 1.4.1 + zxing-core 3.5.3, JUnit 4.13.2. No Hilt, Room, Firebase, Coil, or highlighting libraries.

**Spec:** `docs/superpowers/specs/2026-12-04-remote-control-design.md` · **Protocol:** `docs/protocol.md` · **kiro findings:** `docs/kiro-acp-notes.md` (from daemon Task 0) · **Mockups:** `.superpowers/brainstorm/*/content/screens-v2.html`

## Global Constraints

- Package `dev.remotecontrol`, app name "Remote Control".
- Colors (exact): base `#15171F`, raised `#1C1F29`, sunken `#101219`, hairline `#252935`, text `#E4E5EC`, soft `#9095A8`, faint `#5D6275`, accent `#7B6BFF`, accentHi `#A79DFF`, accentWash `#7B6BFF` @ 13%, amber `#F0B35E`, mint `#56D0A3`, coral `#EF7A88`, sky `#6FB6F2`. Dark only.
- Type: Instrument Sans 400/500/600 for UI, JetBrains Mono 400/500 for code/paths/commands/diffs, bundled in `res/font` (OFL). Sizes 11 / 11.5 / 12.5 / 13 / 16 / 22 sp. Sentence case; no all-caps labels, no pill badges, no letter-tile icons.
- Layout: 18 dp gutter, group radius 16 dp, control radius 12 dp, line icons 16 dp stroke 1.6 (vector drawables), grouped lists with hairline separators.
- Status dots: working = accent + halo, needs_you = amber + halo, done = mint, idle/ended = faint, error = coral.
- Motion: only the shimmer on the active step + responsive transitions; disabled when `Settings.Global.ANIMATOR_DURATION_SCALE == 0`.
- Bottom nav: Home · Sessions · Settings. Session tabs: Chat · Agents · Changes · Files.
- Release APK < 8 MB (R8 + resource shrinking). No network except the paired daemon.
- Copy uses these exact action names everywhere: "Allow", "Deny", "Always allow …", "Start session", "Commit changes", "Discard", "Pair a computer", "Review".

## Review Focus

1. Socket drops mid-stream (switching Wi-Fi ↔ mobile) → reconnect with backoff and `lastSeq`; timeline shows no duplicate or missing items. Test in Task 3 (reducer ignores `seq <= lastSeq`) and Task 4.
2. Approval answered from notification while the app shows the dock (or vice versa) → dock disappears on `permission_resolved`; a `conflict` reply is silent, not an error toast. Test in Task 3 + Task 9.
3. Laptop asleep/unreachable → Home shows "Laptop asleep" / "Can't reach MacBook Pro" with last-known data, not an endless spinner. Test in Task 4 (connection state machine).
4. Very long agent output / huge diffs → `LazyColumn` everywhere; agent text chunks merged in reducer, not per-chunk composables; truncated diffs show "Diff too large — showing first 256 KB". Test in Task 3 (chunk merge) and Task 11.
5. Pairing QR from a different/old daemon or garbage QR → clear error "This code isn't from rc pair", no crash. Test in Task 5.

---

### Task 1: Toolchain, project skeleton, theme

**Files:**
- Create: `android/settings.gradle.kts`, `android/build.gradle.kts`, `android/gradle/libs.versions.toml`, `android/gradle.properties`, `android/app/build.gradle.kts`, `android/app/proguard-rules.pro`, `android/app/src/main/AndroidManifest.xml`, `android/app/src/main/java/dev/remotecontrol/{RcApp.kt,MainActivity.kt}`, `.../ui/theme/{Tokens.kt,Type.kt,Theme.kt}`, `android/app/src/main/res/font/*.ttf`, `res/drawable/ic_*.xml` (home, list, gear, up, back, more, file, search, edit, branch, term, check, stop, folder, chev, down, laptop, bolt — same paths as the mockup's SVG symbols)
- Test: `android/app/src/test/java/dev/remotecontrol/ui/theme/TokensTest.kt`

**Interfaces:** Produces `object Rc { val base: Color; … all tokens above …; val gutter = 18.dp; val groupRadius = 16.dp; val controlRadius = 12.dp }`, `object RcType { val title22; val sheet16; val body13; val body12_5; val small11_5; val tiny11; val mono11 }` (TextStyles), `@Composable fun RcTheme(content)`.

- [ ] **Step 1:** Install toolchain: `brew install openjdk@21`; set `org.gradle.java.home` in `android/gradle.properties` to its path; `~/Library/Android/sdk/cmdline-tools/latest/bin/sdkmanager "platforms;android-35" "build-tools;35.0.0" "platform-tools"`; add `~/Library/Android/sdk/platform-tools` to PATH in `~/.zshrc`; generate wrapper (`brew install gradle` then `gradle wrapper --gradle-version 8.11.1` in `android/`). `local.properties` gets `sdk.dir`.
- [ ] **Step 2: Failing test** `TokensTest`: `Rc.accent == Color(0xFF7B6BFF)`, `Rc.base == Color(0xFF15171F)`, `Rc.amber == Color(0xFFF0B35E)`, `Rc.gutter == 18.dp`.
- [ ] **Step 3:** `./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 4:** Implement skeleton + tokens + fonts (download Instrument Sans and JetBrains Mono TTFs from Google Fonts' GitHub releases) + icons. `MainActivity` shows a base-colored screen with "Remote Control" in `RcType.title22`. Edge-to-edge, dark system bars. Release: `isMinifyEnabled = true`, `isShrinkResources = true`, signed with a local keystore at `~/.remote-control/android-release.jks` (created once with `keytool`; path/passwords read from `~/.gradle/gradle.properties`, never committed).
- [ ] **Step 5:** Tests PASS; `./gradlew :app:assembleDebug` succeeds.
- [ ] **Step 6:** Commit `android: toolchain, skeleton, theme tokens`.

### Task 2: Protocol models

**Files:** Create `.../net/Protocol.kt`; Test `.../net/ProtocolTest.kt`, fixtures `android/app/src/test/resources/fixtures/{hello_ok.json,events.jsonl}` (hand-written per `docs/protocol.md` + real ACP update shapes from `docs/kiro-acp-notes.md`)

**Interfaces:** Produces `@Serializable` data classes matching protocol.md types exactly (`Machine`, `CliInfo`, `SessionSummary`, `PermissionRequest`, `PermOption`, `ChangeFile`, `SavedSession`, `UsageDay`), `enum class SessionState { starting, working, needs_you, idle, done, error, ended }`, `sealed interface Event` with `State, User, Acp(update: JsonObject), Permission, PermissionResolved, TurnEnd, Changes, Error, MachineEv`, `data class EventFrame(sessionId: String?, seq: Long, event: Event)`, `val RcJson: Json` (`ignoreUnknownKeys = true`, `classDiscriminator = "kind"`), `fun parseFrame(text: String): Inbound` where `sealed interface Inbound { Reply(replyTo, ok, body: JsonObject, error: RcError?) ; EventIn(frame: EventFrame) }`.

- [ ] **Step 1: Failing tests:** `hello_ok.json` parses to a `Reply` with 1 session in state `needs_you` with a `pendingPermission` that has 3 options; every line of `events.jsonl` parses; unknown `kind` → `Event.Unknown` (not a crash); unknown fields ignored.
- [ ] **Steps 2–5:** FAIL → implement → PASS → commit `android: protocol models`.

### Task 3: State + reducer

**Files:** Create `.../state/{AppState.kt,Reducer.kt,Timeline.kt}`; Test `.../state/ReducerTest.kt`

**Interfaces:**
- Produces: `data class AppState(val conn: Conn, val machine: Machine?, val sessions: Map<String, SessionUi>, val usage: List<UsageDay>, val saved: List<SavedSession>)`; `sealed interface Conn { Unpaired; Connecting; Online(latencyMs: Int?); Unreachable(since: Long, asleepLikely: Boolean) }`; `data class SessionUi(val summary: SessionSummary, val lastSeq: Long, val timeline: List<Item>, val pending: PermissionRequest?, val changes: List<ChangeFile>, val agents: List<AgentNode>, val commands: List<SlashCommand>, val activeToolId: String?)`.
- `sealed interface Item { UserMsg(text); AgentText(id, text); Thought(id, text); Tool(id, kind, title, status, paths: List<String>, added: Int?, removed: Int?, output: String?); PlanItem(entries) }`, `data class AgentNode(id, name, state: SessionState, activity: String, startedAt: Long, endedAt: Long?, parentId: String?)`, `data class SlashCommand(name, description)`.
- `fun reduce(s: AppState, f: EventFrame): AppState` — pure.

Rules: drop frames with `seq <= lastSeq`; consecutive `agent_message_chunk`s append to the last `AgentText`; `tool_call` adds `Tool`, `tool_call_update` mutates by id (status, content, diff line counts from `content[].type=="diff"`); sub-agent tool calls become `AgentNode`s **(per notes: match the kind/title/_meta kiro uses; fallback none)**; `permission` sets `pending`; `permission_resolved` clears it if ids match; `available_commands_update` replaces `commands`; `state` replaces summary; `changes` replaces `changes`.

- [ ] **Step 1: Failing tests:** 3 chunks → one `AgentText` "abc"; replayed frame (same seq) ignored; tool_call then update completed with diff → `Tool(status=completed, added=6, removed=2)`; permission then resolved → `pending == null`; resolved with other id → unchanged; 10 000 chunks reduce in < 200 ms (StringBuilder-backed merge).
- [ ] **Steps 2–5:** FAIL → implement → PASS → commit `android: state reducer`.

### Task 4: Connection — RcClient + Store

**Files:** Create `.../net/RcClient.kt`, `.../net/Backoff.kt`, `.../state/Store.kt`, `.../data/Prefs.kt`; Test `.../net/BackoffTest.kt`, `.../net/RcClientTest.kt` (OkHttp `MockWebServer` from `mockwebserver:4.12.0`, test-only)

**Interfaces:**
- `class RcClient(scope: CoroutineScope, http: OkHttpClient)` — `val inbound: SharedFlow<Inbound>`, `val status: StateFlow<Conn>`, `fun connect(p: Pairing, lastSeq: Map<String, Long>)`, `suspend fun request(type: String, body: JsonObject = buildJsonObject{}): JsonObject` (throws `RcException(code, message)`; 15 s timeout), `fun close()`. Sends `hello` first; on close/failure → `Unreachable` and reconnects with `Backoff`. `asleepLikely = true` after 3 consecutive connect timeouts. Ping every 20 s (OkHttp `pingInterval`), latency from hello round-trip.
- `class Backoff(base = 1_000, max = 30_000)` — `next(): Long` (doubling, ±20 % jitter), `reset()`.
- `data class Pairing(host: String, port: Int, token: String, name: String, id: String)`; `class Prefs(ctx)` — `pairing: Flow<Pairing?>`, `suspend fun savePairing(p)`, `suspend fun clearPairing()`, `lastSeq` map, notification toggles (`notifyApproval`, `notifyDone`, `notifyFail`, default true/true/false), `lastProject`. Token encrypted with an Android Keystore AES/GCM key (`alias "rc-token"`) before writing to DataStore.
- `object Store` (init in `RcApp`) — `val state: StateFlow<AppState>`, `suspend fun <action>(...)` wrappers for every protocol request (`newSession`, `prompt`, `cancel`, `answer`, `setModel`, `setAgent`, `getChanges`, `getDiff`, `listFiles`, `readFile`, `commit`, `discard`, `listProjects`, `listDirs`, `listSaved`, `resume`, `getUsage`, `endSession`); `answer` swallows `conflict`.

- [ ] **Step 1: Failing tests:** Backoff sequence within jitter bounds and capped at 30 s; `RcClient` against MockWebServer: sends hello with token + lastSeq first; reply correlation by id; server closes → status `Unreachable` then reconnects and re-sends hello with updated lastSeq; `request` on unauthorized → `RcException("unauthorized")` and status `Unpaired`-worthy signal.
- [ ] **Steps 2–5:** FAIL → implement → PASS → commit `android: websocket client and store`.

### Task 5: Pairing

**Files:** Create `.../pairing/{PairingPayload.kt,ScanScreen.kt,ManualPairScreen.kt}`; Test `.../pairing/PairingPayloadTest.kt`

**Interfaces:** `fun parsePairing(text: String): Result<Pairing>` — accepts exactly the daemon's `{"v":1,"host","port","token","name","id"}`; host must be 100.64.0.0/10 IPv4 or `127.0.0.1`; token 64 hex. Errors → message "This code isn't from rc pair".

- [ ] **Step 1: Failing tests:** valid payload parses; `v:2`, missing token, non-hex token, public IP host, random URL text → failure with that message.
- [ ] **Step 2:** FAIL. **Step 3:** Implement parser; `ScanScreen` = CameraX `PreviewView` + `ImageAnalysis` feeding zxing `QRCodeReader` (luminance from Y plane), corner-bracket frame in accent, text "Run rc pair on your laptop and point the camera at the code", button "Enter code instead" → `ManualPairScreen` (paste field). On success: save, connect, navigate Home. Camera permission denial → show manual screen. Also show "Tailscale needs to be on" hint if hello times out after pairing.
- [ ] **Step 4:** PASS + `assembleDebug`. **Step 5:** Commit `android: pairing`.

### Task 6: Design-system components

**Files:** Create `.../ui/components/{StatusDot.kt,Group.kt,Chip.kt,Segmented.kt,RcSwitch.kt,RcSheet.kt,Composer.kt,Shimmer.kt,DeltaText.kt,RcButton.kt,BottomNav.kt}`

**Interfaces:** `StatusDot(state: SessionState)`, `Group { items }` + `GroupItem(leading, title, subtitle?, trailing?, onClick?)`, `Chip(text, trailing icon?)`, `Segmented(options: List<String>, selected: Int, onSelect)`, `RcSwitch(checked, onChange)`, `RcSheet(visible, onDismiss) { }` (scrim + slide-up, radius 26 dp top), `Composer(placeholder, onSend, leading?, chips?)`, `Modifier.shimmer(enabled)`, `DeltaText(added, removed)`, `RcButton(text, kind: Primary|Ghost, onClick)`, `BottomNav(selected, onSelect)`.

- [ ] **Step 1:** Implement against the mockup; add `@Preview`s for each.
- [ ] **Step 2:** `./gradlew :app:assembleDebug` passes; open previews (or install debug build with a temporary gallery screen) and compare to `screens-v2.html`.
- [ ] **Step 3:** Commit `android: design components`.

### Task 7: Home, Sessions, navigation, New session sheet

**Files:** Create `.../ui/AppNav.kt`, `.../ui/screens/{HomeScreen.kt,SessionsScreen.kt,NewSessionSheet.kt,FolderPicker.kt}`, `.../ui/UsageChart.kt`; Test `.../ui/HomeModelTest.kt`

**Interfaces:** `fun homeModel(s: AppState): HomeModel` = `{ machineName, conn, creditsToday: Double?, todayLabel, bars: List<Float> (7, normalized), needsYou: List<SessionSummary>, running: List<SessionSummary> (working + done within 10 min), sessionCount }`.

- [ ] **Step 1: Failing test:** sessions in mixed states → `needsYou` only `needs_you`; `running` excludes `ended`/old `done`; usage with no `credits` → `creditsToday == null` (UI then shows prompts count with label "prompts today").
- [ ] **Step 2:** FAIL. **Step 3:** Implement screens per mockup: Home (machine line with dot or "Laptop asleep"/"Can't reach <name>", Today, chart, Needs you with "Review", Running, bottom "New task in <lastProject>…" composer → `newSession(askBefore = risky)`; folder icon opens sheet). Sessions (Active/History segmented, grouped by project; History from `listSaved`, tap → `resume`, `unsupported` → snackbar "kiro can't resume this session from the phone"). New session sheet: Project (recent + "Browse" → `FolderPicker` using `listDirs`), Tool (kiro-cli; disabled if not logged in with hint "Run kiro-cli login on your laptop"), Model (from kiro **(per notes)**; hidden if unsupported), Ask before (Everything / Risky actions / Nothing), task text, "Start session".
- [ ] **Step 4:** PASS + install on phone (`adb install -r app/build/outputs/apk/debug/app-debug.apk`) against the running daemon; start a session from Home.
- [ ] **Step 5:** Commit `android: home, sessions, new session`.

### Task 8: Session screen — Chat

**Files:** Create `.../ui/screens/session/{SessionScreen.kt,ChatTab.kt,ToolLine.kt,SlashMenu.kt}`, `.../md/Markdown.kt`, `.../md/MarkdownView.kt`; Test `.../md/MarkdownTest.kt`

**Interfaces:** `fun parseMarkdown(src: String): List<MdBlock>` where `MdBlock = Para(spans) | Code(lang, text) | Bullet(items) | Numbered(items) | Heading(level, spans)` and spans support bold, italic, inline code, links (rendered as plain accentHi text, tap opens nothing in MVP).

- [ ] **Step 1: Failing tests:** fenced block with lang; unterminated fence while streaming → code block to end (no crash); `**a** and `b`` spans; nested list flattens one level; 200 KB input parses < 100 ms.
- [ ] **Step 2:** FAIL. **Step 3:** Implement. Session header (back, title, "project on branch", overflow: Rename locally, Stop, End session), underline tabs with counts. Chat = `LazyColumn` of `Item`s: user right in raised bubble, agent Markdown, `ToolLine` (icon by kind: read→file, search→search, edit→edit + DeltaText, execute→term, sub-agent→branch, other→bolt; tap expands output/diff in mono, max 40 lines then "Show all"), shimmer on `activeToolId`. Composer: Model chip, Agent chip **(per notes)**, Stop (`cancel`) shown while working, `/` opens `SlashMenu` from `commands`. Auto-scroll only when already at bottom.
- [ ] **Step 4:** PASS; manual check on phone: prompt streams live.
- [ ] **Step 5:** Commit `android: session chat`.

### Task 9: Approvals, notifications, LiveService

**Files:** Create `.../ui/screens/session/ApprovalDock.kt`, `.../service/{LiveService.kt,Notifier.kt,ActionReceiver.kt}`; Modify `AndroidManifest.xml` (FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC, POST_NOTIFICATIONS, CAMERA, INTERNET, REQUEST_IGNORE_BATTERY_OPTIMIZATIONS; service `foregroundServiceType="dataSync"`); Test `.../service/NotifierModelTest.kt`

**Interfaces:** `fun notificationFor(prev: AppState, next: AppState, prefs: NotifyPrefs): List<Note>` (pure) where `Note = Approval(sessionId, req) | Finished(sessionId, title, added, removed) | Failed(sessionId, title, message) | Cancel(sessionId)`.

- [ ] **Step 1: Failing tests:** new `pending` → `Approval`; pending cleared → `Cancel`; `working → idle` → `Finished` (only if `notifyDone`); `→ error` → `Failed` only if `notifyFail`; replaying identical state → no notes.
- [ ] **Step 2:** FAIL. **Step 3:** Implement. Dock over composer (amber 1 dp inner edge, title "Run this command?" / "Edit this file?" by kind, detail in sunken mono box, Deny / Allow, "Always allow <rule> in this session" link using the `allow_always` option). `LiveService` starts when any session is `working|needs_you`, stops when none; ongoing notification "Working on <n> task(s)" (silent, low importance channel). Approval notification channel high importance with actions Deny / Allow / Always allow → `ActionReceiver` → `Store.answer` (service keeps socket alive). Ask for POST_NOTIFICATIONS on first session start, and once offer the battery-optimisation exemption with text "Keep notifications working when your phone is idle".
- [ ] **Step 4:** PASS; manual: lock phone, trigger a command in kiro, Allow from lock-screen notification, dock disappears in-app.
- [ ] **Step 5:** Commit `android: approvals and notifications`.

### Task 10: Agents tab

**Files:** Create `.../ui/screens/session/AgentsTab.kt`, `.../ui/screens/session/AgentStreamScreen.kt`

- [ ] **Step 1:** Implement tree from `SessionUi.agents`: main agent row (state = session state, activity = last tool title or "Waiting for you to approve …"), children under a 1 dp hairline rail with StatusDot, name, activity, elapsed; tap child → `AgentStreamScreen` showing tool lines/messages whose parent is that agent **(per notes; if kiro gives no parent linkage, child tap shows the sub-agent tool call's output)**. Empty state: "No sub-agents in this session yet".
- [ ] **Step 2:** Build + manual check with a prompt that spawns a sub-agent.
- [ ] **Step 3:** Commit `android: agents tab`.

### Task 11: Changes tab + diff

**Files:** Create `.../ui/screens/session/ChangesTab.kt`, `.../diff/{DiffParser.kt,Highlight.kt}`, `.../ui/DiffView.kt`; Test `.../diff/DiffParserTest.kt`, `.../diff/HighlightTest.kt`

**Interfaces:** `fun parseDiff(unified: String): List<Hunk>` (`Hunk(header, lines: List<DLine(type: Add|Del|Ctx, oldNo?, newNo?, text)>)`); `fun highlight(line: String, ext: String): AnnotatedString` — keywords (accent-tinted `#B4A9FF`), numbers (amber), strings (mint), comments (faint) for kt, ts/js, py, go, rs, java, json, sh, md; unknown ext → plain.

- [ ] **Step 1: Failing tests:** two-hunk diff → line numbers correct; `\ No newline at end of file` ignored; new-file diff all Add; `highlight("const x = 10 // hi","ts")` spans keyword/number/comment at the right ranges.
- [ ] **Step 2:** FAIL. **Step 3:** Implement. Summary line in header ("4 files · +48 −12"); group list with chevron, mono path, 46 dp ratio bar; files `fromSession=false` dimmed with subtitle "Not from this session"; tap expands `DiffView` inline (lazy, fetched via `getDiff`); truncated → "Diff too large — showing first 256 KB"; long-press a line → composer prefilled "In <path> line <n>: ". "another session is working here" notice when `otherSessionInRepo`. Bottom: "Discard" (confirm dialog listing this session's files; on `conflict` second dialog "These files also had your own uncommitted edits, which will be lost: …" → `confirmPrior=true`) and "Commit changes" (sheet with message prefilled from session title; success snackbar "Committed <sha>").
- [ ] **Step 4:** PASS + manual check.
- [ ] **Step 5:** Commit `android: changes and diffs`.

### Task 12: Files tab + Settings

**Files:** Create `.../ui/screens/session/FilesTab.kt`, `.../ui/screens/FileViewer.kt`, `.../ui/screens/SettingsScreen.kt`

- [ ] **Step 1:** Files: breadcrumb + list (`listFiles`), folders first; tap file → `FileViewer` (mono, highlighted, line numbers, `truncated`/`binary` messages "File too large — showing first 256 KB" / "Binary file — can't preview").
- [ ] **Step 2:** Settings per mockup: Computers (name, "Connected · <ms> ms" or state text, StatusDot; "Pair a computer" → ScanScreen, replacing old pairing after confirm "This replaces <name>"), Coding tools (kiro-cli + version or "Not logged in — run kiro-cli login on your laptop"; "Add another tool" disabled, "Coming after the first version"), Notify me when (three switches bound to Prefs), and a line showing whether lid-close sleep is disabled ("Keeps running with the lid closed" / "Keep the lid open while tasks run").
- [ ] **Step 3:** Build + manual check.
- [ ] **Step 4:** Commit `android: files and settings`.

### Task 13: Release build and install guide

**Files:** Modify `android/app/proguard-rules.pro` (kotlinx.serialization keep rules); Modify `docs/setup.md` (append "Install the app")

- [ ] **Step 1:** `./gradlew :app:assembleRelease` → APK at `android/app/build/outputs/apk/release/app-release.apk`; check size `< 8 MB` (`ls -l`).
- [ ] **Step 2:** Install via `adb install -r` and run the full flow on the phone over mobile data (Wi-Fi off): pair, new session, approve from notification, view diff, commit. Check app memory with `adb shell dumpsys meminfo dev.remotecontrol` (TOTAL PSS < 120 MB during a streaming session).
- [ ] **Step 3:** Append to `docs/setup.md`: USB install (`adb install`) and file install (copy APK, allow "Install unknown apps" for Files), updating (install over the top), and turning off battery optimisation.
- [ ] **Step 4:** Commit `android: release build and install guide`.
