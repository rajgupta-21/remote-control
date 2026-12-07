# Lid protection, offline/responsive designs, UI cleanup — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make close-lid protection actually work on macOS, Linux, Windows and WSL (and say why when it can't), make designs render offline and responsively on the phone, keep every design available on the phone without the laptop, and remove duplicate UI.

**Architecture:** Daemon: `Awake` keeps the machine awake *always* while the lid switch is on (not only during agent turns); each OS backend returns a reason string; the Windows backend reads the hidden `LIDACTION` setting with `powercfg /qh`. Designs: the daemon vendors the Tailwind Play CDN script into every version it hands out, so the phone renders offline; the prompt demands responsive layouts; the phone viewer gets width presets and pre-downloads designs. UI: remove Home's duplicate quick-actions row, equal-width bottom nav.

**Tech Stack:** Node 22 + TypeScript (`node --test`), Kotlin + Jetpack Compose (Robolectric tests).

**Spec:** `docs/superpowers/plans/2026-12-06-v3-followups.md` sections 1, 2 and 4, plus the diagnosis and decisions below. Section 3 (richer studio) → separate plan `2026-12-07-design-studio-v2.md`.

## Diagnosis (verified 2026-12-07 on the user's WSL laptop)

- `powercfg /q SCHEME_CURRENT SUB_BUTTONS LIDACTION` prints only the scheme header: LIDACTION is a **hidden** setting. `/qh` shows `Current AC/DC Power Setting Index: 0x00000001`. `parseLidAction` → null → lid never protected. Unelevated `/setacvalueindex … LIDACTION <n>` + `/setactive` succeed (exit 0).
- All OSes: `Awake` engages only while a session is `working`/`needs_you`; it releases on `idle`, so closing the lid between prompts sleeps the laptop. daemon.log: 108 × `Tunnel not found`, gaps of 17 min – 1 h 20.
- All OSes: backend errors are swallowed; status is a boolean.
- Designs: prompt allows `https://cdn.tailwindcss.com`; viewer defaults to `blockNetworkLoads = true` → unstyled page. The real design has 54 Tailwind-only elements and no breakpoint classes.
- Offline: version files are only downloaded inside the viewer; offline project list = `lastProject` only.

## Decisions

- Lid switch ON ⇒ keep awake **and** lid-protected for as long as the daemon runs ("stay reachable"). Switch OFF ⇒ previous behaviour: keep awake (no lid) only during agent turns.
- No "Test lid protection" button: with always-on, the live reason in Settings is the test.
- Keep Tailwind allowed for agents (they use it well); the daemon vendors it. Pinned URL `https://cdn.tailwindcss.com/3.4.17`, cached once in `~/.remote-control/cache/tailwind-3.4.17.js`.
- Default design device = Desktop (1280).
- Headless responsive check (Playwright) is **out**: no browser on the target machines; revisit in the studio plan.
- Android cannot be built on the WSL machine (no JDK/SDK): Android tasks are verified with `./gradlew :app:testDebugUnitTest` on the Mac.

## Global Constraints

- Node ≥ 22.18; no new npm dependencies.
- Copy rules: plain English, no blame; verb-first buttons.
- Nothing needs admin except the existing optional macOS sudoers rule.
- Every lid change made by the daemon is restored on release, on `rc uninstall`, and on next start after a crash (`recover()`).

## Review Focus

1. Daemon crashes while the lid is set to "Do nothing" → next start restores the saved value (Windows `lid.json`, mac `pmset 0`). Test in Task 2.
2. Toggling the switch OFF while protected → lid restored at once, even with no sessions. Test in Task 1.
3. Non-English Windows `/qh` output → parse still works via the hex fallback. Test in Task 2.
4. Design version whose `index.html` has no Tailwind → files returned unchanged (no extra file). Test in Task 5.
5. Tailwind download fails (offline laptop) → `designGet` still succeeds with the CDN tag untouched. Test in Task 5.

---

### Task 1: `Awake` — stay reachable while the switch is on, with a reason

**Files:**
- Modify: `daemon/src/awake.ts`, `daemon/src/types/protocol.ts:65-66`
- Test: `daemon/test/awake.test.ts`

**Interfaces:**
- Produces: `AwakeBackend.engage(lid?: boolean): Promise<{ holding: boolean; lidProtected: boolean; detail?: string }>`
- Produces: `AwakeStatus = { holding; lidProtected; method; lidWanted?: boolean; reason: LidReason; detail?: string }`, `type LidReason = 'protected' | 'off' | 'idle' | 'refused'`
- Produces: `Awake.setLid(on)` engages immediately when `on` (no active session needed); `Awake.set(active)` unchanged signature.

- [ ] **Step 1: Write failing tests** in `awake.test.ts`:
  - `lid on: engages at start-up with no activity` — `new Awake(b, {lid:true}); await a.init()` → calls `['recover','engage']`, `status().reason === 'protected'`.
  - `lid on: set(false) after a turn does not release` — calls stay `['recover','engage']`.
  - `switching lid off with no activity releases` — `await a.setLid(false)` → last call `'release'`, `reason === 'off'`.
  - `lid off: engages without lid only while active` — `new Awake(b,{lid:false})`, `set(true)` → engage called with `false`; `set(false)` → release; `reason === 'off'`.
  - `backend refuses lid: reason refused with detail` — fake engage returns `{holding:true, lidProtected:false, detail:'no sudo rule'}` → `status()` = `{…, reason:'refused', detail:'no sudo rule'}`.
  - Update the three existing tests' expected `status()` objects to include `reason`.
- [ ] **Step 2:** `cd daemon && node --test test/awake.test.ts` → FAIL.
- [ ] **Step 3: Implement.** Desired state = `{ engaged: lid || active, lid }`. `reconcile()` compares desired with current: if engaged but lid mode differs → release then engage(lid). `init()` = `recover()` then reconcile. `reason`: `lid && lidProtected` → `protected`; `lid && engaged && !lidProtected` → `refused`; `!lid` → `off`; else `idle`.
- [ ] **Step 4:** `node --test test/awake.test.ts` → PASS.
- [ ] **Step 5:** Commit `daemon: lid protection stays on while the switch is on; status reports a reason`.

### Task 2: Windows/WSL backend reads the hidden lid setting and reports why

**Files:** Modify `daemon/src/platform/awake-windows.ts`; Test `daemon/test/awake-windows.test.ts`

**Interfaces:** Consumes Task 1's `engage` return type.

- [ ] **Step 1: Failing tests:**
  - `engage queries hidden settings with /qh` — first `powercfg` run is `powercfg.exe /qh SCHEME_CURRENT SUB_BUTTONS LIDACTION`.
  - `falls back to /q when /qh fails` — fake returns code 1 for `/qh`, QUERY for `/q` → `lidProtected: true`.
  - `setting missing from both → detail "Windows hides the lid setting on this PC"` and `lidProtected:false`.
  - `powercfg write refused → detail "Windows refused to change the lid action (locked by policy?)"`.
  - `recover restores a lid.json left by a crash` — write `{ac:1,dc:1}` to stateFile, `recover()` → setac 1, setdc 1, setactive; file removed.
  - `parseLidAction` on a German-style `/qh` sample (labels translated, `0x00000001` values) → `{ac:1,dc:1}`.
  - Update the fake: answer `/qh` with QUERY (the existing `args[0] === '/q'` check).
- [ ] **Step 2:** `node --test test/awake-windows.test.ts` → FAIL.
- [ ] **Step 3: Implement:** query `/qh`, then `/q` if the first is not code 0 or doesn't parse; return `detail` strings above.
- [ ] **Step 4:** PASS. Then real check on WSL: `node -e` script importing `windowsAwake` with the real `runOut`/`spawn` → `engage()` returns `lidProtected:true`; `powercfg.exe /qh … LIDACTION` shows `0x00000000`; `release()` → back to `0x00000001`.
- [ ] **Step 5:** Commit `daemon: Windows lid protection reads the hidden LIDACTION setting (/qh)`.

### Task 3: macOS and Linux backends report why

**Files:** Modify `daemon/src/platform/awake-mac.ts`, `daemon/src/platform/awake-linux.ts`, `daemon/src/platform/index.ts` (`runOut` also returns `stderr`), `daemon/src/platform/service.ts` (`RunOut` type); Test `daemon/test/awake-mac.test.ts`, `daemon/test/awake-linux.test.ts`

**Interfaces:** `RunOut = (cmd, args) => Promise<{ code: number; stdout: string; stderr?: string }>`; `macAwake(run: RunOut, spawn)`.

- [ ] **Step 1: Failing tests:**
  - mac: sudo stderr contains `a password is required` → `detail: 'The lid rule isn't installed — run rc install and allow the lid rule'`.
  - mac: other failure → `detail: 'pmset failed: <first stderr line>'`.
  - mac: `caffeinate` spawn `error` event → `holding:false`.
  - linux: `handle-lid-switch` inhibitor exits within settle time → `detail: 'Your system refused to block the lid switch (polkit). Keep the lid open, or set HandleLidSwitch=ignore in /etc/systemd/logind.conf'`, `holding:true` via sleep-only.
- [ ] **Step 2:** run both files → FAIL.
- [ ] **Step 3:** Implement; update all `runOut` callers' types (tsc).
- [ ] **Step 4:** `npm test && ./node_modules/.bin/tsc -p .` → all pass.
- [ ] **Step 5:** Commit `daemon: mac and linux lid backends say why protection is off`.

### Task 4: Settings shows the real lid state

**Files:** Modify `android/.../model/Protocol.kt:37-38`, `android/.../ui/screens/SettingsScreen.kt:105-120`, `docs/protocol.md` (machine.awake row), `docs/setup.md` (lid section + Linux logind note); Test `android/.../ui/screens/SettingsScreenTest.kt`

**Interfaces:** `AwakeStatus(…, val reason: String = "idle", val detail: String? = null)`.

- [ ] **Step 1: Failing Robolectric tests** for the lid row subtitle:
  - `reason=protected` → "On · stays reachable with the lid closed"
  - `reason=refused, detail=X` → "On, but not protected: X"
  - `reason=off` → "Off — sleeps when the lid closes; runs only while it's open"
- [ ] **Step 2:** `./gradlew :app:testDebugUnitTest --tests '*SettingsScreenTest*'` → FAIL.
- [ ] **Step 3:** Implement; subtitle `maxLines = 3`.
- [ ] **Step 4:** PASS.
- [ ] **Step 5:** Commit `android: Settings shows why close-lid protection is on or off`.

### Task 5: Daemon vendors Tailwind into design versions

**Files:** Create `daemon/src/vendor.ts`; Modify `daemon/src/artifacts.ts` (`readVersion`), `daemon/src/server.ts:350` (`designGet` awaits), `daemon/src/constants/index.ts`; Test `daemon/test/artifacts.test.ts` (new)

**Interfaces:**
- Produces: `tailwindScript(o: { cacheDir: string; fetch: typeof fetch }): Promise<string | null>` — returns cached file text, downloads `TAILWIND_URL` once (timeout 10 s, must be > 50 KB), null on failure.
- Produces: `vendorTailwind(files: Record<string,string>, script: string | null): Record<string,string>` — if `index.html` (base64) contains `<script src="https://cdn.tailwindcss.com…">`, replaces the src with `_rc/tailwind.js` and adds that file; otherwise returns `files` unchanged.
- Constants: `TAILWIND_URL = 'https://cdn.tailwindcss.com/3.4.17'`, `TAILWIND_CACHE = 'cache/tailwind-3.4.17.js'`.

- [ ] **Step 1: Failing tests:** vendoring rewrites the tag and adds `_rc/tailwind.js`; no Tailwind → identical object; `script === null` → unchanged; `tailwindScript` uses the cache on second call (fake fetch called once); fetch rejects → null.
- [ ] **Step 2:** `node --test test/artifacts.test.ts` → FAIL.
- [ ] **Step 3:** Implement; `designGet` = `vendorTailwind(readVersion(...).files, await tailwindScript(...))`. The 5 MB limit applies to the project files only.
- [ ] **Step 4:** PASS + real check: `designGet` on `~/prototypes/.rc/artifacts/create-a-design-…/v1` returns `_rc/tailwind.js`.
- [ ] **Step 5:** Commit `daemon: designs carry their own Tailwind so they render offline`.

### Task 6: Responsive, desktop-first design prompt

**Files:** Modify `daemon/src/artifacts.ts` (`designPrompt`), `daemon/src/server.ts:334` (default device `'desktop'`); Test `daemon/test/artifacts.test.ts`

- [ ] **Step 1: Failing tests** — `designPrompt({...device:'desktop'})` contains: `responsive`, `640`, `768`, `1024`, `1280`, `no horizontal scrolling at 360px`, `44px`, `<meta name="viewport" content="width=device-width, initial-scale=1">`, and `designed first for desktop`; and still contains `cdn.tailwindcss.com` as the only allowed network resource.
- [ ] **Step 2:** FAIL. **Step 3:** implement. **Step 4:** PASS.
- [ ] **Step 5:** Commit `daemon: design prompt requires responsive, desktop-first layouts`.

### Task 7: Viewer width presets + offline-first library on the phone

**Files:** Modify `android/.../ui/screens/design/DesignScreen.kt`, `android/.../design/ArtifactStore.kt`; Test `android/src/test/.../design/ArtifactStoreTest.kt` (new), `DesignScreen` Robolectric test (new, `ui/screens/design/DesignScreenTest.kt`)

**Interfaces:**
- `ArtifactStore.projects(): List<String>` — distinct `cwd`s that have designs.
- `ArtifactStore.needsRefetch(cwd, id, n): Boolean` — saved `index.html` still references `cdn.tailwindcss.com` and has no `_rc/tailwind.js`.
- `val WIDTHS = listOf("Fit" to 0, "Phone" to 390, "Tablet" to 768, "Laptop" to 1024, "Desktop" to 1280)`.

- [ ] **Step 1: Failing tests:**
  - `projects()` lists cwds of all saved designs.
  - `needsRefetch` true for a CDN-only copy, false once `_rc/tailwind.js` exists.
  - DesignScreen offline with a saved design in project B (lastProject = A) shows a B chip and the design.
  - New-design sheet's device segment selects "Desktop" by default.
- [ ] **Step 2:** `./gradlew :app:testDebugUnitTest --tests '*Artifact*' --tests '*DesignScreen*'` → FAIL.
- [ ] **Step 3: Implement:**
  - `DesignScreen.refresh()`: after `mergeRemote`, download the **latest ready** version of every design that isn't saved or `needsRefetch` (sequential; errors shown once).
  - Offline project chips = `lastProject` + `store.projects()`.
  - New-design device order `Desktop, Tablet, Phone`, default 0.
  - Viewer: a `Segmented(WIDTHS)` row above the WebView (remembered per design). For width W > 0 → in `onPageFinished` set the viewport meta to `width=W` via JS; `useWideViewPort = true`, `loadWithOverviewMode = true`, `builtInZoomControls = true`, `displayZoomControls = false`. "Fit" restores `width=device-width`.
  - Viewer `sync()` also re-fetches `needsRefetch` versions.
- [ ] **Step 4:** PASS.
- [ ] **Step 5:** Commit `android: designs saved offline automatically; viewer width presets; desktop default`.

### Task 8: UI cleanup (plan §4)

**Files:** Modify `android/.../ui/screens/HomeScreen.kt:92,213-221`, `android/.../ui/components/BottomNav.kt`; Tests `HomeScreenTest.kt`, `ComponentsTest.kt`

- [ ] **Step 1: Failing tests:**
  - Home has no node with text "Settings" or "Sessions" outside the bottom nav (quick-actions row gone); "Start a new task…" bar still present.
  - BottomNav at 360 dp wide and fontScale 1.3: every tab label is fully shown (`assertTextEquals`, no ellipsis — `TextLayoutResult.hasVisualOverflow == false`) and tab cells have equal widths (±1 dp).
- [ ] **Step 2:** FAIL.
- [ ] **Step 3: Implement:** delete `QuickActions` + its `item`; Home search stays in the header. BottomNav: each tab `Modifier.weight(1f)`, label `maxLines = 1`, `softWrap = false`, min touch height 48 dp.
- [ ] **Step 4:** full `./gradlew :app:testDebugUnitTest` → PASS.
- [ ] **Step 5:** Commit `android: remove duplicate Home quick actions; equal-width bottom nav`.
- [ ] **Step 6 (manual, Mac):** screenshot pass on the Android 15 emulator, light + dark, font 1.0 and 1.3: Home, Sessions, Design (list + viewer at each width), Settings, a session, every sheet. Record any issue found as a follow-up list in this file.

### Task 9: End-to-end verification

- [ ] `cd daemon && npm test && ./node_modules/.bin/tsc -p .` → all pass.
- [ ] Restart the daemon on WSL; Settings shows "On · stays reachable with the lid closed"; `powercfg.exe /qh SCHEME_CURRENT SUB_BUTTONS LIDACTION` → `0x00000000`. Close the lid 10 min on battery and on AC; phone stays connected, same tunnel address. Turn the switch off → value back to `0x00000001`.
- [ ] Phone in airplane mode: Design tab lists designs from every project; the login design renders styled at Phone and Desktop widths.
