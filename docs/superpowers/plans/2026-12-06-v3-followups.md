# v3 follow-ups — lid protection, responsive designs, richer design studio, UI cleanup, new logo — Plan (draft, not started)

> Status: draft for later, from feedback on 2026-12-06. Same working mode as v3: build everything, then one test pass (on the Android 15 emulator + the user's phone).

## 1. Close-lid protection doesn't work

**What we know:**
- The macOS sudoers rule is installed: `/etc/sudoers.d/remote-control`, root:wheel, 0440.
- `pmset -g` shows `SleepDisabled 0` while idle, which is expected.
- The phone switch exists, but in practice the laptop still sleeps when the lid closes.

**Investigate first:**
1. Reproduce: start a task, check `pmset -g | grep SleepDisabled` (it should be 1), close the lid, and see whether the session keeps streaming.
2. Check `sudo -n /usr/bin/pmset -a disablesleep 1` **as the launchd service user**. It may fail under launchd (environment/PATH, `requiretty`, rule line doesn't match the exact argv, `-n` refused). Log the exit code and stderr; today they are swallowed (`.catch(() => ({ code: 1 }))`).
3. Is engage ever called? `awake.set(true)` runs only on session *activity*; an idle open session or a running terminal/dev server doesn't count.
4. Wi-Fi drops when the lid closes, even if the Mac stays awake (macOS powers down Wi-Fi in some states), so the tunnel dies → it looks like sleep.
5. A second daemon or a stale `caffeinate` from earlier runs.

**Fix plan:**
- `awake` reports the real reason: `lidStatus: 'protected' | 'no-rule' | 'sudo-failed: <msg>' | 'off-by-choice' | 'idle'`, shown in Settings and on Home.
- Keep the laptop awake for **running terminals / dev servers / previews** too, not only agent turns (an option, on by default).
- Settings → **"Test lid protection"**: engages for 60 s and shows `SleepDisabled` and the network state, so the user can close the lid and verify.
- If the rule is missing or broken, show the exact one-line fix (`rc install` → "add lid rule") with a copy button.
- Linux/WSL/Windows: the same reason reporting; WSL's lid action goes through `powercfg` on the Windows side (check with WSL interop as a non-admin user).
- Wi-Fi: document that "Wake for network access" / power-adapter settings are needed and detect the tunnel dropping during a lid-close.

## 2. Designs must be responsive, desktop first

- **The default device becomes Desktop** (1280 px), not Phone.
- **Every design is responsive:** the prompt requires fluid layouts with breakpoints at 640 / 768 / 1024 / 1280 that are checked at each, no horizontal scroll at 360 px, touch targets of at least 44 px on small screens, and images and type that scale.
- **The viewer gets device presets:**
  - Desktop 1280 (scaled to fit the phone with pinch-zoom), Laptop 1024, Tablet 768, Phone 390, and custom.
  - Rotate, and **side-by-side breakpoints** (Desktop and Phone at the same time).
  - The width is applied with a real viewport (a meta override + layout width), not a CSS zoom hack.
- **Responsive check:** after each version the daemon renders it headless at 3 widths (e.g. Playwright if present, otherwise skipped) and reports horizontal overflow or clipped text back to the agent ("fix these breakpoints").

## 3. A richer design studio (more features)

### Creating
- **Start from a reference:** a screenshot or photo ("make it like this"), a URL (fetch and describe its layout), or one of the project's existing pages (from Preview).
- **Templates:** dashboard, settings, onboarding, pricing, auth, empty states, error pages, emails.
- **Multi-page projects:** a design can have several pages with shared nav, plus a page list in the viewer.
- **Design system mode:** generate or edit the project's tokens (colors, type scale, spacing, radius, shadows off) as a living style guide page; every new design uses it.
- **Component library:** save a part of a design as a reusable component, then insert components into new prompts ("use the PrimaryButton and PriceCard").
- **Content:** a realistic mock-data generator (names, prices, charts), and placeholder images from the project's assets.

### Iterating
- **Pin comments** (exists) plus **draw on top** (freehand, arrows, boxes), sent as an image with the notes.
- **Quick tweaks without the agent:**
  - sliders for color, spacing, radius and font size (the CSS variables the agent exposes)
  - an "apply to all versions" option
  - "Keep" bakes the changes into the next version
- **Edit text in place:** tap a text and edit it directly (no agent round trip).
- **Undo / redo, branch from any version, merge two variations** ("take the header from A and the cards from B").
- **Variations on request** (exists), shown as a grid with "pick" and "remix".
- **Accessibility check:** contrast, tap-target sizes, alt text, heading order; report shown with one-tap "fix".
- **Dark/light toggle** in the viewer for designs that support both.

### Reviewing and sharing
- **Version timeline with thumbnails** (captured after each version), and a **visual diff** (swipe slider / highlight changed areas).
- **Share links (exists)** plus **comments from viewers** on the shared page (collected in the app).
- **Presentation mode:** full-screen click-through of a flow, auto-advance.
- **Export:**
  - HTML / zip / PNG (exist)
  - PDF of all pages
  - Figma (via HTML-to-Figma import)
  - React/Tailwind component files
- **Handoff:** a specs view (spacing, colors and fonts on tap) for developers.

### Into the codebase
- **Build this** (exists) plus **choose the target** (page path, component folder), then track the build session's progress on the design ("implemented in PR #…").
- **Compare with the live app:** design vs Preview side by side at the same width, with an overlay mode.
- **Sync back:** when the real page changes, offer "update the design from the app".

### Library
- Search, tags, favourites, sorting by project / date / kind; storage usage and cleanup; pin to keep forever.

## 4. UI bugs and cleanup

- **Duplicate navigation:** Home's top "quick actions" row (Sessions, Settings, …) repeats the bottom tab bar. Remove it; keep at most one "New session" entry point (the bottom "Start a new task…" bar already does this). Search stays as the header icon.
- **Audit for other duplicates:** the Design tab header "+" vs the empty-state button; the Sessions header "+" vs Home's task bar; the session header search vs the palette. One entry point each.
- Bottom nav with 4 tabs: check label truncation at 360 dp and large font; equal widths.
- The Segmented "Risky actions" label truncates at large font (seen earlier), so check every segmented control at font scale 1.3.
- The new connection banner + status bar padding on every screen (Home, Sessions, Design, Settings, session) on Android 14 and 15.
- Sheets on Android 15 (already fixed): re-check every sheet (new session, end worktree, rename, share, delete, design).
- **One full screenshot pass** on the Android 15 emulator (light + dark, font 1.0 / 1.3) and fix all visual issues found, in one batch.

## 5. Logo: the "rc" monogram (concept E), confirmed 2026-12-06

**The logo is concept E from the icon canvas** (https://claude.ai/artifact/T1AJzh3fvsCEQtFBgojdmN, board "Icon concepts", card "E · rc monogram"): a geometric lowercase **rc** — the command you type — in near-black on a flat azure tile. Flat, no shadows, no gradients.

**Exact mark** (108 × 108 adaptive-icon viewport, round caps):
- Background: solid `#5B8CFF` (azure, = `Rc.accent`).
- r: `M32 74V52C32 44 37 40 45 40H48`, stroke `#0E0F12`, width 8 (10 at ≤ 48 dp).
- c: `M78 46C75 42 71 40 66 40C58 40 52 46 52 57C52 68 58 74 66 74C71 74 75 72 78 68`, stroke `#0E0F12`, width 8 (10 at ≤ 48 dp).
- Themed/monochrome (Android 13+): the same two paths, single colour, transparent background.

**Replace today's `>_` icon everywhere:**
1. `res/drawable/ic_launcher_background.xml` → solid azure; `ic_launcher_foreground.xml` → the r + c paths in `#0E0F12`, kept inside the 66 dp safe zone (scale ≈ 0.8 around the centre if any end touches it).
2. `ic_launcher_monochrome.xml` → the same paths in black (the system tints it).
3. Splash (`values-v31/themes.xml`): mark on azure icon background, Graphite window background (unchanged colours).
4. Notification small icon `ic_stat_rc.xml` → white r + c on transparent, 24 dp, stroke ≈ 2.4.
5. In-app `AppMark` (pairing / about screens) uses the same drawables.
6. Daemon/CLI: `rc` banner and the pairing QR page show the monogram (ASCII-free: just the name), docs/README header image, and 3–4 flat store/readme screenshots with the icon.
7. Check at 48 / 72 / 108 dp, themed icons on light and dark wallpaper, and a circle/squircle/teardrop launcher mask.

The other concepts (A–D, F) and the nine E variations (E1–E9 on board "rc monogram — nine directions") stay on the canvas as references; **E as drawn on the first board is the one to ship.**

## Open questions

1. Lid protection: does the laptop **sleep**, or stay awake but **lose the connection**? (The fix differs.)
2. Design default size: Desktop 1280 OK, or 1440?
3. Figma export: wanted (it needs a Figma import step on your side)?
4. Viewer comments on share links: wanted? (That makes the share page accept input from the internet.)
