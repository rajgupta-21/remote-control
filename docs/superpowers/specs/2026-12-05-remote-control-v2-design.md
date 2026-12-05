# Remote Control v2 — design

Date: 2026-12-05 · Status: draft for approval · Builds on `2026-12-04-remote-control-design.md` (v1). Anything v1 decided and this doc doesn't change still holds.

Approved prototype: `.superpowers/brainstorm/81124-1796459544/content/prototype-v1.html` (21 clickable screens, palette **Graphite · azure**).

## Intent

v1 works: the owner can drive kiro-cli / Claude Code from an Android phone. v2 turns it into a feature-rich mobile dev cockpit and makes it reachable without Tailscale:

- **Reach it anywhere without installing a VPN app** — a Cloudflare quick tunnel replaces Tailscale.
- **See and debug what the agent builds** — preview the Next.js dev server on the phone with Console and Network tabs, and hand any error, request or element straight to the agent.
- **Do the git work from the phone** — stage, commit, push, pull, branches, history, PRs.
- **Run things on the laptop** — a terminal for dev servers, tests and scripts.
- **Talk instead of type** — voice input everywhere text is entered.
- **Never lose a button under the keyboard** — fix the approval dock (long commands pushed Allow off-screen) and audit every screen for the same class of bug.
- **Run on any computer** — the daemon supports macOS, Linux and Windows, including keep-awake with the lid closed.
- **A full visual redesign** on a new palette.

Still a personal, single-user tool. The owner explicitly relaxed the v1 "keep it light" constraint: more RAM/storage is fine, within reason (targets below).

## Goals

1. Cloudflare quick tunnel connectivity with pairing by QR, and a clear "address changed → scan new code" recovery.
2. Daemon runs on macOS, Linux, Windows: start at login, keep awake while tasks run, lid-close protection on all three.
3. Preview: in-app browser for local dev servers (auto-detected ports) with Console, Network, Server-log tabs, element inspect, screenshot-to-chat, and "Ask <agent>" from any entry.
4. Git tab: status, stage/unstage, commit (agent-written message, amend), push/pull/fetch, stash, branches (list/create/switch), history graph, commit detail, Create PR via `gh`.
5. Terminal tab: real PTY processes on the laptop, package.json script shortcuts, select output → ask agent, extra-keys row.
6. Better Changes/Diff: folder grouping, per-file reviewed state, word-level highlights, unified/split, per-hunk revert and ask, line comments sent as one review.
7. Files: content search, blame, file history, select lines → ask / @-mention.
8. Voice input in every composer (on-device).
9. Composer: attachments (preview screenshot, image, @file, snippets), context-usage ring, queued follow-up while the agent works.
10. Approval dock: capped/expandable command, pinned buttons, queue of multiple pending approvals, "Reply instead", risk hints.
11. Sessions in a new git worktree (opt-in per session).
12. Search everything (command palette): actions, files, sessions.
13. Redesign of every screen on the Graphite · azure design system, with a light theme option.

## Non-goals

- iPhone, Play Store, multiple users, more than one paired computer at a time (unchanged from v1).
- A named Cloudflare tunnel / Cloudflare account / custom domain (owner chose quick tunnel and accepts re-pairing).
- A full VT100 terminal (vim, htop, tmux). Line-oriented output with colours, `\r` progress bars and prompts is enough.
- Previewing non-HTTP apps (mobile simulators, desktop apps).
- Editing files by hand on the phone (still view-only; the agent edits).
- Bundled speech models (Whisper etc.).

## Anti-goals

- **The laptop or a dev server is usable by anyone who finds the tunnel URL.** The URL is public, so auth must be airtight (see Security).
- **Any action button hidden behind the keyboard or pushed off-screen.**
- Scraping terminal text to drive agents (agents stay on ACP; the terminal is a separate, user-facing feature).
- Cluttered, "AI-looking" UI: big cards, pill badges, all-caps labels, gradients as decoration (see the owner's taste notes in v1 Visual design — still binding).
- Breaking the agent's session by sneaking extra prompts into it (e.g. for commit messages).

## Constraints and facts

- Daemon: Node ≥ 22.18 with built-in TS type stripping (no build step), deps kept small. Existing modules: `acp`, `sessions`, `server`, `git`, `files`, `usage`, `awake`, `launchd`, `eventlog`, `policy`, adapters `kiro`, `claude`.
- `cloudflared` is **not installed** on the owner's Mac. Quick tunnels: `cloudflared tunnel --url http://127.0.0.1:<port>` prints a random `https://<words>.trycloudflare.com` URL; no account; WebSockets supported; ~200 in-flight request cap; no uptime guarantee; Cloudflare drops idle WebSockets after ~100 s.
- Android: compileSdk/targetSdk 35, minSdk 26, Compose + Material3 base, OkHttp, kotlinx.serialization, DataStore, CameraX + ZXing. `windowSoftInputMode=adjustResize` + edge-to-edge are already set.
- Root cause of the approval bug (verified): `ApprovalDock` renders `req.detail` in an unbounded `Text`; a long command grows the dock past the screen and Deny/Allow fall off.
- **Owner's machines:** a Mac (current), and a Windows laptop with WSL + Ubuntu. No servers — every machine is a laptop with a lid. The owner **may not have admin rights**, so every feature must work unprivileged; admin-only steps are optional extras that are offered, never required.
- Next.js 15 dev server blocks some dev resources from origins other than localhost unless `allowedDevOrigins` is set — the preview proxy must present itself as `localhost:<port>` to the dev server.

## Approaches (decided with the owner)

**Connectivity**
1. Tailscale (v1). Rejected by owner: wants no VPN app.
2. Cloudflare **named** tunnel — stable URL, needs Cloudflare account + domain. Rejected: owner prefers no setup.
3. ✅ Cloudflare **quick** tunnel — no account; URL changes when `cloudflared` restarts; owner accepts re-pairing. Mitigation: `cloudflared` runs as its own long-lived process so daemon restarts don't change the URL; only a reboot (or cloudflared crash) does.

**Preview transport**
1. ✅ (owner pick) **Dedicated preview proxy + its own quick tunnel.** Daemon runs a reverse proxy in front of the dev port, protected by a secret cookie, exposed through a second `cloudflared` process (~30 MB) that runs only while Preview is open. Next.js works unmodified (root paths, HMR WebSocket, API routes); the proxy sees every request so Network gets full bodies.
2. Proxy under a sub-path of the main tunnel (`/preview/3000/`). Rejected: Next.js assumes root paths; needs fragile HTML/JS rewriting; breaks HMR.

**Terminal**
1. ✅ (owner pick) **Real PTY** via a prebuilt `node-pty` build (no compiler needed on Windows/Linux/macOS). Colours, `\r` progress, Ctrl-C and y/n prompts work.
2. Plain pipes. Rejected: many tools disable colour/prompts without a TTY; feels broken.

**My calls (owner didn't object):** voice = Android `SpeechRecognizer` (on-device preferred); Android keeps the existing net/state layers and rebuilds all screens on a new design system; per-OS service and keep-awake modules (below).

## Architecture

```
 Android app                                   Computer (macOS / Linux / Windows)
 ┌──────────────────────────┐   wss (main)    ┌─────────────────────────────────────────────┐
 │ UI · notifications       │◄── Cloudflare ──┤ cloudflared #1 ──► rc daemon :7420 (127.0.0.1)│
 │ WebView (Preview)        │   quick tunnel  │   sessions/ACP · git · files · terminals     │
 │   console/inspect hooks  │                 │   tunnel mgr · platform (service, awake)     │
 │                          │   https/wss     │   preview proxy :74xx (127.0.0.1) ─► :3000   │
 │                          │◄── Cloudflare ──┤ cloudflared #2 (per previewed dev port)  │
 └──────────────────────────┘                 └─────────────────────────────────────────────┘
```

### Daemon changes

**Listening.** The daemon listens on `127.0.0.1` only. Tailscale code (`net.ts`, `TAILSCALE_RETRY_MS`, restart-when-Tailscale-appears logic) is removed.

**Tunnel manager (`tunnel.ts`).**
- Locates `cloudflared` on PATH, else in `~/.remote-control/bin/`. `rc install` offers to download the official release binary for the OS/arch from Cloudflare's GitHub releases into that folder (or prints the brew / winget / apt command if the owner declines).
- Starts `cloudflared tunnel --url http://127.0.0.1:<port> --no-autoupdate` **detached** (its own process group, survives daemon restarts), parses the `trycloudflare.com` URL from its output, and writes `~/.remote-control/tunnel.json` `{pid, url, port, startedAt}`.
- On daemon start: if `tunnel.json`'s pid is alive and the URL answers `GET /healthz` through the tunnel, reuse it; otherwise start a new one (URL changes → phone must re-pair).
- Health check every 60 s through the public URL; if dead, restart `cloudflared` and log the new URL (and show it in `rc status`).
- `rc pair` prints the QR for the current URL. `rc status` shows URL, health, and keep-awake state.

**Pairing payload v2** (QR JSON): `{v:2, url:"wss://<host>.trycloudflare.com/v1", token, name, id}`. Phones paired with v1 payloads must re-pair (single user; acceptable). Protocol version bumps to 2.

**Security (public URL).**
- Token: 32 random bytes (unchanged), stored 0600 (Windows: `icacls` to the current user, best effort).
- Every WebSocket must send `hello` with the token within 5 s or is closed. Failed hellos are rate-limited per client IP (`CF-Connecting-IP`): after 5 failures in 10 min that IP is refused for 1 h; after 50 failures total in an hour, the daemon logs loudly and `rc status` warns.
- HTTP endpoints other than `/v1` (WebSocket) and `/healthz` return 404. `/healthz` returns only `ok` (no machine info).
- Token comparison is constant-time.
- Preview proxy auth: see Preview.

**Platform layer (`platform/`)** replaces `launchd.ts` and the mac-only parts of `awake.ts`:

| | Start at login | Keep awake while active | Lid-close protection |
|---|---|---|---|
| macOS | LaunchAgent (as v1) | `caffeinate -i -s -w <pid>` | `pmset -a disablesleep 1/0` via the v1 sudoers rule |
| Linux | `systemd --user` unit (`~/.config/systemd/user/remote-control.service`, `loginctl enable-linger` offered) | `systemd-inhibit --what=idle:sleep --mode=block` child | add `handle-lid-switch` to the same inhibitor; if polkit refuses, fall back to sleep-only and report `lidProtected:false` |
| Windows | `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` entry (no admin needed; Task Scheduler ONLOGON needs admin) | long-lived PowerShell child calling `SetThreadExecutionState(ES_CONTINUOUS\|ES_SYSTEM_REQUIRED)` | `powercfg /setacvalueindex` + `/setdcvalueindex SCHEME_CURRENT SUB_BUTTONS LIDACTION 0`, `powercfg /setactive SCHEME_CURRENT`; original values saved to `~/.remote-control/lid.json` and restored when idle and on start (crash recovery) |

**No admin rights (owner constraint).** Start-at-login and keep-awake (without lid) never need admin on any OS. Lid-close protection is best effort: macOS needs the one-time sudoers rule (skipped without admin → "keep the lid open"); Windows `powercfg` is tried unelevated and, if refused or locked by policy, reported off; Linux depends on polkit. The phone always shows the true state.

**WSL mode (owner: projects, kiro-cli and claude live inside WSL Ubuntu on the Windows laptop).** The daemon runs **inside WSL** as the Linux build; git, files, terminals, port detection and both `cloudflared` processes all run in Ubuntu. Detected via `WSL_DISTRO_NAME` / `/proc/sys/fs/binfmt_misc/WSLInterop`. What differs from plain Linux is everything that touches Windows itself, done through WSL interop (`powershell.exe`, `reg.exe`, `powercfg.exe` callable from Ubuntu, no admin):
- **Start at login:** `rc install` adds an `HKCU\…\Run` entry that launches, hidden, `wsl.exe -d <distro> --exec <rc path> supervise`. That long-lived `wsl.exe` keeps the distro running (WSL shuts a distro down shortly after its last `wsl.exe` client exits, even with background processes) and its `rc supervise` process starts and restarts the daemon and `cloudflared #1`. systemd inside WSL is not required.
- **Keep awake:** the daemon spawns a `powershell.exe` helper that calls `SetThreadExecutionState(ES_CONTINUOUS|ES_SYSTEM_REQUIRED)` and exits when its stdin closes (so it dies with the daemon). `systemd-inhibit` is not used in WSL (it would only affect the VM).
- **Lid:** `powercfg.exe` LIDACTION change as in the Windows row, unelevated, best effort, with the same save/restore.
- `Machine` reports `os: "wsl"` and the Windows host name; `rc status` shows both the distro and Windows-side state.
- Native Windows (no WSL) support stays in the platform table but is lower priority and tested only by unit tests unless the owner later uses it.

**cloudflared as its own service.** So a daemon crash, update or restart never changes the tunnel address, `cloudflared #1` runs as a second user-level service next to the daemon (second LaunchAgent / second `systemd --user` unit / second `HKCU\…\Run` entry with a small supervisor), installed and removed by `rc install` / `rc uninstall`. The daemon reads the current URL from `cloudflared`'s metrics endpoint (`--metrics 127.0.0.1:<port>`, `/quicktunnel`) instead of owning the process. Only a reboot or a `cloudflared` crash changes the address. (My call, after the builder check.)

`Machine.awake` becomes `{holding, lidProtected, method: "pmset"|"systemd-inhibit"|"powercfg"|null}`; the phone shows "lid-close protected" or "keep the lid open".

Windows process notes: CLIs installed via npm are `.cmd` shims — adapters resolve the real executable (or spawn via `cmd /c`) and paths use `path.win32` rules; `sudo` steps are skipped.

**WebSocket keepalive.** Daemon pings every 25 s; the app's OkHttp ping interval is ≤ 25 s (Cloudflare idles out at ~100 s).

**Git (`git.ts`, extended).** All git runs with `GIT_TERMINAL_PROMPT=0` (no hanging credential prompts; auth failures come back as a readable error). New requests (full list in Protocol): repo status with branch/upstream/ahead/behind, stage/unstage, commit (amend, optional paths), push (sets upstream if missing), pull (`--ff-only` by default; non-ff → error the phone explains), fetch, stash list/push/pop/drop, branches list/create/switch (switch refused with a clear error if the tree is dirty and would conflict), log with parent hashes for the graph (paged, 50 per page), show commit (files + diff), revert commit, cherry-pick, revert hunk, blame, file history, and Create PR (`gh pr create --fill` if `gh` is installed and authed; otherwise the request returns `unsupported` and the phone shows the compare URL to open in a browser).
- v1's session-scoped commit/discard stays and powers the Changes tab's "Commit N files"; the Git tab works on the whole repo.
- **Commit message suggestion** must not touch the live agent session (anti-goal). The daemon runs a one-shot, non-interactive call of the session's CLI (`claude -p` / kiro's non-interactive chat mode) with the staged diff (capped 64 KB) and a fixed instruction, 30 s timeout. If the CLI can't do one-shot, the button is hidden.

**Terminals (`terminals.ts`).** Uses a prebuilt `node-pty` package. A terminal belongs to a project folder (and optionally a session), survives phone disconnects, and is killed on `term.kill`, daemon shutdown, or after 24 h with no output and no viewer. Output goes into a ring buffer (256 KB per terminal) with a byte offset so a reconnecting phone replays from where it left off. Max 8 terminals. `listScripts` reads `package.json` scripts (and detects the package manager from the lockfile).

**Dev-server detection (`ports.ts`).** Every 10 s while a phone is connected: list listening TCP ports on loopback/any (macOS `lsof -nP -iTCP -sTCP:LISTEN`, Linux `ss -ltnpH`, Windows `Get-NetTCPConnection -State Listen` + `Get-Process`), map to process + cwd where the OS allows, keep those whose cwd is inside a known project or that answer HTTP, and guess the framework from `package.json` (next, vite, …). Ports started from our own terminals are always listed. Exposed as `machine.devServers` and on Home ("Running on your laptop").

**Preview proxy (`preview.ts`).**
- `previewOpen{port}` starts (or reuses) an HTTP proxy on a free loopback port that forwards to `127.0.0.1:<port>`, rewriting `Host` and `Origin` to `localhost:<port>` so Next.js treats it as local; WebSocket upgrades (HMR) are proxied too. Then starts `cloudflared #2` for that proxy and returns `{url, cookie}`.
- Auth: the proxy requires cookie `rc_preview=<random 32 bytes>` on every request (and WebSocket upgrade); otherwise 403. The app sets this cookie in the WebView's `CookieManager` for the preview host before loading. The cookie value rotates on every `previewOpen`.
- Network capture: for every request the proxy records method, URL, status, request/response headers, timings (start, TTFB, end), sizes, and bodies capped at 64 KB (text types only; binary → size only). Records stream to the phone as `preview` events and are kept in a 500-entry ring buffer per preview.
- Server tab: if the dev server was started in one of our terminals, that terminal's output; otherwise "Started outside Remote Control — output not available".
- **Logins in previewed apps (my default, owner didn't object):** the preview tunnel for a given dev port stays up for the daemon's lifetime (stable address → cookies and localStorage survive reopening Preview), and the proxy rewrites `Location` headers and `Set-Cookie` `Domain` attributes from `localhost:<port>` to the preview host, so cookie-based logins and redirects work. Third-party OAuth (Google/GitHub sign-in) is a known limitation: providers only call back to registered URLs.
- `previewClose` only detaches the viewer; the proxy and `cloudflared #2` for that port stop when the dev server stops listening or the daemon stops.
- Replay: `previewReplay{requestId}` re-sends the captured request through the proxy (with the captured cookies of the original request) and records it as a new entry.

**Attachments in prompts.** `prompt` and `newSession` gain `attachments: Attachment[]` (`{kind:"image", mime, dataB64}` ≤ 5 MB each, or `{kind:"file", path}` relative to cwd). If the agent's ACP `promptCapabilities.image` is true, images go as ACP image content blocks; otherwise the daemon saves them to `<cwd>/.remote-control/attachments/<id>.png` (git-ignored via `.git/info/exclude`) and adds the path to the prompt text. `file` attachments become ACP resource links.

**Approval queue.** `SessionSummary.pendingPermission` becomes `pending: PermissionRequest[]` (sub-agents can ask concurrently). "Reply instead" = answer with the reject option, then send the typed text as the next prompt.

**Worktrees.** `newSession{worktree:true}` creates `git worktree add <repo-parent>/.rc-worktrees/<repo>-<slug> -b rc/<slug>` and runs the session there. Sessions list shows a Worktrees segment. Ending such a session asks the phone: keep branch / merge into the base branch / delete worktree and branch.

**Search.** `searchFiles{query}` — fuzzy path match over a cached file list (respects `.gitignore`); `grep{query, regex?, caseSensitive?}` — `rg --json` if installed, else a Node fallback capped at 200 matches / 5 s. Session search is client-side over titles + prompts already on the phone, plus `searchSessions{query}` over event logs on the daemon.

### Protocol v2 (additions; `docs/protocol.md` is updated first, as in v1)

Requests: `gitStatus`, `gitStage{paths}`, `gitUnstage{paths}`, `gitCommit{message, amend?, paths?}`, `gitPush`, `gitPull`, `gitFetch`, `gitStash{action, ref?, message?}`, `gitBranches`, `gitBranchCreate{name, from?}`, `gitSwitch{name}`, `gitLog{cursor?}`, `gitShow{sha}`, `gitRevertCommit{sha}`, `gitCherryPick{sha}`, `revertHunk{sessionId, path, hunk, hunkHash}`, `gitBlame{path}`, `gitFileLog{path}`, `gitCreatePr{title?, body?}`, `suggestCommitMessage`, `listScripts`, `termOpen{cwd, sessionId?, cmd?, cols, rows}`, `termInput{termId, data}`, `termResize{termId, cols, rows}`, `termKill{termId}`, `termList`, `termReplay{termId, fromOffset}`, `previewOpen{port}`, `previewClose{previewId}`, `previewReplay{previewId, requestId}`, `previewNetDetail{previewId, requestId}`, `searchFiles`, `grep`, `searchSessions`. All git/file requests take `sessionId` or `cwd` (scoped to known projects; path-escape rules from v1 apply).

Events: `term` (`termId, offset, data`), `term_exit`, `preview_net` (summary row), `machine` gains `devServers`, `awake.method`, `tunnel {url}`. Session events unchanged except `pending` list in summaries.

Large payloads (diff, file, net bodies) keep v1's caps; `WS_MAX_PAYLOAD` rises to 8 MB for image attachments.

### Android app

**Kept:** `RcClient` (OkHttp WS, backoff), `Store`/`Reducer`/state model, pairing scanner, `LiveService`/notifications, markdown and diff parsers — extended for v2 messages.

**Rebuilt:** every screen and component on a new design system (`ui/theme` tokens + components) matching the prototype.

**New deps:** `androidx.webkit` (document-start scripts, `WebMessageListener`). Nothing else heavy; terminal rendering, ANSI parsing, word-diff and highlighting are hand-written.

**Navigation.** Bottom nav Home · Sessions · Settings. Session tabs (scrollable strip): Chat · Changes · Git · Preview · Terminal · Files · Agents. Overlays: command palette, new-session sheet, pickers. Preview has a full-screen mode.

**Preview (WebView).**
- Loads the preview URL after setting the auth cookie. A document-start script (via `WebViewCompat.addDocumentStartJavaScript`) wraps `console.*`, `window.onerror`, `unhandledrejection` and posts `{level, args, stack, source, line}` through a `WebMessageListener`; `onConsoleMessage` is a fallback. Console keeps 1,000 entries.
- Inspect mode: injected script highlights the tapped element and returns a CSS selector, size, a trimmed `outerHTML` (2 KB) and key computed styles; "Ask about this" attaches that plus a screenshot.
- Screenshot: render the WebView to a bitmap (PNG, scaled to ≤ 1440 px wide) → composer attachment.
- Device widths: phone (native), tablet (768), desktop (1280) via viewport scaling.
- "Ask <agent>" from console/network/inspect: switch to Chat with a prefilled, editable message containing the relevant data (message + stack + file:line; or method/URL/status/request/response; or selector/HTML) and attachments.

**Terminal view.** Monospace text view fed by an ANSI subset parser: SGR colours/bold, `\r`, `\b`, erase-line (`ESC[K`), cursor-up for progress redraws; other sequences ignored. Input line + extra-keys row (Esc, Tab, Ctrl modifier, ⌃C, arrows, `|`, `~`). Long-press selection → Ask / Copy / Open file (file:line patterns are detected and linked).

**Diff.** Word-level highlight computed on the phone: pair removed/added lines within a hunk in order, token-level LCS, highlight differing tokens. Split view shows side-by-side when width ≥ 600 dp (landscape/tablets) and is offered as a toggle otherwise. Reviewed state per file is local to the phone (per session). Line comments are collected and sent as one prompt ("Review comments: …").

**Voice.** `SpeechRecognizer` with `EXTRA_PREFER_OFFLINE`, partial results streamed into the text field, language from Settings (default device locale). `RECORD_AUDIO` requested on first use. Tap ✓ = insert for editing; long-press mic = speak and send. If no recognizer is available the mic is hidden.

**Keyboard and insets rules (fixing the bug class, applied everywhere).**
- Every screen root: `imePadding()` + system-bar padding once, at the root.
- Layout pattern: header (fixed) / content (`weight(1f)`, scrollable) / bottom bar (fixed, never inside the scroll). Bottom bars and docks are never taller than 45 % of the available height; any variable-length content inside them (commands, messages) is capped and scrolls internally.
- Approval dock: command box capped at ~4 lines (2 lines while the keyboard is open), tap to expand to ≤ 200 dp with internal scrolling; Deny/Allow always rendered. With the keyboard open, a "tell it what to do instead" field replaces the secondary links.
- Sheets: content scrolls, primary button pinned above the keyboard.
- Verified on a small phone (360×640 dp) at font scale 1.3 for every screen with an input.

**Design system (approved).**
- Palette Graphite · azure (default): base `#0E0F12`, raised `#17191E`, raised-2 `#1F2228`, sunken `#0A0B0D`, hairline `#25282F`; text `#ECEDF0`, soft `#9A9DA8`, faint `#5E626D`; accent `#5B8CFF`, accent-hi `#8FB0FF`, accent wash `rgba(91,140,255,.14)`; amber `#F2B45A` (needs you), mint `#4FD08F` (done/added), coral `#F07272` (failed/removed), sky `#6FC3E8` (info). Syntax: keyword `#C792EA`, string `#A5D6A7`, function `#82AAFF`, number `#F78C6C`, type `#FFCB6B`, comment = faint italic.
- Themes in Settings: Graphite (default), Paper (light; values in the prototype), System (Graphite/Paper by system setting). Midnight from v1 is dropped.
- Type: Instrument Sans (UI), JetBrains Mono (code); sizes and principles as v1 (small type, sentence case, grouped lists, dots for status, one accent for live/tappable). Text size and code size settings.
- Motion: shimmer on the running step, pulse on live dots, sheet/dock/drawer slides; respects "remove animations".

**Settings additions.** Tunnel URL + latency + "Scan a new pairing code"; keep-awake state with OS method; notification for preview errors (off by default); theme, text size, code size, haptics; voice language and on-device-only.

**Reconnect UX.** If the tunnel host fails DNS or Cloudflare returns 530/1033 (tunnel gone) for > 30 s, the app shows the "Can't reach — address changed" screen with "Scan new code" and "Try again", instead of retrying silently forever.

### Targets

- Daemon idle < 120 MB RSS (excl. `cloudflared` and agents). APK < 15 MB. App < 250 MB RAM with Preview open, < 150 MB otherwise.
- Phone-side work remains off the main thread for diff/ANSI parsing of large payloads.

## Delivery order (each phase ends with something usable)

1. **Connectivity + cross-platform daemon:** tunnel manager, pairing v2, security hardening, platform layer (service + awake + lid) for macOS and WSL first, then plain Linux and native Windows, Tailscale removal, `rc` command updates, setup doc rewrite.
2. **Design system + core redesign:** tokens/components, Home, Sessions, Session shell with tab strip, Chat + composer (attachments, context ring, queueing), approval dock fix and queue, Settings, Reconnect, insets audit.
3. **Changes / Diff / Files:** word diff, split view, reviewed state, hunk revert, comments, search, blame, file history, file viewer.
4. **Git tab:** status, staging, commit (+ suggestion), push/pull/fetch, stash, branches, history graph, commit detail, Create PR.
5. **Terminal + dev-server detection.**
6. **Preview + DevTools:** proxy, second tunnel, WebView hooks, console, network, server tab, inspect, screenshot, replay.
7. **Voice, command palette, worktree sessions, notification additions.**

## Risks / verify early

1. **Quick tunnel reliability** (no SLA; Cloudflare may rate-limit). If it proves flaky, the fallback is a named tunnel (needs account) — the tunnel manager is the only module that changes.
2. **Linux lid inhibit** may be refused by polkit on some distros → report `lidProtected:false` rather than pretend.
3. **Windows `powercfg` without admin** — verify it works unelevated on the owner's Windows laptop (it may be locked by policy); if not, lid protection is reported off (no elevation — owner may lack admin).
4. **`node-pty` prebuilt availability** for the owner's Node version on all three OSes; if missing, fall back to pipes with `FORCE_COLOR=1` and mark the terminal "basic".
5. **Dev-server Host/Origin checks** in frameworks other than Next.js (Vite `server.allowedHosts`) — Host rewriting should cover it; verify with Next 15 and Vite.
6. **Kiro one-shot mode** for commit messages — confirm the flag exists; otherwise hide "Write with kiro" for kiro sessions.
7. **Modern Standby laptops** (common on Windows) may sleep on lid close regardless of `SetThreadExecutionState`; only the LIDACTION setting prevents it. If that's policy-locked, the phone says "keep the lid open".
8. **Process→cwd mapping** for port detection on Windows is limited; fall back to "answers HTTP + known framework" heuristics.

## Left to the builder

Internal module structure and naming, exact JSON field names beyond those above, ring-buffer sizes not stated, the injected-script code, ANSI parser details, word-diff tokenizer, exact timeouts/backoff, test approach (keep `node --test` for the daemon and JVM unit tests for the app), Linux/Windows install file formats, icon additions.
