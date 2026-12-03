# Remote Control — design

Date: 2026-12-04 · Status: draft for approval (builder-checked)

## Intent

A personal Android app that lets the owner do everything they can do with `kiro-cli` on their laptop, from their phone, from anywhere — so they don't have to sit and watch the laptop while an agent works. Start tasks, chat, approve tool calls, watch files change and sub-agents work, resume old sessions, see usage.

It is for one person. It does not need to be production-grade, but it must look and feel good, be light on RAM/storage/battery, and be easy to connect.

Later it should drive other coding CLIs too. The first version (MVP) supports kiro-cli only, but the laptop side is built around a per-CLI adapter from day one.

## Goals

- Full remote control of kiro-cli sessions from an Android phone over any network.
- Approve or deny tool calls from the phone, including straight from a notification.
- See every file change (list + diff), every tool call, and every sub-agent.
- Usage dashboard on the home screen.
- Small, fast native app; small laptop program.
- One-time pairing by QR code; automatic reconnection afterwards.

## Non-goals (for the MVP)

- iPhone support, Play Store distribution, multiple users.
- More than one paired laptop at a time (builder call): pairing a new computer replaces the old one. The protocol keeps a machine id so multi-machine can be added later.
- Any cloud server or hosted component.
- A terminal emulator / mirroring an interactive `kiro-cli` TUI the owner started by hand.
- Editing files by hand on the phone (viewing only).
- CLIs other than kiro (the adapter seam exists; no second adapter ships).

## Anti-goals (would make it a failure even if it works)

- The laptop is reachable from the public internet.
- Scraping terminal text instead of using a structured protocol.
- A heavy app (big framework, large APK, high idle RAM) or noticeable battery drain when nothing is running.
- A cluttered, "AI-looking" interface (see Visual design).

## Constraints and facts found

- Laptop: macOS (Apple Silicon), Node 22.23 installed, `kiro-cli` 3.8.1 installed.
- `kiro-cli acp` speaks the Agent Client Protocol (ACP, JSON-RPC over stdio), protocol version 1. Verified: `initialize` returns `agentInfo` "Kiro CLI Agent 3.8.1". `session/new` currently fails with "Authentication required" — the owner must run `kiro-cli login` (or set `KIRO_API_KEY`) before the daemon can start sessions.
- Pre-login `initialize` reported `loadSession: false`. Whether resuming saved sessions is possible over ACP after login is **unverified** (see Risks).
- `kiro-cli chat --list-sessions --format json --all-cwds` lists saved sessions as JSON.
- Android SDK present at `~/Library/Android/sdk` (platform 34, build-tools 34). `adb` is not on PATH. Only JDK 23 (Homebrew) is installed. Tailscale is not installed yet.
- Phone: Android.

## Approaches considered

1. **Installable web app (PWA) served by the laptop + Tailscale.** Lightest, no build step. Rejected: the owner wants a real app downloaded to the phone, not a page served by the laptop.
2. **Native Android app in Kotlin + Jetpack Compose, laptop daemon in Node, Tailscale for connectivity.** ✅ Chosen. Smallest native app (~5–8 MB), lowest RAM, installs from an `.apk`, no hosting.
3. **React Native / Expo.** Cross-platform but heavier (~30 MB+, more RAM) and iPhone is out of scope. Rejected.
4. **Public tunnel (Cloudflare etc.) instead of Tailscale.** Exposes the laptop publicly and needs our own auth hardening. Rejected (anti-goal).

## Architecture

```
 Android phone                                    Laptop (macOS)
 ┌──────────────────────────────┐                ┌───────────────────────────────────────┐
 │ Remote Control (Kotlin/Compose)│  WebSocket   │ rc daemon (Node 22)                    │
 │  UI · notifications · pairing │◄────────────►│  ws server · auth · event log          │
 │  foreground service (when     │  over         │  session manager                       │
 │  sessions are active)         │  Tailscale    │   └─ adapter: kiro → `kiro-cli acp`    │
 └──────────────────────────────┘                │  git/fs helper · usage collector       │
                                                  └───────────────────────────────────────┘
```

### Connectivity

- Tailscale on both laptop and phone (free personal plan). The daemon listens on the laptop's Tailscale address (100.x.y.z) and on localhost only — never on `0.0.0.0`.
- Pairing: `rc pair` prints a QR code in the terminal containing `{host, port, token, machineName}`. The phone scans it (Settings → Pair a computer, or on first launch). The token is a random 32-byte secret stored on the laptop (`~/.remote-control/config.json`, mode 600) and on the phone (Android encrypted storage). Every WebSocket connection must present it; wrong token → close.
- Tailscale already encrypts traffic end to end, so plain `ws://` inside the tailnet is acceptable.

### Laptop daemon (`rc`)

- Node 22 + TypeScript run directly via Node's built-in type stripping (no build step). Minimal deps: `ws`, the official ACP TypeScript library (`@agentclientprotocol/sdk`, owner's choice), `qrcode-terminal`. Target < 60 MB RAM idle.
- Commands: `rc start` (foreground), `rc install` (register a macOS LaunchAgent so it runs at login and restarts on crash; also offers the one-time sleep setup below), `rc pair`, `rc status`.
- **Keeping the laptop awake (owner decision).** Tasks must keep running when the owner walks away, including if the lid gets closed by mistake. While any session is *working* or *needs you*, the daemon:
  - holds a macOS "stay awake" assertion (`caffeinate -i -s` child process), and
  - turns off lid-close sleep with `pmset -a disablesleep 1`, restoring `disablesleep 0` as soon as no session is active (and on daemon start, in case of a crash).
  `pmset` needs root, so `rc install` asks once to add a sudoers rule allowing only `/usr/bin/pmset -a disablesleep 0|1` without a password. If the owner declines, the daemon still keeps the Mac awake with the lid open and the phone shows "Laptop asleep" when unreachable.
  When nothing is active the Mac sleeps normally.
- **Session lifetime (owner decision + builder calls).** Sessions die if the daemon restarts or crashes; they are marked *ended* and their event logs stay viewable on the phone. A session idle (no prompt running, no pending approval) for **60 minutes** has its kiro process stopped to free memory; it shows as idle and is resumed on the next prompt if kiro supports `session/load`, otherwise it stays ended (accepted by the owner).
- **Session manager:** one child process per session (`kiro-cli acp` with `cwd` = project folder). Owns the ACP connection, translates events to the phone protocol, keeps an append-only event log per session (memory + `~/.remote-control/sessions/<id>.jsonl`) so a reconnecting phone can replay from its last seen sequence number.
- **Adapter interface** (the seam for future CLIs):
  ```ts
  interface CliAdapter {
    id: string; name: string;
    detect(): Promise<{ installed: boolean; version?: string; loggedIn?: boolean }>;
    spawn(opts: { cwd: string; model?: string; agent?: string }): ChildProcess; // speaks ACP on stdio
    listSavedSessions?(): Promise<SavedSession[]>;
  }
  ```
  Kiro adapter = `kiro-cli acp [--model] [--agent]`. A future ACP-speaking CLI is a new adapter of ~30 lines; a non-ACP CLI would need a translating adapter.
- **Approval policy lives in the daemon** (CLI-agnostic). "Ask before" setting per session:
  - *Everything* — forward every ACP `session/request_permission` to the phone.
  - *Risky actions* (default) — auto-allow requests whose ACP tool kind is `read`, `search`, `fetch`, `think`; forward the rest.
  - *Nothing* — auto-allow all.
  "Always allow X in this session" adds a per-session rule.
  If the phone is offline, the request waits (and the phone gets a notification when it reconnects / via the foreground service).
- **Git/fs helper:** for the session's folder, runs `git status --porcelain` and `git diff` (refreshed after each edit tool call finishes) to produce the Changes list and diffs; read-only file tree + file read for the Files tab. Non-git folders fall back to the diffs ACP includes in edit tool calls.
- **Change scope (builder call).** The daemon records which files each session's edit tool calls touched, and snapshots `git status` at session start. The Changes tab shows the whole working tree, but files this session did not touch are marked "not from this session". **Commit** stages and commits only this session's files. **Discard** restores only this session's files, and if a file already had uncommitted changes at session start, the phone warns that those would be lost too and asks again. A second session in the same repo shows a small notice ("another session is working here"); it is not blocked.
- **Usage collector:** see Risks — source to be confirmed during build.

### Phone ↔ daemon protocol

JSON messages over one WebSocket. Every server event carries `{sessionId, seq}`.

- Client → daemon: `hello{token, lastSeq per session}`, `listProjects`, `listSessions`, `newSession{cwd, cli, model, agent, askBefore, prompt}`, `prompt{sessionId, text}`, `cancel{sessionId}`, `permission{sessionId, requestId, optionId}`, `setModel`, `setAgent`, `slashCommand`, `getChanges`, `getDiff{path}`, `listFiles{path}`, `readFile{path}`, `commit{sessionId, message}`, `discard{sessionId, paths}`, `resume{savedSessionId}`, `getUsage`.
- Daemon → client: `session.update` (wraps ACP `session/update` payloads: agent message chunks, tool calls + updates, plans, available commands, mode changes), `permission.request`, `session.state` (working / needs you / done / error / idle), `changes`, `usage`, `machine` (name, CLIs, versions, login state).

Keeping ACP payloads close to verbatim means a second CLI speaking ACP needs no phone changes.

### Android app

- Kotlin, Jetpack Compose (Material 3 as a base, fully re-themed), single activity, Navigation-Compose. Networking: OkHttp WebSocket. JSON: kotlinx.serialization. No Hilt, no Room — a small hand-written repository with in-memory state + DataStore for settings/pairing. minSdk 26, targetSdk 34 (installed platform). Release build with R8 shrinking. Target: APK < 8 MB, < 120 MB RAM in use.
- Connection: connects when the app is open. When any session is working or waiting, a foreground service (with a quiet ongoing notification) keeps the socket alive so approvals/finish events produce notifications. When nothing is active the service stops → no idle battery cost. Reconnect with backoff; replay missed events via `lastSeq`.
- Notifications (no Firebase/Google push — nothing hosted): "Needs approval" with **Deny / Allow / Always allow** actions handled without opening the app; "Task finished"; "Something failed". Each toggleable in Settings.
- Rendering: agent messages as lightweight Markdown (custom minimal renderer — paragraphs, inline code, code blocks, lists, links); diffs with simple per-language keyword highlighting (no heavy highlighting library).

### Screens (approved mockups: `.superpowers/brainstorm/*/content/screens-v2.html`)

Bottom navigation: **Home · Sessions · Settings**.

1. **Home** — machine name + connection dot; "Today" with credits/usage number and a 7-day bar chart; "Needs you" list (amber dot, inline Review); "Running" list (indigo = working, mint = done recently, with +/− line counts); a bottom bar "New task in <last project>…" that starts a session in one step; tapping the folder icon opens the full New session sheet.
2. **Session** (tabs: Chat · Agents · Changes · Files), header with back, title, "project on branch", overflow menu (rename, stop, end session).
   - **Chat:** user messages right-aligned in a subtle raised bubble; agent text plain; each tool call one quiet line with a line icon (read, search, edit with +/−, run, sub-agents) — tap to expand details/output; shimmer only on the currently-running step. Composer: model chip, agent chip, Stop, input with `/` opening the CLI's available slash commands.
   - **Approval:** a dock over the composer with an amber edge: title, the command/tool in a code box, Deny / Allow, and "Always allow <thing> in this session".
   - **Agents:** tree of main agent and sub-agents with status dots, current activity, elapsed time; tap → that agent's own stream.
   - **Changes:** summary (files, +, −); grouped file list with tiny add/remove ratio bars; tapping a file expands its diff in place; long-press a line → "Ask kiro about this" (prefills the composer with file + line). Bottom: Discard (confirm dialog) and Commit changes (message prefilled, editable).
   - **Files:** read-only tree of the project and file viewer.
3. **Sessions** — segmented Active / History; grouped by project; History lists saved kiro sessions with "resume".
4. **New session sheet** — Project (recent folders + browse the laptop's folders), Tool (kiro-cli; others later), Model, Ask before (Everything / Risky actions / Nothing), task text, Start session.
5. **Settings** — Computers (paired machine, latency, Pair a computer → QR scanner), Coding tools (kiro-cli + version + login state; "Add another tool" disabled), Notify me when (approval / finished / failed).
6. **Pairing** — camera QR scan, plus manual address + token entry as a fallback.

## Visual design (approved)

Principles: minimal, quiet, small type, no boxes around everything, one accent used only where it means "live" or "tap here". Avoid: all-caps labels, pill badges, letter-tile icons, gradients as decoration, oversized numbers everywhere.

- **Palette — Midnight Indigo**
  - base `#15171F`, raised `#1C1F29`, sunken `#101219`, hairline `#252935`
  - text `#E4E5EC`, soft `#9095A8`, faint `#5D6275`
  - accent `#7B6BFF`, accent-hi `#A79DFF`, accent wash `rgba(123,107,255,.13)`
  - amber (needs you) `#F0B35E`, mint (done / added) `#56D0A3`, coral (failed / removed) `#EF7A88`, sky (info) `#6FB6F2`
- **Status language everywhere:** small dot — indigo with halo = working, amber with halo = needs you, mint = done, faint = idle, coral = failed.
- **Type:** Instrument Sans (400/500/600) for all UI, bundled as font resources; JetBrains Mono only for code, paths, commands, diffs. Scale ≈ 11 / 11.5 / 12.5 / 13 / 16 / 22 sp. Sentence case everywhere.
- **Layout:** 18 dp side gutter; grouped lists (one raised surface per group, hairline separators); 16 dp group radius, 12 dp control radius; line icons 16 dp at 1.6 stroke.
- **Motion:** only the shimmer on the active step, plus responsive motion (sheet slide-up, diff expand, approval dock rise). Respect system "remove animations".
- Dark only for the MVP.

## Install and setup (what the owner will do)

1. `kiro-cli login` on the laptop.
2. Install Tailscale on the Mac and the Android phone; sign in to the same account on both.
3. In the repo: `cd daemon && npm install && npm link` (gives `rc`), then `rc install` (start at login) and `rc pair`.
4. Install the app: build the APK (`./gradlew assembleRelease`), then either `adb install` over USB, or copy the `.apk` to the phone and tap it (allow "install unknown apps" once).
5. Open the app → scan the QR → done.

Build prerequisites to sort out: a JDK 17 or 21 for Gradle/AGP (only JDK 23 is installed), Android platform-tools on PATH for `adb`, and an Android platform matching the chosen compileSdk.

## Repo layout

```
remote-control/
  daemon/      Node/TS daemon + kiro adapter
  android/     Kotlin/Compose app
  docs/        specs, plans, setup guide
```

## Risks / to verify early in the build

1. **Resume over ACP.** If kiro's ACP agent doesn't support `session/load` after login, History shows saved sessions (from `--list-sessions`) read-only, and "Resume" starts a new ACP session seeded with a summary — or is hidden. Decide after probing.
2. **Usage numbers.** ACP has no standard usage event. Check kiro's ACP metadata/extension notifications and on-disk session data for credits/tokens. Fallback for the dashboard: sessions, tool calls, files changed, active time per day (from the daemon's own logs).
3. **Sub-agents.** ACP has no standard sub-agent concept. Identify how kiro reports them (a tool call kind, a `_meta` field, or extension notifications) and map to the Agents tree. Fallback: show sub-agent launches as tool calls only.
4. **Model / agent switching and slash commands.** Confirm which ACP methods kiro supports (`session/set_mode`, model selection, `available_commands_update`). Unsupported ones are hidden, not faked.
5. **Laptop sleep.** Verify `pmset disablesleep` keeps the Mac and Tailscale reachable with the lid closed on battery; if not, document "keep it on power".
6. **Background reliability on Android.** Some phone makers kill foreground services aggressively; the app should ask to be excluded from battery optimisation when the owner enables notifications.

## Left to the builder

Internal code structure, naming, test approach, exact JSON field names, the Markdown and syntax-highlight implementation details, reconnect/backoff timings, LaunchAgent details, app icon.
