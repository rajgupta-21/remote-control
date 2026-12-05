# Polish, dashboard, devtools, onboarding — Plan (draft, not started)

> Status: draft for later. Confirm the open questions at the bottom before building.
> Style guard: keep the approved minimal look: small type, grouped lists, status dots, one accent, **no shadows**. "Playful" means motion, touch feedback and small delights, not decoration.

## 1. Animation

- **Shared motion tokens** in `ui/theme/Motion.kt`:
  - durations: 120 / 200 / 320 ms
  - easings: emphasized decelerate in, accelerate out
  - a spring for drag and drop
  - one place to switch it all off when the system's reduce-motion setting is on
- **Screen transitions:** Home ↔ Sessions ↔ Settings fade-through; opening a session is a shared-element title + status dot from the list row into the header.
- **Lists:** items animate in on first load (stagger of 20 ms, capped at 8), and animate when they're added, removed or reordered.
- **Live state:**
  - the "working" dot pulses softly
  - streaming chat text fades in per chunk
  - the tool-call card expands and collapses with a height animation
- **Sheets:** spring slide and drag-to-dismiss with rubber-band at the top; the scrim fades.
- **Tabs:** the indicator slides between tabs; tab content cross-fades.
- **Numbers:** changed-line counts (+12 −3) and usage totals roll when they change.

## 2. Interactivity / playfulness

- **Haptics:** light tick on toggles and segment changes, confirm buzz on Allow/Deny, a soft "done" pattern when a session finishes.
- **Press states:** a 0.97 scale on tap for rows and buttons.
- **Gestures:**
  - swipe a session row → Stop / End
  - long-press a row → quick actions
  - pull to refresh on Home / Sessions / Git
- **Approval dock:** swipe right = Allow, left = Deny, with a colour fill that follows the finger.
- **Small delights:**
  - a confetti-free "done" check that draws itself
  - empty states with one-line friendly copy and a tiny animated glyph
  - "keep the lid open" nudge with a moon icon
- **Undo snackbars** for destructive actions (discard file, revert hunk, delete worktree) where they can be undone.

## 3. Dashboard (Home)

Sections, top to bottom, all as grouped lists (no cards):
1. **Computer status:** name, connection quality (latency sparkline), tunnel type, battery/charging, awake / lid state, CPU and memory %.
2. **Needs you:** pending approvals across sessions, tap to answer inline.
3. **Running:** live sessions with current tool step and elapsed time.
4. **Dev servers:** port, framework, project, open preview / open terminal.
5. **Recent changes:** last 5 changed files across sessions with +/−; tap opens the diff.
6. **Git at a glance:** per recent project: branch, ahead/behind, uncommitted count, open PR link.
7. **Usage:** prompts and sessions today, and a 7-day chart. Token and cost estimates if the CLI reports them.
8. **Quick actions:** new session, open last project, run `dev` script, search (palette).

The daemon needs a new `machineStats` (cpu, mem, battery, uptime) in the `machine` event, polled every 10 s while connected.

## 4. DevTools: Network, Console, Terminal

### Network (closer to browser DevTools)
- **Filters:** All / Fetch-XHR / JS / CSS / Img / Doc / WS / Other; text filter; "errors only".
- **Columns:**
  - main fields: status, method, path, type, size, time
  - a waterfall bar per row
  - sort by any column
- **Detail tabs:** Headers · Payload · Preview (pretty JSON tree / image) · Response (raw) · Timing (DNS / connect / TTFB / download) · Cookies.
- **Actions:**
  - copy as cURL, copy response, Replay
  - "Edit and replay" (change body and headers, then send)
  - preserve log across reloads, clear
  - export as HAR
- **WebSocket frames:** a list of sent/received messages with time and size.
- **Throttling presets** (Fast 3G / Slow 3G / Offline) done in the proxy.

### Console
- Levels filter (verbose / info / warn / error) and text filter; group repeated messages with a ×N count.
- Expandable object trees for logged objects (serialised to depth 3); clickable stack frames → open file:line in Files.
- **A JS input line** that runs in the page, with history (↑) and the result printed inline.
- Preserve log; clear; copy all; "Ask agent" on any entry (exists).

### Terminal
- Multiple tabs with rename; split view on tablets.
- Command history and search in scrollback; tap a URL or `path:line` to open it.
- Copy mode (select lines); paste; font size pinch.
- **Quick commands bar:** user-saved snippets plus `package.json` scripts (exists).
- Colors and themes; full 256-colour support plus truecolor; a bell flashes the tab.
- Reconnect keeps scrollback (exists); show the exit code and duration.

### Elements (new, optional)
- A DOM tree view from inspect, computed styles, box model; highlight on hover in the page.

## 5. Explore first, connect later (onboarding)

- The first launch opens **Home in "not connected" mode**, not the QR screen.
- Every screen works with sample/empty states and a slim banner: "Not connected · Connect a computer".
- Connect entry points: the banner, Settings → Computers, and any action that needs the computer (it opens a sheet explaining why).
- An optional **demo mode** shows a fake computer with sample sessions, so the app can be explored before installing the daemon.
- Pairing sheet options: Scan QR · Paste code · Help (how to run `rc install`), plus a status check.

## 6. Better error pages

One `ErrorState` component: icon, a one-line title, a plain-language cause, one primary action, and "Details" that expands to the technical message plus a copy button. Cases:
- **Computer asleep / unreachable** → "Wake your computer" + Retry; last seen time.
- **Tunnel address changed** → "Pair again" with steps.
- **Wrong code / unauthorized** → "Pair again".
- **CLI not installed / not logged in** → the exact command to run, with copy.
- **Session gone** → "Resume" (if saved) or "Back to sessions".
- **Preview failed to load** → reason (DNS still starting, dev server stopped, 403 cookie) + Retry / Restart dev server.
- **Git errors** (conflict, auth, no remote) → what happened + next step.
- **Offline phone** → "You're offline", queued actions shown.

Toasts are kept only for short confirmations; errors that block a screen use the page.

## 7. Icons and app images

- **One icon set:** a consistent line set (e.g. Lucide or Phosphor "regular", 1.5 px stroke) replacing the mixed drawables (66 today), as vector XML generated from SVGs by a script. No shadows; round caps.
- **App icon:** new adaptive icon:
  - foreground: a simple geometric mark (e.g. a rounded "signal/remote" glyph)
  - background: flat Graphite with the azure accent
  - a monochrome layer for Android 13+ themed icons
  - no shadows or gradients
- **Splash screen:** Android 12 SplashScreen API with the mark on flat Graphite, plus a short scale-in.
- **Store/readme images:** 3–4 flat device frames of Home, Session, Preview, Git.
- **Notification small icon** updated to match.

## More feature ideas

1. **Home-screen widget:** running sessions and "needs you" count; tap to approve.
2. **Quick Settings tile:** connection state plus "keep computer awake" toggle.
3. **Wear OS / lock-screen approvals:** Allow/Deny from the notification without unlocking (opt-in).
4. **Multiple computers:** switch between paired machines; per-machine colour.
5. **Session templates:** saved prompts with project + tool + ask level ("Fix failing tests", "Review my changes").
6. **Scheduled / queued tasks:** run a prompt at a time or after the current one finishes.
7. **Diff review mode:** file-by-file swipe, approve or comment, then "send review" (extends the current flow).
8. **Screenshot → prompt:** share an image from any app into a session.
9. **Share sheet target:** share text or a link from the browser into a new session.
10. **Usage and cost tracking:** tokens and estimated cost per session and per day, with an optional budget alert.
11. **Search everywhere:** palette over sessions, files, commits, terminal output.
12. **Snippets library:** reusable prompts with variables.
13. **Biometric lock** for opening the app or approving risky actions.
14. **Light theme** alongside Graphite; follow the system setting.
15. **Tablet / foldable layout:** list + detail side by side.
16. **Accessibility pass:** TalkBack labels, 48 dp targets, font-scale up to 2×, contrast.
17. **Logs and diagnostics screen:** daemon version, tunnel health, recent errors; "send report" copies a redacted bundle.
18. **Auto-update check** for the daemon, with "update available" on Home.

## Suggested order

1. Onboarding (explore first) + error pages. These are the biggest friction today.
2. Icons + app icon + splash.
3. Motion tokens + haptics + gestures.
4. Dashboard (+ `machineStats`).
5. DevTools upgrades: Network → Console → Terminal → Elements.
6. Extras from the list, picked by you.

Each step gets its own plan with tasks/tests when we start it.

## Open questions

1. Icon family: Lucide (rounder, friendlier) or Phosphor (more weights, a bit more playful)?
2. Demo mode with a fake computer: wanted?
3. Lock-screen approvals: OK security-wise, or always require unlock?
4. Which extras matter most to you? Pick the top 5.
