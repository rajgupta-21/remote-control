# App Restructure + Branding Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship the approved "App restructure + branding" board: the rc monogram icon, 4 bottom tabs (Home · Sessions · Library · Computer), 3 session tabs (Chat · Changes · Files) with Preview/Terminal in the header, and Settings cut down to app preferences.

**Architecture:** Android only. The daemon and protocol stay the same, so the new APK works with the daemon that is already running (no restart needed). We move existing composables around instead of rewriting them: Library reuses `DesignScreen` and `KnowledgeScreen` under one shared header, the new `ComputerScreen` takes the computer-related groups out of `SettingsScreen` and the usage block out of `HomeScreen`, and the session screen opens Preview, Terminal and the full Git repository as full-screen overlays, the same way it already opens a file or a diff.

**Tech Stack:** Kotlin, Jetpack Compose, Navigation-Compose, Robolectric + compose-ui-test (JUnit4), Android vector drawables.

**Spec:** rc Design board `app-restructure-branding-e22a1f` (screens 0–8) in `/home/rajgupta/projects/remote-control`. Read it with the `board_read` tool. The user approved icon concept **B · rc monogram** and all the screens.

## Global Constraints

- Android only. Do not touch `daemon/`. Do not restart or reinstall rc. The user may be connected from their phone.
- Build/test in WSL: `cd android && JAVA_HOME=$HOME/.local/jdk-21 ./gradlew -Dorg.gradle.java.home=$HOME/.local/jdk-21 :app:testDebugUnitTest --console=plain -q`. Run `:app:assembleDebug` as a **separate** command, never in the same Gradle call as the tests.
- Single test class: append `--tests 'dev.remotecontrol.ui.components.BottomNavTest'`.
- Colours: use existing `Rc.*` tokens. The only new colour is the icon background ink `#FF12151F` (resource `@color/ink`).
- Icon geometry (108×108 viewport, from board screen 1, concept B): r = `M33,72V52a14,14 0 0,1 14,-14`; c = `M80,44a15,15 0 1,0 0,20`; both stroke 10, round caps; dot `circle(81,54,r=5)` in accent `#FF5B8CFF`. Strokes `#FFECEDF0` on ink.
- Launcher label: `rc`. In-app "About" row title: `rc`.
- Bottom-tab labels, exactly: `Home`, `Sessions`, `Library`, `Computer`. Session tab labels, exactly: `Chat`, `Changes`, `Files`.
- Sessions filter chips, exactly: `Active N`, `All`, `Worktrees`, `Scheduled` (the last only when the computer has `Feature.SCHEDULES`).
- Settings sections, in order: `Notify me when`, `Look & feel`, `Agent defaults`, `Computers`, `About`.
- No new settings, no new pages beyond `ComputerScreen` (it replaces Settings as a tab). Keep existing `testTag`s that tests use (`containers-entry`, `lid-switch`, `rc-version`, `check-updates`, `knowledge-settings`, `sessions-search`, `board-toggle`, `next-run`, `recap`).

**Deliberate deviations from the board (tell the user):** the friendly machine name ("Raj's laptop") needs a daemon rename feature, so Home keeps the computer's real name. The Changes tab shows a branch row that opens the full repository view (Status · History · Branches · Stashes) instead of an inline "Recent commits" list, because that view already exists and works.

## Review Focus

1. **Old saved tab keys.** `Store.lastTab[id]` may still hold `"git"`, `"preview"` or `"terminal"` from before the update. The palette and Home's preview row also send `OpenTab(id, "preview")`. Opening such a session must not show a blank page: it should open the Chat tab with the matching overlay on top. Pinned by `routeTabTest` in Task 3.
2. **Computer without newer features.** On an older daemon (no `KNOWLEDGE`, `CONTAINERS`, `SCHEDULES`, `UPDATE`, `LID_TIMEOUT`), the Library must show no Knowledge segment and the Computer tab must hide those rows instead of showing broken ones. Pinned in Tasks 4 and 5.
3. **Not connected (`machine == null`).** The Computer tab must still render (show "Not connected" plus a Pair row) and must not crash on missing stats or usage. Pinned in Task 5.
4. **Back from an overlay.** The system Back button on Preview, Terminal or Repository must return to the session tab you were on, not leave the session. Pinned in Task 3.
5. **Large font at 360dp.** With 4 tabs at fontScale 1.3, labels must not wrap or be cut off. The existing `BottomNavTest` keeps guarding this with the new enum.

---

### Task 1: rc monogram launcher icon, splash and label

**Files:**
- Modify: `android/app/src/main/res/drawable/ic_launcher_background.xml`, `ic_launcher_foreground.xml`, `ic_launcher_monochrome.xml`, `ic_stat_rc.xml`
- Modify: `android/app/src/main/res/values/colors.xml` (add `ink`), `values/strings.xml` (`app_name` → `rc`), `values-v31/themes.xml` (splash icon background → `@color/ink`)
- Modify: `android/app/src/main/java/dev/remotecontrol/ui/screens/SettingsScreen.kt` (About row title `"Remote Control"` → `"rc"`)
- Test: `android/app/src/test/java/dev/remotecontrol/ui/theme/LauncherIconTest.kt`

**Interfaces:** Produces nothing that code uses. `AppMark.kt` already draws the background and foreground drawables, so it picks up the new mark by itself.

- [ ] **Step 1: Write the failing test** `LauncherIconTest` (plain JUnit that reads files, the same style as `IconsTest`):

```kotlin
class LauncherIconTest {
    private fun res(p: String) = File("src/main/res/$p").readText()
    @Test fun backgroundIsInk() = assertTrue("#FF12151F" in res("drawable/ic_launcher_background.xml"))
    @Test fun foregroundIsTheRcMonogram() {
        val f = res("drawable/ic_launcher_foreground.xml")
        assertTrue("M33,72V52" in f); assertTrue("M80,44" in f)
        assertFalse("thin strokes vanish at launcher size", Regex("strokeWidth=\"([0-9.]+)\"").findAll(f).any { it.groupValues[1].toFloat() < 8f })
    }
    @Test fun monochromeMatchesForeground() {
        val m = res("drawable/ic_launcher_monochrome.xml")
        assertTrue("M33,72V52" in m); assertTrue("M80,44" in m); assertFalse("#FF5B8CFF" in m)
    }
    @Test fun launcherLabelIsShort() = assertTrue("<string name=\"app_name\">rc</string>" in res("values/strings.xml"))
}
```

- [ ] **Step 2: Run it and check it fails.** `--tests 'dev.remotecontrol.ui.theme.LauncherIconTest'` → 4 failures.
- [ ] **Step 3: Rewrite the drawables.** Background: one rect filled `#FF12151F`. Foreground: the r and c paths (stroke `#FFECEDF0`, width 10, round caps, transparent fill) plus the dot drawn as a path `M76,54a5,5 0 1,0 10,0a5,5 0 1,0 -10,0` filled `#FF5B8CFF`. Monochrome: the same three shapes in `#FF000000`. `ic_stat_rc` (notification icon, 24dp, white only): the same shapes scaled into a 24 viewport (use `<group android:scaleX="0.2222" android:scaleY="0.2222">` around the 108-unit paths) in `#FFFFFFFF`. Update the comment at the top of each file to "rc monogram". Add `<color name="ink">#FF12151F</color>`. Set `app_name` to `rc`. Set the splash `windowSplashScreenIconBackgroundColor` to `@color/ink`. Change the About row title to `"rc"`.
- [ ] **Step 4: Run the test (passes) and the full unit suite.** Check `IconsTest` still passes.
- [ ] **Step 5: Commit** `android: rc monogram launcher icon, splash and label`.

---

### Task 1b: UI refinements — type scale, 48dp targets, spacing, status words, empty states, nickname (board screen 9)

**Files:**
- Modify: `android/app/src/main/java/dev/remotecontrol/ui/theme/Type.kt`, `ui/theme/Tokens.kt` (add `Rc.space`), `ui/components/Basics.kt` (`IconBtn`, `StatusDot`, `EmptyState`, `TopBar`), `ui/components/BottomNav.kt`
- Modify: the call sites listed in each step below
- Modify: `data/Prefs.kt` (nickname per computer id), `ui/screens/HomeScreen.kt` (show nickname, long-press to rename)
- Modify: `ui/screens/session/ToolLine.kt` + `ChatTab.kt` (command text and grouping)
- Test: `ui/theme/TokensTest.kt`, `ui/components/ComponentsTest.kt`, `ui/screens/session/ToolLineTest.kt` (new), `data/PrefsNicknameTest.kt` (new, or extend `ComputersTest`)

**Interfaces:**
- Type.kt keeps the existing **names**, so call sites stay the same, but the sizes change: `title22` 24sp/30, `sheet16` 17/24, `head14` 15/21, `body13` **15/22**, `label13` 15 w500, `body12_5` → same as `body13` (deprecated alias), `section13` 13 w600, `small11_5` **13/18**, `tiny11` 12 w500, `nav10_5` **12** w500, `mono11` = `codeSp + 1.5`, `mono10` = `codeSp + 0.5`. The code-size choices in Settings become 12/13/14 (`codeSp` default 12).
- `object Space { val xs = 4.dp; val s = 8.dp; val m = 12.dp; val l = 16.dp; val xl = 24.dp }` exposed as `Rc.space`.
- `IconBtn` tap area is `48.dp` (the icon stays at its current size). `TopBar` padding is adjusted so the header height stays the same.
- `@Composable fun StatusDot(state, modifier, pulse, label: Boolean = false)`. With `label = true`, `needs_you` shows "needs you" (amber) and `error` shows "failed" (coral) next to the dot. Sessions and Home rows pass `label = true`.
- `@Composable fun EmptyState(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: (() -> Unit)? = null)`. When `action` is set, it shows a `RcButton(action, ButtonKind.Primary)`. Add actions where a next step exists: Sessions Active → "Start a session", Library boards → "New board", Changes → none.
- `fun commandSummary(t: Item.Tool): String?`: for `kind == "execute"`, the command if the title is generic (`"Run Command"`, `"Shell"`, `"Bash"`, case-insensitive) and `t.rawInput`/`t.command` has one. **Check `model/State.kt` for which field the tool input arrives in.** If no field carries the command, return null and leave a `// TODO(daemon)` note in the plan's follow-ups instead of inventing a field.
- `fun groupTools(items: List<Item>): List<Any>`: three or more consecutive `Item.Tool`s (none of them `needs_you`/failed) collapse into one `ToolGroup(tools)` row: "Ran N commands · read M files", which expands on tap.
- Prefs: `nicknames: Flow<Map<String, String>>`, `suspend fun setNickname(computerId: String, name: String?)` (blank → remove). Home header and Computer hero show `nickname ?: machine.name`. Long-pressing the name opens a rename sheet with one text field: label "Nickname", a `Save` button, and an empty field means "use the computer's name".
- Copy: `ContainerParts.kt` "OK" → "Dismiss". The `SessionScreen` "Session not found" text: "Sessions → History" → "Sessions → All".

- [ ] **Step 1: Write the failing tests.** `TokensTest`: `assertEquals(15f, RcType.body13.fontSize.value)`, `assertEquals(13f, RcType.small11_5.fontSize.value)`, `assertEquals(12f, RcType.nav10_5.fontSize.value)`. `ComponentsTest`: `IconBtn` bounds ≥ 48dp, `EmptyState(action = "Start a session")` click calls back, and `StatusDot(needs_you, label = true)` shows "needs you". `ToolLineTest`: `commandSummary` returns the command for a generic title; `groupTools` folds 3 tools into one group and leaves 2 alone. `PrefsNicknameTest`: set, read, then blank removes it.
- [ ] **Step 2: Run them and check they fail.**
- [ ] **Step 3: Implement.** Also replace the ad-hoc `fontSize = … * 1.06f` / `* 1.04f` / `15.sp` overrides with named styles, and snap 3/5/7/9/10/14dp paddings in `Basics.kt`, `HomeScreen.kt`, `SessionsScreen.kt`, `SettingsScreen.kt` to `Rc.space` steps (10 → 12, 14 → 16, odd values → the nearest step).
- [ ] **Step 4: Run the full unit suite.** `BottomNavTest` (labels at 1.3× font) **must** still pass at 12sp. If it doesn't, drop the nav label to 11.5sp and note it. Fix layout tests that depended on old sizes by asserting behaviour, not pixels.
- [ ] **Step 5: Commit** `android: readable type scale, 48dp targets, 4/8 spacing, status words, actionable empty states, computer nickname`.

---

### Task 2: Four bottom tabs (Home · Sessions · Library · Computer)

**Files:**
- Create: `android/app/src/main/res/drawable/ic_layers.xml` (Lucide "layers", same stroke style as `ic_list.xml`)
- Modify: `android/app/src/main/java/dev/remotecontrol/ui/components/BottomNav.kt`
- Modify: every `BottomNav(...)` caller: `HomeScreen.kt`, `SessionsScreen.kt`, `SettingsScreen.kt` (removed in Task 5), `design/DesignScreen.kt`, `knowledge/KnowledgeScreen.kt`
- Modify: `android/app/src/main/java/dev/remotecontrol/ui/AppNav.kt` (`go`, palette `Settings` action)
- Test: `android/app/src/test/java/dev/remotecontrol/ui/components/BottomNavTest.kt`, and fix `tab-Knowledge`/`tab-Settings` assertions in `KnowledgeScreenTest.kt`, `KnowledgeSettingsScreenTest.kt`, `HomeScreenTest.kt:55`

**Interfaces:**
- Produces: `enum class Tab(val label: String, val icon: Int) { Home, Sessions, Library, Computer }` with icons `ic_home`, `ic_list`, `ic_layers`, `ic_monitor`. `fun BottomNav(selected: Tab, onSelect: (Tab) -> Unit)` (the `knowledge` parameter and `navTabs()` are removed, because the bar no longer changes shape).
- Produces: `Routes.COMPUTER = "computer"`. In `AppNav.go`, `Tab.Library` goes to `Routes.DESIGN` and `Tab.Computer` goes to `Routes.COMPUTER`. Until Task 5 exists, `Routes.COMPUTER` renders the existing `SettingsScreen`. Keep `Routes.SETTINGS` as a pushed (non-tab) route.

- [ ] **Step 1: Update `BottomNavTest`.** Keep `tabsHaveEqualWidthsAndFullLabelsAtLargeFont` (it loops `Tab.entries`). Replace `knowledgeTabOnlyWhenTheComputerHasIt` with:

```kotlin
@Test fun fourFixedTabs() {
    assertEquals(listOf("Home", "Sessions", "Library", "Computer"), Tab.entries.map { it.label })
    rule.smallPhone { BottomNav(Tab.Home, onSelect = {}) }
    rule.onNodeWithTag("tab-Library").assertExists()
    rule.onNodeWithTag("tab-Settings").assertDoesNotExist()
}
```

- [ ] **Step 2: Run it and check it fails** (it won't compile: `Tab.Library` doesn't exist yet).
- [ ] **Step 3: Implement.** Change the enum and `BottomNav`. Update the callers: `DesignScreen` and `KnowledgeScreen` pass `Tab.Library`, `SettingsScreen` passes `Tab.Computer`. Change `go` in `AppNav` and the palette `Settings` action (`nav.navigate(Routes.SETTINGS)`). In the knowledge tests, assert `tab-Library` instead of `tab-Knowledge`. In `KnowledgeSettingsScreenTest`, delete the two `tab-Knowledge` lines, because the bar no longer depends on the feature. `HomeScreenTest.noDuplicateShortcutRow` should now count `"Computer"`, not `"Settings"`.
- [ ] **Step 4: Run the full unit suite.** Expected: PASS.
- [ ] **Step 5: Commit** `android: four bottom tabs — Home, Sessions, Library, Computer`.

---

### Task 3: Session — 3 tabs, Preview/Terminal/Repository as overlays

**Files:**
- Modify: `android/app/src/main/java/dev/remotecontrol/ui/screens/session/SessionScreen.kt`
- Modify: `android/app/src/main/java/dev/remotecontrol/ui/screens/session/ChangesTab.kt` (branch row at the top)
- Modify: `android/app/src/main/java/dev/remotecontrol/ui/palette/CommandPalette.kt` (`TABS` labels)
- Test: `android/app/src/test/java/dev/remotecontrol/ui/screens/session/SessionToolsTest.kt` (new); update `ComponentsTest.kt:39-41` (`ScrollTabs` test: use its own fixture labels, or switch to `"Changes"`/`"Files"`)

**Interfaces:**
- Produces: `fun sessionTabs(u: SessionUi): List<TabSpec>` returns exactly `chat`, `changes`, `files`.
- Produces: `enum class SessionTool { Preview, Terminal, Repository }` and `fun routeTab(key: String): Pair<String, SessionTool?>` in `SessionScreen.kt`. Mapping: `"preview"` → `"chat" to Preview`, `"terminal"` → `"chat" to Terminal`, `"git"` → `"changes" to Repository`, `"chat"|"changes"|"files"` → itself `to null`, anything else → `"chat" to null`.
- Produces: `ChangesTab(s, onAsk, onOpen, onSendReview, onOpenRepository: () -> Unit = {}, git: GitSource = StoreGit)`. Use the existing source type in `git/GitSource.kt`. If its default store object has a different name, use that one.
- Consumes: the existing `GitTab`, `PreviewTab`, `TerminalTab` composables unchanged, and `branchLine(RepoStatus)` from `git/GitTab.kt`.

- [ ] **Step 1: Write the failing tests** in `SessionToolsTest`:

```kotlin
@Test fun threeTabs() = assertEquals(listOf("chat", "changes", "files"), sessionTabs(ui()).map { it.id })
@Test fun routeTabMapsOldKeys() {
    assertEquals("chat" to SessionTool.Preview, routeTab("preview"))
    assertEquals("chat" to SessionTool.Terminal, routeTab("terminal"))
    assertEquals("changes" to SessionTool.Repository, routeTab("git"))
    assertEquals("files" to null, routeTab("files"))
    assertEquals("chat" to null, routeTab("agents"))
}
@Test fun headerButtonsOpenPreviewAndTerminalAndBackReturns() {
    // render SessionScreen for a live session (reuse SessionOverlaysTest's setup)
    rule.onNodeWithTag("open-preview").performClick()
    rule.onNodeWithTag("tool-preview").assertExists()
    Espresso.pressBack()
    rule.onNodeWithTag("tool-preview").assertDoesNotExist()
    rule.onNodeWithText("Chat").assertIsDisplayed()
}
```

Use the `ui()` helper from `AgentViewTest`, or copy it. Use the `SessionScreen` setup from `SessionOverlaysTest`.

- [ ] **Step 2: Run them and check they fail.**
- [ ] **Step 3: Implement.**
  - Add `var tool by rememberSaveable(id) { mutableStateOf<SessionTool?>(null) }`.
  - The initial tab comes from `routeTab(Store.lastTab[id] ?: "chat")`, and its tool becomes the initial `tool`. The palette `OpenTab` handler also goes through `routeTab`.
  - Add two `IconBtn`s to the `TopBar` actions, before Search: `ic_globe` "Preview" (tag `open-preview`) and `ic_term` "Terminal" (tag `open-terminal`).
  - When `tool != null`, render it the same way `fileAt` is rendered: a `BackHandler { tool = null }`, then an `RcScreen` with `TopBar("Preview"|"Terminal"|"Repository", subtitle = sum.title, onBack = { tool = null })`, the existing tab composable inside a `Box(Modifier.testTag("tool-${name.lowercase()}"))`, and `return`. Put this check **after** the `diffAt`/`commitAt`/`fileAt` checks, so a diff opened from the Repository view still draws on top.
  - Preview's `onScreenshot` adds the attachment, sets `tool = null` and `tab = "chat"`.
  - Delete the `"git"`, `"preview"` and `"terminal"` branches from the tab `when`.
  - In `ChangesTab`, add a first `item`: a `GroupItem` with the branch name as title, `branchLine(status)` as subtitle, `ic_branch` leading and `ic_right` trailing, tag `repo-row`, `onClick = onOpenRepository`. Load the status once per `s.lastSeq / 20` the same way `otherHere` is loaded. On error, hide the row.
  - Rename palette labels to `"Open Repository"` for `git`. Keep `Preview` and `Terminal`.
- [ ] **Step 4: Run the full unit suite.** Expected: PASS. `ChangesTabTest` still passes because the default `git` source is only touched inside a `LaunchedEffect`. If it fails, pass a fake source in the test.
- [ ] **Step 5: Commit** `android: session has Chat · Changes · Files; Preview, Terminal and Repository open from the header`.

---

### Task 4: Library — Boards and Knowledge under one tab

**Files:**
- Create: `android/app/src/main/java/dev/remotecontrol/ui/screens/LibraryHeader.kt`
- Modify: `design/DesignScreen.kt` (title row), `knowledge/KnowledgeScreen.kt` (title row), `AppNav.kt` (pass `onSection`)
- Test: `android/app/src/test/java/dev/remotecontrol/ui/screens/LibraryHeaderTest.kt`

**Interfaces:**
- Produces: `enum class LibrarySection { Boards, Knowledge }` and `@Composable fun LibraryHeader(section: LibrarySection, knowledge: Boolean, onSection: (LibrarySection) -> Unit, actions: @Composable RowScope.() -> Unit = {})`. It shows the title `"Library"` (`RcType.title22`) with `actions` at the end. Below that, when `knowledge` is true, a `Segmented(listOf("Boards", "Knowledge"))` tagged `library-sections`.
- `DesignScreen` and `KnowledgeScreen` each get a new parameter `onSection: (LibrarySection) -> Unit = {}` and replace their `Text("Design"/"Knowledge", title22)` title row with `LibraryHeader`. The existing per-screen icon buttons move into `actions`. DesignScreen's own `Designs · Boards` switch stays under the header.
- In `AppNav`, `onSection` navigates between `Routes.DESIGN` and `Routes.KNOWLEDGE` with `launchSingleTop = true` and `popUpTo(Routes.HOME) { saveState = true }`, `restoreState = true` (the same options as `go`).

- [ ] **Step 1: Write the failing tests:**

```kotlin
@Test fun showsKnowledgeSegmentOnlyWithTheFeature() {
    rule.smallPhone { LibraryHeader(LibrarySection.Boards, knowledge = false, onSection = {}) }
    rule.onNodeWithText("Library").assertIsDisplayed()
    rule.onNodeWithTag("library-sections").assertDoesNotExist()
}
@Test fun switchingSectionsReportsIt() {
    var picked: LibrarySection? = null
    rule.smallPhone { LibraryHeader(LibrarySection.Boards, knowledge = true, onSection = { picked = it }) }
    rule.onNodeWithText("Knowledge").performClick()
    assertEquals(LibrarySection.Knowledge, picked)
}
```

- [ ] **Step 2: Run them and check they fail.**
- [ ] **Step 3: Implement** as described in Interfaces. `knowledge` = `state.machine?.has(Feature.KNOWLEDGE) == true`.
- [ ] **Step 4: Run the full unit suite.** `DesignScreenTest` and `KnowledgeScreenTest` may assert the old titles. Update those asserts to `"Library"`.
- [ ] **Step 5: Commit** `android: Library tab holds Boards and Knowledge`.

---

### Task 5: Computer tab, Settings cut down to app preferences

**Files:**
- Create: `android/app/src/main/java/dev/remotecontrol/ui/screens/ComputerScreen.kt`
- Modify: `SettingsScreen.kt` (remove the moved groups and the `BottomNav`, add a `TopBar` with back), `HomeScreen.kt` (remove the `"Computer"` health section and the `"Today"` usage block), `SessionsScreen.kt` (Schedules segment → chips, see Task 6), `AppNav.kt`
- Test: `android/app/src/test/java/dev/remotecontrol/ui/screens/ComputerScreenTest.kt` (new). Move the lid, containers and software tests from `SettingsScreenTest.kt` into it.

**Interfaces:**
- Produces: `@Composable fun ComputerScreen(state: AppState, onNavigate: (Tab) -> Unit, onSettings: () -> Unit, onContainers: () -> Unit, onSchedules: () -> Unit, onPair: () -> Unit, onSwitchComputer: () -> Unit, onLid: (Boolean) -> Unit = …, onLidTimeout: (Int) -> Unit = …, updateSheet: @Composable (onDismiss: () -> Unit) -> Unit = { UpdateSheet(it) }, onUpdateClosed: () -> Unit = { Store.clearFinishedUpdate() })`. The defaults are the same ones `SettingsScreen` has today.
- Layout, top to bottom (board screen 7):
  1. `ScreenTitle("Computer")` with a gear `IconBtn(ic_gear, "Settings", onSettings)` tagged `open-settings`.
  2. Hero `Group`: name + `StatusDot` + `homeSubline(...)`, a `"Switch"` text button → `onSwitchComputer`, then `ComputerHealth` (move it from `HomeScreen.kt` and make it `internal`), then the Today usage block (move the code under `item { SectionTitle("Today") }` from `HomeScreen.kt`, uses `homeModel(state)`).
  3. `SectionTitle("Running on this computer")`: Containers (moved as is, same tag), `GroupItem("Schedules", subtitle = nextRunText(...) ?: "Run tasks on a timer", tag "schedules-entry")` only with `Feature.SCHEDULES`, then the whole Keep-awake group (moved as is, `lid-switch` tag, the lid timeout segment and its caption).
  4. `SectionTitle("Installed")`: the Coding tools rows (moved), then "rc on this computer" + "Check for updates" (moved, same tags), plus the Cloudflare tunnel row.
  5. When `state.machine == null`: the hero shows "Not connected" and a `"Pair a computer"` row → `onPair`. Every section that needs `machine` is hidden.
- `SettingsScreen` keeps, in order: `Notify me when`, `Look & feel` (Appearance rows + the two Voice rows), `Agent defaults` (Ask before + the Knowledge row when the feature is on), `Computers` (the saved-computer list, switch/forget, "Scan a new pairing code", caption), `About`. It gains `onBack: () -> Unit` and loses `onNavigate`, `onContainers`, `onLid*`, `updateSheet`, `onUpdateClosed`. Move the helpers (`lidSubtitle`, `LID_TIMEOUTS`, `timeoutLabel`, `versionText`, `LID_METHOD`) to `ComputerScreen.kt`, keeping them `internal`.
- `AppNav`: `Routes.COMPUTER` → `ComputerScreen` (`onSettings` = navigate `Routes.SETTINGS`, `onContainers` = navigate `Routes.CONTAINERS`, `onSchedules` = navigate `Routes.SCHEDULES`, `onSwitchComputer` = `picker = true`). `Routes.SETTINGS` → `SettingsScreen(onBack = { nav.popBackStack() })`. New `Routes.SCHEDULES = "schedules"` renders the existing `SchedulesPane(...)` (same arguments `SessionsScreen` passes today) inside `RcScreen(header = { TopBar("Schedules", onBack = …) })`. Home's `onOpenSchedules` now navigates to `Routes.SCHEDULES`. `KnowledgeSettingsScreen`'s fallback back becomes `go(Tab.Computer)`.

- [ ] **Step 1: Write the failing tests** in `ComputerScreenTest`. Move these from `SettingsScreenTest`, changing only the composable under test: `lidRowTellsTheTruth`, `lidProtectedSaysReachable`, `lidRefusedShowsTheReason`, `lidTimedOutSaysPaused`, `lidTimeoutChoiceShowsOnlyWhenTheDaemonSupportsIt`, `lidTimeoutHiddenOnOlderDaemon`, `lidOffSaysItSleeps`, `closeLidProtectionIsAChoice`, `containersRowOnlyWithTheFeature`, `softwareHiddenOnOlderDaemon`, `versionWithoutUpdateFeatureShowsOnlyTheVersion`, `updateFeatureShowsVersionAndOpensTheSheet`, `versionTextSkipsMissingParts`. Add:

```kotlin
@Test fun gearOpensSettings() { var n = 0; show(onSettings = { n++ }); rule.onNodeWithTag("open-settings").performClick(); assertEquals(1, n) }
@Test fun schedulesRowOnlyWithTheFeature() { show(machine = Machine("m", "mac")); rule.onNodeWithTag("schedules-entry").assertDoesNotExist() }
@Test fun notConnectedStillRendersAndOffersPairing() {
    var paired = 0; show(state = AppState(), onPair = { paired++ })
    rule.onNodeWithText("Not connected").assertIsDisplayed()
    rule.onNodeWithText("Pair a computer").performClick(); assertEquals(1, paired)
}
```

In `SettingsScreenTest`, keep `choosingPaperSavesTheTheme` and add `@Test fun onlyAppSections()`. It asserts that `"Notify me when"`, `"Look & feel"`, `"Agent defaults"`, `"Computers"` and `"About"` exist (use `performScrollTo`), and that `"Keep awake"` and `"Containers"` do not.

- [ ] **Step 2: Run them and check they fail.**
- [ ] **Step 3: Implement** as described in Interfaces. Move code; don't rewrite it.
- [ ] **Step 4: Run the full unit suite.** `HomeScreenTest` and `SchedulesScreenTest` must still pass. Adjust only the assertions that looked for the moved "Today"/"Computer" sections on Home.
- [ ] **Step 5: Commit** `android: Computer tab; Settings keeps only app preferences`.

---

### Task 6: Sessions — filter chips instead of segments

**Files:**
- Modify: `android/app/src/main/java/dev/remotecontrol/ui/screens/SessionsScreen.kt`
- Test: `WorktreeUiTest.kt` (`sessionsHasWorktreesSegment`), `SchedulesScreenTest.kt` (`sessionsTabHidesSchedulesWithoutTheFeature`, `sessionsTabShowsSchedulesWithTheFeature`)

**Interfaces:**
- Produces: `enum class SessionFilter { Active, All, Worktrees, Scheduled }` and `fun scheduledSessions(all: Collection<SessionSummary>): List<SessionSummary>`, which keeps sessions whose `schedule != null`, newest `updatedAt` first.
- Remove `SCHEDULES_TAB`, `requestedTab` and `onTabRequestDone` (Home no longer deep-links here; Task 5 sends it to `Routes.SCHEDULES`). Also remove the `schedules` and `schedulesReload` parameters/state if nothing else uses them.
- The chip row is a horizontally scrollable `Row` of `Chip`s (the existing `ui/components` Chip), tag `sessions-filters`, each chip tagged `filter-<Name>`. The selected chip uses the accent wash, as on board screen 3.
- `Scheduled` shows `scheduledSessions(...)` grouped by project, with the same rows as Active (the `ScheduleTagChip` is shown). Empty text: `"No sessions started by a schedule yet."`

- [ ] **Step 1: Update the tests.** `sessionsHasWorktreesSegment` clicks `filter-Worktrees`. `sessionsTabHidesSchedulesWithoutTheFeature` asserts `filter-Scheduled` does not exist, and `…ShowsSchedulesWithTheFeature` asserts it exists. Add a pure test: `scheduledSessions(listOf(a(schedule=null), b(schedule=tag, updatedAt="2026-12-18T10:00:00Z"), c(schedule=tag, updatedAt="2026-12-18T11:00:00Z")))` returns `[c, b]`.
- [ ] **Step 2: Run them and check they fail.**
- [ ] **Step 3: Implement.** Replace the `Segmented` with the chip row. `tab == 3` now means the Scheduled filter (a list of sessions, not `SchedulesPane`).
- [ ] **Step 4: Run the full unit suite**, then build separately with `:app:assembleDebug`. Expected: both succeed.
- [ ] **Step 5: Commit** `android: Sessions filters as chips; Scheduled lists sessions a schedule started`.

---

---

## Part 2 — Rules (board screens 10–11). Android first, daemon last.

This part reverses one old decision on purpose: `daemon/src/memory.ts` says "rc never writes into a CLI's own files". Rules writes them, but **only when the user taps Save/Add/Delete**. Never automatically.

Files the feature touches on the computer:
- every project: `~/.claude/CLAUDE.md` (source of truth) mirrored to `~/.kiro/steering/rc-rules.md`
- this project: `<cwd>/CLAUDE.md` mirrored to `<cwd>/.kiro/steering/rc-rules.md`
- memories: `~/.claude/projects/<claudeSlug(cwd)>/memory/*.md` (list, read, delete). After a delete, the matching `- [..](file.md)` line is removed from `MEMORY.md`.

The mirror file starts with front matter `---\ninclusion: always\n---\n` and the comment `<!-- Written by rc from CLAUDE.md. Edit it in rc or in CLAUDE.md. -->`.

### Task 8: Android Rules UI behind `Feature.RULES`

**Files:**
- Modify: `android/app/src/main/java/dev/remotecontrol/model/Protocol.kt` (`const val RULES = "rules"`), new `model/Rules.kt`
- Create: `knowledge/RulesSource.kt` (interface + `StoreRules` using `Store.request`), `ui/screens/rules/RulesPane.kt`, `ui/screens/rules/RuleEditorScreen.kt`, `ui/screens/rules/MemoryScreen.kt`
- Modify: `ui/screens/LibraryHeader.kt` (third section `Rules` when `Feature.RULES`), `AppNav.kt` (routes `rules`, `rules/edit?scope=&project=`, `rules/memory?project=&file=`)
- Test: `ui/screens/rules/RulesPaneTest.kt`, `RuleEditorScreenTest.kt`, `model/RulesProtocolTest.kt`, with a `FakeRules` source

**Interfaces (protocol, the daemon implements the same in Task 9):**
- `rulesList {project}` → `{ global: RuleFile, project: RuleFile, memories: [{file, name, description, type}] }`, where `RuleFile = {path, exists, sections: [string], mtime}`. `sections` are the `#`/`##` headings.
- `rulesRead {scope: "global"|"project", project}` → `{path, text, mtime}`
- `rulesWrite {scope, project, text, baseMtime}` → `{mtime}`. Error `conflict` when the file changed since `baseMtime`.
- `rulesAdd {project, text}` → `{scope, path}`. The daemon decides the scope (Task 9) and appends `- text` under `## Rules added from the phone`.
- `memoryRead {project, file}` → `{name, type, text}` · `memoryDelete {project, file}` → `{}`
- Kotlin: `@Serializable data class RuleFile(val path: String, val exists: Boolean, val sections: List<String> = emptyList(), val mtime: Long? = null)`, `MemoryEntry(file, name, description, type)`, `RulesList(global, project, memories)`.

- [ ] **Step 1: Write the failing tests.** Protocol: decode a sample `rulesList` reply. `RulesPaneTest`: with the fake, it shows "Every project", "This project" with "No rules yet" when `exists == false`, and the memory rows with type tags. Typing in the add box and tapping `Add` calls `rulesAdd` once with the text, then the list reloads. `Add` is disabled while the box is blank. `RuleEditorScreenTest`: Save sends `baseMtime`. A `conflict` error shows inline "This file changed on your computer. Reload to see the new version" with a `Reload` button; the text you typed is kept. Back with unsaved edits asks "Discard your changes?" (`Discard` / `Keep editing`). `MemoryScreen`: Delete asks `Delete "<name>"?` with buttons `Delete memory` / `Cancel`.
- [ ] **Step 2: Run them and check they fail.**
- [ ] **Step 3: Implement.** The editor is a monospace `BasicTextField` that fills the screen, with `Save` in the `TopBar`. The "Followed by" chips show the CLIs from `state.machine.clis` that are installed. Without `Feature.RULES`, the Library has no Rules segment, so nothing changes on an old daemon.
- [ ] **Step 4: Run the full unit suite**, then `:app:assembleDebug` separately.
- [ ] **Step 5: Commit** `android: Rules in Library — edit CLAUDE.md, add a rule, see what the AI remembered (feature rules)`.

### Task 9: Daemon `rules` feature

**Files:**
- Create: `daemon/src/rules.ts`, `daemon/test/rules.test.ts`
- Modify: `daemon/src/server.ts` (6 handlers in `handlers`), `daemon/src/constants/index.ts` (`FEATURE.rules = 'rules'`, add to `FEATURES`), `daemon/src/memory.ts` (only the header comment), `docs/protocol.md` (new "Rules" section)

**Interfaces:**
- `export function rulesList(cwd: string, home = homedir()): RulesList`, `readRules(scope, cwd, home)`, `writeRules(scope, cwd, text, baseMtime, home)` (throws `ConflictError` on mtime mismatch; writes atomically via a temp file in the **same folder** + rename, so `/tmp` is never used; then writes the mirror), `addRule(cwd, text, home): {scope, path}`, `readMemory(cwd, file, home)`, `deleteMemory(cwd, file, home)`.
- `addRule` scope choice, with no model call: `project` if the text names a file or folder that exists in `cwd` or mentions `basename(cwd)`; otherwise `global`. (The user can move a rule by editing; keep it simple.)
- Safety: `file` must match `/^[A-Za-z0-9._-]+\.md$/` and must not be `MEMORY.md` (else `BadRequest`). `text` ≤ 64 KB. Paths are always built from `home`/`cwd`, never taken from the request.

- [ ] **Step 1: Write the failing tests** in `rules.test.ts` using a temp home and project made with `mkdtempSync` inside `test/.tmp-rules-*` (remove it in `after`; never leave files in `/tmp`). Cover: list with no files (`exists: false`); write creates `CLAUDE.md` **and** the kiro mirror with `inclusion: always`; write with a stale `baseMtime` throws a conflict; `addRule("never restart the daemon")` → global, appended under `## Rules added from the phone` (created once, reused next time); `addRule("in android/ use JDK 21")` with `android/` existing → project; `deleteMemory` removes the file and its `MEMORY.md` line; `deleteMemory("../x.md")` and `"MEMORY.md"` → BadRequest.
- [ ] **Step 2: Run and check they fail:** `cd daemon && node --test test/rules.test.ts`.
- [ ] **Step 3: Implement** `rules.ts` and wire the handlers (`project` resolves like the other handlers that take a project path).
- [ ] **Step 4: Run** `node --test test/rules.test.ts`, then `npm test`, then `node_modules/.bin/tsc -p .`. All pass.
- [ ] **Step 5: Commit** `daemon: rules feature — read, edit and add rules both CLIs follow; list and delete Claude memories`. **Do not restart the daemon.** Tell the user the Rules segment appears after their next `rc` restart or update.

### Task 10: Check on the device and update the board

- [ ] Run `:app:assembleDebug` (as its own command) and give the user the APK path. Do **not** install it with adb while the user is connected from their phone, unless they ask.
- [ ] Use `board_read` to check for open comments. Reply with `design_add` on the affected `frameId` if the build changed anything visible on screens 2–8.
- [ ] Update `docs/protocol.md` only if a route or tab name appears there (`grep -n "Settings tab\|Design tab" docs/`).
