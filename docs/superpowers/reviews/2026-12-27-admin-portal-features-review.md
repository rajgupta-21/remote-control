# Admin portal: features review (what to add to a "too thin" design)

Date: 2026-12-27 · Scope: point 3 of the user's feedback ("add more features"), checked against the real daemon code.
Inputs read: `docs/protocol.md`, `docs/setup.md`, `docs/superpowers/specs/2026-12-27-admin-portal-design.md` (v2), `daemon/src/*`, `daemon/bin/rc.ts`, the six `b-*` design screens in `.rc/artifacts`, and `~/.remote-control` (file names and one log pattern count only; no token read). Nothing was changed, started or contacted.

## 0. How to read this

- **Source column**: the file and function that already holds the data. I opened each one. `NEW` means the daemon does not keep that state today and it must be added. `UNVERIFIED` means I could not confirm it from the code.
- **R / A**: R = read-only, A = action (changes something).
- **Risk**: what could go wrong if the feature is built carelessly. **low** = shows harmless facts. **med** = shows text that came from an agent, a log or a file, or changes a reversible setting. **high** = could expose the pairing token, or lets a web page cause code to run or an agent to be approved.
- **Effort**: S = under half a day, M = one to two days, L = several days (includes tests).
- **Tier**: 1 = ship first, 2 = next, 3 = later. Tiers here are my recommendation for the *redesign*, so they differ from the spec in a few places (called out in section 2).
- The portal stays an **observer** for dangerous system actions (spec "Non-goals"). Every action row below says which guard it needs (confirm step, or none).

### Facts discovered while reading that shape the features

1. **The data is richer than the current design uses.** `SessionManager.list()` (`sessions.ts:196`) already returns, per session: state (`working`, `needs_you`, ...), pending approvals (`pending[]` with tool title and command), agent questions, queued prompts, context-window fill (`context.pct`), a usage-limit wait (`limit.resetsAt`), lines added/removed, branch, worktree, and the schedule that started it. None of this is on the current five screens. This is the biggest gap.
2. **A permission answer from the portal would be logged as `by: "phone"`.** `SessionManager.answer()` (`sessions.ts:515`) hard-codes it. Any portal approval needs a `by` argument (NEW), or the audit trail lies.
3. **`TunnelWatch.refresh()` has a side effect.** `tunnel.ts:141` counts failures and, after 3, kills cloudflared (which changes the public address). A "Test now" button must **not** call `refresh()`. It needs its own read-only probe (fetch `<url>/healthz` plus DNS).
4. **`Scheduler.list()` returns the webhook secret.** `view()` (`schedules.ts:365`) spreads the whole `Schedule`, and `rule.secret` is part of it. The portal must strip it, and a test must prove it.
5. **`PreviewManager.list()` returns the preview cookie** (`preview.ts:267`, field `cookie`), and `BoardShares.create()` returns a share `token`. Neither may reach the portal page.
6. **Nobody records history.** There is no stored tunnel history (20 "Cloudflare deleted this tunnel" lines in `daemon.log`, the address changed on 12-07, 12-09 and today), no phone history, no resource history, no approvals timestamp (`PermissionRequest` has no time field, `types/protocol.ts:12`). Every "history" feature therefore needs a small NEW store. One shared always-on sampler (section 5, `timeline`) covers four of them.
7. **The phone sends no device name.** The `hello` message has only `token`, `protocol`, `lastSeq` (`protocol.md:17`). The portal can show a phone only by IP and times. Naming phones needs a protocol change, which the spec rules out.
8. **CPU, memory and uptime come from the Linux side.** `StatsSampler` uses `os.cpus()`, `os.freemem()`, `os.uptime()` (`stats.ts`). On WSL2 these almost certainly describe the WSL virtual machine, not Windows (UNVERIFIED; check once on the real laptop). The portal should label them "WSL". Battery works here: `/sys/class/power_supply/BAT1` exists on this machine.
9. **Already built from the spec** (visible in `git status`): `AuthGuard.snapshot()`, `admin/guard.ts`, `requestpath.ts`, admin constants. Features that only need these are cheap.
10. **Windows interop exists**: `/mnt/c/Windows/System32/WindowsPowerShell/v1.0/powershell.exe` is present, so the sleep/wake timeline is feasible on this laptop.

---

## 1. Feature catalogue (94 features)

### 1.1 Health

| ID | Feature | Pain it removes | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| H1 | **Global health strip** (always visible, top of every screen) | You open the portal and cannot tell in one glance if the phone can reach the computer. | Chips: tunnel (up/down/changing), phones connected, keep-awake, battery, approvals waiting, security alarm, portal session time left, "live" or "reconnecting" for the stream. Each chip links to its screen. | `snapshot.ts` NEW, built from `deps.tunnel()`, `awake.status()`, `StatsSampler`, `AuthGuard.snapshot()` (exists), `sessions.list()` (pending count), `ClientRegistry` NEW (phones) | R | low | M | 1 |
| H2 | **Plain-words problem cards** | "Tunnel not reachable" means nothing; the cause is "Wi-Fi off" or "address changed". | One card per problem with cause, effect, fix. Decided by rules over the snapshot. | `awake.status().reason/detail` (`LidReason`), `TunnelStatus`, `MachineStats` | R | low | M | 1 |
| H3 | **Attention queue** | Many small things need you (approval waiting, limit hit, failed schedule, update, low battery). They are in different places. | One ordered list "needs you now", each row with an age and a button to the screen. | derived from H1 inputs, A1, U2, K3, M1 | R | low | S | 1 |
| H4 | **Reachability and uptime strip, 24 h** | "Was the computer reachable last night?" and "when did rc stop?" cannot be answered today. | 288 cells of 5 minutes: green = tunnel healthy, amber = up but unreachable, red = tunnel down, grey = rc not running (asleep, off, crashed). Hover shows the time. | NEW `timeline` (section 5.1): one 60 s sample of `deps.tunnel()` | R | low | M | 2 |
| H5 | **CPU, memory, battery sparklines** | Slow laptop or battery drain during an agent run; no history. | Three 24 h sparklines (and a 10-minute live one while the page is open). | NEW `timeline` samples; `StatsSampler` (own instance, spec rule) | R | low | S (after H4) | 2 |
| H6 | **"What changed since you last looked"** | After lunch you do not know if the address changed or the phone dropped. | A card on the dashboard: events since your last visit (tunnel address changed, phone connected or lost, rc paused, schedule failed, approval answered). The last-visit time is kept in the browser (`localStorage`, one number). | NEW `journal` ring (section 5.2) fed by `AdminBus` | R | low | M | 1 |
| H7 | **Agent CLI logins** | App says "Not logged in, run kiro-cli login" and you do not know which CLI. | Per CLI (kiro, claude): installed, version, logged in, with the fix command to copy. | `Machine.clis` from `detectClis()` (`server.ts:137`, cached 60 s, `CliInfo`) | R | low | S | 1 |
| H8 | **Daemon facts card** | Support questions: which version, which commit, how long up, which ports. | rc version and git commit, Node version, OS kind (wsl), daemon uptime, main port, admin port, "starts at login: yes (run-key)". | `daemonVersion()` (`version.ts`), `process.version`, NEW start-time const, `plat.service().installed()` (`platform/service.ts`) | R | low | S | 1 |
| H9 | **Disk and log size** | `daemon.log` is 6.3 MB and never rotates; session logs grow without bound. | Sizes of `daemon.log`, `tunnel.log`, `sessions/` (79 files today), `worktrees/`, `cache/`. Warns above a limit. | NEW small `fs.stat` walk (bounded, cached 5 min); folder from `rcHome()` | R | low | S | 2 |

### 1.2 Connectivity

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| C1 | **Tunnel address history** | Address changes with no record; phones silently go stale. | Newest-first list: host, first seen, last seen, replaced/current, ever healthy. | NEW `connhistory.ts` (spec), fed by `TunnelWatch.onChange` | R | low | M | 1 |
| C2 | **"Why can't my phone connect?" wizard** | 2026-12-27 incident needed manual Event Log digging. | The 9 ordered checks of the spec, stops at the first real fault. | `diagnose.ts` NEW over snapshot, `waitForDns` + `publicResolve` (`preview.ts:240`, exist) | R | low | L | 1 |
| C3 | **Probe now** | After fixing Wi-Fi you want proof without waiting 60 s. | Button runs a read-only probe: fetch `<url>/healthz`, DNS lookup, round-trip time. Rate limit one per 10 s. Does **not** call `TunnelWatch.refresh()` (fact 3). | NEW probe using `get()` logic from `tunnel.ts:136` and `waitForDns` | A (read-only effect) | low | S | 1 |
| C4 | **Tunnel restart counter and reason** | You see "address changed" but not whether Cloudflare deleted it or health checks failed. | Counts and last time of: "Cloudflare deleted this tunnel" (`tunnel.ts:103`) and "unreachable 3 times, restarting" (`tunnel.ts:160`). | NEW callback `onRestart(reason)` in `runTunnel`/`TunnelWatch` (today only `console.error`). Never parse the log (spec rule). | R | low | S | 2 |
| C5 | **Copy address buttons** | You need the public host or `wss://` URL for a bug report or a second phone. | Copy host, copy `wss://…/v1`. These are not secret. | `TunnelStatus.url`, `wsUrl()` (`tunnel.ts:28`) | R | low | S | 1 |
| C6 | **Round-trip latency chip** | "Is the phone slow because of the tunnel?" | Last probe time in ms, small history. | C3 probe, NEW samples in `timeline` | R | low | S | 3 |

### 1.3 Phones / devices

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| P1 | **Connected phones table** | "Is my phone connected right now?" | IP (coarse, e.g. `49.36.x.x`), connected since, last seen, via tunnel or local. | NEW `ClientRegistry` (spec; `onConnection` gets `ip` but does not keep it) | R | low | M | 1 |
| P2 | **Connect / disconnect history** | Phone dropped after sleep; when did it come back? | Last 50 connects and disconnects with time, duration, close code (4401 unauthorized, normal, timeout). | NEW ring in `ClientRegistry`; close codes from `server.ts` constants | R | low | S | 2 |
| P3 | **Stale phone warning** | Phone paired to an old address never reconnects. | "Last phone used `workflow-…`, current is `solid-…`". | NEW `connhistory.recordPhone` (spec) | R | low | S | 1 |
| P4 | **Phones keeping the lid protected** | Why does lid protection pause after I leave? | Explains: protection pauses `lidTimeoutMin` minutes after the last phone goes and nothing runs. Shows current phone count and the setting. | `Awake.setClients`, `Config.lidTimeoutMin`, `awake.status().reason === 'timed_out'` | R | low | S | 1 |

### 1.4 Pairing

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| G1 | **Pair with live QR** | A QR for a dead address wastes time. | QR drawn from a matrix; replaces itself when the address changes; "address changed" notice. | `pairPayload()` (`pair.ts`), NEW `qr.ts` (spec) | R | **high** (token) | L | 1 |
| G2 | **QR auto-hide with countdown** | Token left on screen in a shared room. | Hides after 60 s, "Hide now", "Show again". Never in a URL. | page logic; `POST /api/pairing` (spec) | R | high | S | 1 |
| G3 | **Copy pairing code** (for "Enter code instead") | Phone camera cannot scan a laptop screen in glare. | Copy button for the payload text. Cleared from the clipboard is not possible; say so in the tooltip. | `pairPayload()` | R | **high** | S | 1 |
| G4 | **Rotate token (really disconnects phones)** | Lost phone keeps its open socket. | Confirm step with the number of phones that will drop; result "3 disconnected". | NEW `rotateToken()` and `registry.closeAll` (spec) | A | **high** | L | 1 |
| G5 | **Token age** | You do not know when the token was last changed. | "Token created N days ago", a nudge after 90 days (text only). | NEW `config.tokenChangedAt` (ISO) | R | low | S | 3 |
| G6 | **Pairing help (3 steps + troubleshooting)** | New user cannot find "Scan a new pairing code". | Static steps from `setup.md` ("3. Pair") and the troubleshooting table. | docs text | R | low | S | 1 |

### 1.5 Sessions / agents

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| S1 | **Live sessions board** | Agents run on the laptop; you look at the phone to see what they do. | One row per session: title, project, branch, CLI and model, state badge (`working`, `needs_you`, `idle`, `error`), age, context-window bar, queued prompts, +added/-removed lines, "scheduled run" tag, worktree tag. Sorted: needs you first. Titles and project names are rendered as text only. | `SessionManager.list()` (`sessions.ts:196`, `SessionSummary`) | R | med (agent-written text) | M | 1 |
| S2 | **Session detail drawer** | You want to see what the agent just did without the phone. | Last 30 events (user message, tool call names, state changes) read-only. Tool output is not shown, only names and file paths. | `sessions.log(id).since(seq)` (`EventLog`, `eventlog.ts:30`) | R | med | M | 2 |
| S3 | **Context-window warnings** | Agent quality drops when the window is full; you notice late. | Badge on S1 rows above 80 %; counts "context tidied" events. | `SessionSummary.context.pct`, event `context_tidied` | R | low | S | 2 |
| S4 | **Activity heatmap** | "When do I actually use agents?" Also spots a runaway at 3 a.m. | 14 weeks by day (prompts and active minutes), or 7 days by hour. | Day level: `usageDays(dir, 90)` (`usage.ts:18`, exists). Hour level: NEW parser of `state` events | R | low | M | 3 |
| S5 | **Kept worktrees** | Merged-and-forgotten branches under `../.rc-worktrees/`. | List of kept worktrees: title, branch, base, path, still exists. | `listWorktrees()` (`worktrees.ts:69`) | R | low | S | 2 |
| S6 | **Cancel current turn** | A runaway agent while you are at the laptop. | Button on S1 row: stops the current turn (like the phone). | `sessions.cancel(id)` (`sessions.ts:415`) | A | med | S | 3 |
| S7 | **Session search** | "Which session touched the login page?" | Search box (also in the palette): title and what you asked, last 30 hits. | `searchSessions(dir, q)` (`searchsessions.ts`, async, 400-file cap) | R | med | S | 3 |

### 1.6 Approvals

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| A1 | **Approvals inbox (read-only)** | An agent waits for approval while you sit at the laptop and the phone is in another room. | All pending permissions and questions across sessions: session, tool kind, title, exact command or path, how long it has waited. Header count and tab title show the number. | `SessionSummary.pending[]` and `questions[]`; age NEW (`PermissionRequest` has no time, see fact 6; record time when the `permission` event is emitted via `sessions.on('event')`) | R | med | M | 1 |
| A2 | **Deny from the portal** | Faster than finding the phone for an obvious "no". | Button on A1: picks the option whose `kind` starts with `reject`. | `sessions.answer()` with NEW `by` argument (fact 2) | A | med | S | 2 |
| A3 | **Approve once from the portal** | Same, for the "yes". | Approve only the `allow_once` option, never `allow_always` (that writes a permanent rule, `sessions.ts:521`). Needs a server-side confirm bound to that `requestId`, and the page shows the exact command in the dialog. | as A2 | A | **high** | M | 2 (see open decision 1) |
| A4 | **Approvals audit** | "What did the policy approve for me today?" | Counts of `permission_resolved` by `phone`, `policy`, `cancel`, `admin` (NEW value) per day; last 20 with command. | `EventLog` records `permission_resolved {by}`; NEW `by:"admin"` needs the Android app to tolerate it (UNVERIFIED) | R | low | M | 3 |
| A5 | **Notify and sound on new approval** | You are in another window. | Browser notification and a short beep when a new approval appears (only while the tab is open; opt-in). | stream events from A1 | R | low | S | 2 |
| A6 | **Ask-before overview** | Which sessions auto-approve everything? | Per session `askBefore` (`everything`, `risky`, `nothing`) as a badge on S1; counts sessions on `nothing`. | `SessionSummary.askBefore` | R | low | S | 2 |

### 1.7 Usage and limits

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| U1 | **Usage chart** | "How much did the agents do this week?" | Last 14 days: prompts, tool calls, files changed, active minutes; cost (USD) and tokens when the CLI reports them; credits when reported. A missing number is shown as "not reported", never 0. | `usageDays(sessionsDir, 14)` (`usage.ts:18`). Reads every session file synchronously: cache 60 s and compute only while its widget is visible (spec rule) | R | low | M | 2 |
| U2 | **Limit watch** | A CLI hit its usage limit; the session waits silently. | Sessions in `limit` state with CLI, reset time and a countdown; "failover" notices. | `SessionSummary.limit {cli, resetsAt}` (`sessions.ts:773 waitForReset`), `limits.ts` | R | low | S | 1 |
| U3 | **Spend vs budgets** | Scheduled runs have a per-day cost budget; are they near it? | Today's cost of runs vs `budget.maxCostUsdPerDay` per schedule. | `RunEngine.list()` (`costUsd`), `Schedule.budget` | R | low | S | 2 |
| U4 | **Per-CLI split** | Kiro vs Claude share. | Prompts per CLI per day. `usageDays` does not split by CLI. | NEW (add `cli` to the day buckets) | R | low | M | 3 |

### 1.8 Schedules and triggers

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| K1 | **Schedules table** | You schedule things on the phone and forget them. | Name, project, rule in words (`ruleText`), next run, last run result, enabled, global pause flag. | `Scheduler.list()` (`schedules.ts:162`). **Strip `rule.secret`** (fact 4) | R | med | M | 2 |
| K2 | **Run history** | "Did last night's run work?" | Last 50 runs: schedule, trigger (`time`, `commit`, `webhook`, `missed`...), state, duration, cost, files changed, message. | `RunEngine.list({limit})` (`runs.ts:65`, `Run` type) | R | med (messages written by agents) | M | 2 |
| K3 | **Failing-schedule alert** | A schedule fails every night and nobody looks. | Rows where the last N runs are `failed`, `interrupted` or `needs_you`; goes into H3. | derived from K2 | R | low | S | 2 |
| K4 | **Morning report viewer** | The report is only on the phone. | Latest report text (`Report.text`) and its runs. | `Scheduler.latestReport()` (`schedules.ts:217`) | R | med | S | 3 |
| K5 | **Next 24 h timeline** | "What will start while I sleep?" | Markers of each enabled schedule's next run. | `Schedule.nextRunAt`, `cron.nextRun()` | R | low | S | 3 |
| K6 | **Pause all schedules** | Travelling; do not want runs. | Toggle. Reversible. | `Scheduler.setPaused()` (`schedules.ts:204`) | A | low-med | S | 3 |
| K7 | **Webhook endpoints list** | Which hooks are open to the internet? | Count and `…/hook/<id>` path (no secret) per webhook schedule; rejected signatures count. | `Schedule.rule.kind === 'webhook'`, `AuthGuard` | R | med | S | 3 |

### 1.9 Containers

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| D1 | **Docker state and containers** | The database container is stopped and the dev server fails. | Docker `ok / not_running / not_installed`; per container name, image, state, health, restarts, ports; marks "made by rc". Loaded only while the screen is open (it runs `docker ps`). | `Containers.list()` (`containers.ts:306`, `ListResult`, `DockerState`) | R | low | M | 2 |
| D2 | **Compose projects** | "Is my stack fully up?" | `running / total` per project. | `ListResult.projects` | R | low | S | 2 |
| D3 | **Container CPU and memory** | One container eats the laptop. | Small bars per running container. | `Containers.stats(id)` (`containers.ts:420`) | R | low | M | 3 |
| D4 | **Start / stop / restart** | Quick fix at the laptop. | Buttons with confirm. | `Containers.action(id, action)` | A | med | S | 3 |

### 1.10 Dev servers and previews

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| V1 | **Dev servers** | "What is running on my ports?" | Port, process, project, framework, started from an rc terminal or not. | `DevServerPoller.current` (`ports.ts:113`), included in `Machine.devServers` | R | low | S | 2 |
| V2 | **"Who uses port N?" lookup** | You keep running `lsof -i :<port>` to free a port. | Type a port, see process, pid, working folder, parent; shows the `kill <pid>` command to copy. It never kills. | `listListeners(os)`, `cwdOf`, `parentOf` (`ports.ts:63-77`, parse `ss`/`lsof`/Windows netstat) | R | low | S | 2 |
| V3 | **Public exposure panel** | Forgotten preview tunnels and board links are open to the internet. | "Reachable from the internet now": main tunnel, each preview (port, host, age), each board share (role, expires, visitors, status), webhook count. Hosts only, no cookie, no token. Close preview and revoke share are the two allowed actions (they reduce exposure). | `PreviewManager.list()` (strip `cookie`), `BoardShares.list()` (`ShareInfo`, has no token), `TunnelStatus` | R / A | med | M | 2 |
| V4 | **Close preview / revoke share** | Stop exposure in one click. | Buttons in V3. | `PreviewManager.close(previewId)` (`preview.ts:299`), `BoardShares.revoke(shareId)` (`boardshare.ts:148`) | A | low | S | 2 |

### 1.11 Terminals

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| T1 | **Open terminals list** | Phone terminals left running keep processes alive. | cwd, command, running or exited (exit code), linked session, pid, age. No output, no input. | `TerminalManager.list()` (`terminals.ts:114`, `TermInfo`) | R | low | S | 2 |
| T2 | **Kill a terminal** | Clean up. | Button with confirm. | `TerminalManager.kill(id)` | A | med | S | 3 |

### 1.12 Files and git

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| F1 | **Repos at a glance** | Which projects have uncommitted agent work? | Per recent project: branch, dirty file count, ahead/behind, last commit subject. Loaded on screen open, one project at a time with a timeout. | `config.recentProjects`, `repoStatus(cwd)` (`gitrepo.ts:35`), `branches(cwd)` (`gitrepo.ts:179`) | R | med (commit messages are untrusted text) | M | 3 |
| F2 | **Rules files status** | Is the project rules file there, when was it changed? | Global and project rule files: exists, sections, mtime. | `rulesList(cwd)` (`rules.ts:92`, `RulesList`) | R | low | S | 3 |

### 1.13 Boards and knowledge

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| B1 | **Boards needing attention** | Client comments or approvals wait. | Per project: boards, frames `in_review` and `changes_requested`, unresolved comments. | `Boards` class (`boards.ts:114`, per-project folder `.rc/boards`), `FrameStatus` | R | med | M | 3 |
| B2 | **Knowledge graph health** | Is the graph built? Is a job waiting for my review? | Node and edge counts by type, `builtAt`, current job state (`running`, `ready`, `failed`). | `Knowledge` (`knowledge.ts:471`), `KGraph`, `JobView` (exact accessor UNVERIFIED; handlers `knowledgeGraph` and `knowledgeJob` exist in `server.ts`) | R | low | M | 3 |

### 1.14 Rules and memory

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| R1 | **What the agent was told** | "Why did the agent follow that rule?" | For a session: the `memory` event (count and item titles) and which rules files exist. | event `memory` (`protocol.md:143`), `projectMemory()` (`memory.ts:93`), `rulesList` | R | low | S | 3 |

### 1.15 Power and battery

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| W1 | **Keep-awake status in plain words** | Phone says "Computer asleep"; why? | `reason` (`protected`, `off`, `idle`, `refused`, `timed_out`) and `detail`, same wording as the phone. | `Awake.status()` (`awake.ts:179`) | R | low | S | 1 |
| W2 | **Lid protection switch** | Turn it on or off at the laptop. | Toggle; turning **off** needs the server confirm. | NEW `applyLid()` extracted from `setLidProtection` (`server.ts:570`) | A | med | M | 1 |
| W3 | **Lid timeout setting** | Protection pauses after you leave; you want 30 min or always. | Select; same rules as the phone. | handler `setLidTimeout` (`server.ts:577`) to extract as `applyLidTimeout()` NEW; `Awake.setTimeoutMin` | A | low | S | 2 |
| W4 | **Battery with honest unknown** | Critical battery sleep caused the 12-27 outage. | Percent, charging, "no battery information" when absent. Runs `/sys/class/power_supply/BAT*` (works here). | `StatsSampler.readBattery()` (`stats.ts`) | R | low | S | 1 |
| W5 | **Sleep and wake timeline** | You need proof of why it slept. | Sleeps and wakes with reason, last 7 days (Windows System log via PowerShell). | NEW `powerlog.ts` (spec); event IDs to confirm | R | med (runs PowerShell, fixed script) | L | 1 |
| W6 | **"rc was paused" fallback** | PowerShell may be blocked. | Gaps over 30 s between ticks. | spec "pause detector" or, better, the `timeline` (H4) which persists it | R | low | S | 1 |
| W7 | **Copy-only fix commands** | The portal must not run `powercfg`. | Text plus Copy, "you run this yourself". | spec | R | low | S | 1 |
| W8 | **Critical battery level reader** | The page should say the real sleep percent. | Parse `powercfg /query SCHEME_CURRENT SUB_BATTERY`. | spec Tier 2; reuse `parseLidAction`-style parser (`platform/awake-windows.ts:15`) | R | low | M | 2 |
| W9 | **Lid-protection countdown** | "How long until it stops protecting?" | "Pauses in 12 min if no phone connects." | `Awake` keeps `idleTimer` private; NEW getter `nextPauseAt` | R | low | S | 3 |

### 1.16 Security and audit

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| X1 | **Failed attempts, blocks, alarm** | Is someone guessing the token? | Fails last hour, recent per IP, blocked IPs with seconds left, alarm. | `AuthGuard.snapshot()` (exists, `authguard.ts:76`) | R | low | S | 1 |
| X2 | **Portal audit trail** | "Did I or something else turn lid protection off?" | List of portal logins and dangerous actions with time (rotate, lid off, approve, apply update). No secrets. | NEW `audit` ring (section 5.4); the spec also writes one line to `daemon.log` | R | low | S | 2 |
| X3 | **Portal session card** | You leave the laptop; session is still open. | "Signed in 12 min ago, ends in 18 min idle or 7 h 40 absolute", **Sign out now**. | NEW `session.ts` fields (`expiresAt`) | A | low | S | 1 |
| X4 | **Security checklist** | Silent misconfiguration. | Rows: `config.json` mode 0600, rc home mode 0700, no `admin-launch.json` lying around, admin listener loopback only, `adminPortal` on, alarm quiet, token age. | `fs.stat` of `rcHome()` files; `Config` | R | low | M | 2 |
| X5 | **Auth-failure sparkline** | See a burst. | Fails per 10 min last 24 h. | NEW in `timeline` (counter from `AuthGuard.onChange`) | R | low | S | 3 |

### 1.17 Logs and diagnostics

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| L1 | **Log tail with text filter** | Finding the cause means opening `daemon.log` in a terminal. | Last 1000 lines, text filter, source hint (`[rc]` or cloudflared), highlight `ALARM`, `exited`, `deleted`. Auto-scroll toggle. | `ADMIN_LOG_TAIL_*` constants exist; NEW `admin/logs.ts` (spec) | R | med (agent text can land in logs, text-only rendering) | M | 2 |
| L2 | **Tunnel log tab** | cloudflared errors live in `tunnel.log`. | Second allow-listed file, same rules. No file parameter from the browser: a fixed two-item list. | `~/.remote-control/tunnel.log` exists (verified by `ls`); constant name UNVERIFIED | R | med | S | 2 |
| L3 | **Diagnostics bundle** | Attach one file to a bug report or give it to an agent. | Redacted JSON: snapshot, history, timeline, last 200 log lines, versions. Redaction by comparing to the real token (spec). | spec Tier 2 | R | med | M | 2 |
| L4 | **Copy status summary** | You paste the state into a chat with an agent. | One-click plain-text summary of H1, H2, C1. | snapshot | R | low | S | 1 |

### 1.18 Updates and maintenance

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| M1 | **Update available** | You find out you are behind from the phone only. | Behind/ahead count, commit subjects, "dirty checkout" and "an agent is busy" warnings, copy `rc update`. `check()` does a git fetch, so run it on screen open and at most hourly. | `Updater.check()` (`update.ts:48`, `UpdateInfo`). The `updater` is a local in `server.ts:219`; pass it to `createAdmin` (NEW dep) | R | low | S | 2 |
| M2 | **Apply update** | One click. | Confirm, then `updater.apply()`. It restarts rc, so the portal session ends. | `Updater.apply()` | A | **high** | M | 3 |
| M3 | **Tool versions** | "Which Node, cloudflared, docker?" | Node (`>=22.18` per `package.json`), cloudflared path via `findCloudflared`, docker version via `DockerState`. | `tunnel.ts:44`, `containers.ts:24`, `package.json` | R | low | S | 3 |

### 1.19 Settings

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| Z1 | **Settings view (read)** | You cannot see the daemon's config without opening JSON. | Name, ports, `lidProtection`, `lidTimeoutMin`, `adminPortal`, recent projects (count), advertised phone features (`FEATURES`). Never the token. | `Config` (`types/daemon.ts`), `FEATURES` (`constants/index.ts:135`) | R | low | S | 2 |
| Z2 | **Portal preferences** | Theme, density, sounds. | Graphite or Paper theme, compact rows, sound on/off, notifications on/off, 12 h or 24 h clock. Stored in `localStorage`, no server state. | browser only | A (client) | low | S | 1 |
| Z3 | **Rename computer** | The phone shows the computer name. | Edit name; broadcast. | `config.name` + `saveConfig` + `broadcastMachine` | A | low | S | 3 |

### 1.20 Productivity

| ID | Feature | Pain | Shows / does | Source | R/A | Risk | Eff | Tier |
|---|---|---|---|---|---|---|---|---|
| Q1 | **Command palette (Ctrl+K)** | Jumping between 10+ screens by mouse. | Fuzzy list: go to screen, copy address, run probe, copy `rc status`, jump to a session or schedule. | client; data already loaded; optional S7 | R | low | M | 1 |
| Q2 | **Keyboard shortcuts** | Mouse trips. | `g` then `o/p/c/w/s/l` to switch screens, `/` filter, `?` help, `r` refresh, `Esc` close. | client | R | low | S | 1 |
| Q3 | **Quick actions bar** | The same 4 things every time. | Probe now, Copy address, Pair a phone, Copy summary. | C3, C5, L4 | R | low | S | 1 |
| Q4 | **Tab title and favicon as status** | Portal is in a background tab. | Title `(2) rc: approvals waiting`, favicon colour (green, amber, red) drawn on a canvas into a `data:` URL (CSP allows `img-src data:`). | snapshot | R | low | S | 1 |
| Q5 | **Hash routes and deep links** | "Fix on Power →" links and browser Back. | `#/power`, `#/connection/addresses`. The launch code is removed from the fragment first (spec). | client | R | low | S | 1 |
| Q6 | **Tooltips and glossary** | Point 2 of the feedback. | Every term (tunnel, keep-awake, lid protection, token, alarm, quick tunnel) has a one-sentence tooltip in one `glossary.js`. | static text | R | low | S | 1 |

---

## 2. Recommendation

### 2.1 The best 12 for the redesign

Chosen by: (a) solves a pain that really happened in this project, (b) the data already exists or needs only a small store, (c) fits the "observer" rule, (d) fills the dense dashboard with useful, live widgets.

| # | Feature (IDs) | Why | Status vs spec |
|---|---|---|---|
| 1 | **Global health strip** (H1, X3, Q4) | One glance answers "can the phone reach me?" on every screen. Costs one snapshot that the stream already needs. | New in redesign |
| 2 | **Approvals inbox** (A1, A5, A2 in tier 2) | The most time-critical thing an agent does is wait. It is the one phone feature the laptop user cannot see today. Data exists in `SessionSummary.pending`. | New (spec has "pending approvals" only in Tier 2 sessions) |
| 3 | **Live sessions board** (S1, S3, U2) | Biggest unused data source. Makes the portal useful on a normal working day, not only when something is broken. | New (spec Tier 2) |
| 4 | **"Why can't my phone connect?" wizard plus Probe now** (C2, C3) | Directly from the 12-27 incident. | In spec; add C3 |
| 5 | **Connection screen**: phones, address history, connect history, stale-phone warning, failed attempts (P1, P2, P3, C1, X1) | Answers "did the address change, is the phone here, is someone guessing". | In spec; add P2 |
| 6 | **Pair with live QR plus rotate** (G1, G2, G3, G4, G6) | The reason the portal exists. | In spec |
| 7 | **Power**: keep-awake, battery, lid switch, sleep and wake timeline, copy-only commands (W1, W2, W4, W5, W6, W7) | Root cause of the 12-27 outage. | In spec |
| 8 | **Reachability strip 24 h and sparklines** (H4, H5, C4) | Turns "it was down last night" into a picture. Needs the one new sampler, which also gives the persisted pause history the spec lists as Tier 2. | New. Moves a spec Tier 2 item up |
| 9 | **What changed since you last looked and attention queue** (H6, H3) | Cheap, makes the dashboard feel alive, replaces reading logs. | New |
| 10 | **Usage and limits** (U1, U2, U3) | "Usage limits reached" is a real project concern (`limits.ts`, failover). Data exists. | New (spec Tier 2) |
| 11 | **Schedules and runs health** (K1, K2, K3) | Scheduled runs run unattended; failures go unseen until the morning report. | New (spec Tier 2) |
| 12 | **Public exposure panel** (V3, V4, X4) | Previews, board links and webhooks open parts of the laptop to the internet. Nothing shows them in one place. It also supports the portal's security message. | New |

Tier summary after this choice. **Tier 1** (ship with first version): 1, 4, 5, 6, 7, 2 (read-only inbox), 3, 9 and the small items H7, H8, C5, P4, L4, Q1 to Q6, Z2. **Tier 2**: 8, 10, 11, 12, logs, updates banner, containers, ports, terminals list, deny/approve actions. **Tier 3**: the rest.

Honest cost note: moving 2, 3 and 9 into Tier 1 adds three new data paths (`sessions`, `approvals`, `journal`) to a first version that is not yet built. They are still small because `SessionManager.list()` exists and the stream already pushes snapshots. If the first version must stay smaller, drop 3 to Tier 2 and keep 2, since 2 is the one with a clear daily payoff.

### 2.2 Rejected, with reasons

| Idea | Reason |
|---|---|
| **Web terminal or shell in the portal** | The terminal on the phone is a remote shell. In a browser page it is a one-bug-away remote code execution. `TerminalManager.input` must never be reachable from the portal. |
| **File browser or file editor** | Exposes source and secrets to a page that renders text from untrusted sources. The phone already does this. |
| **Git actions (commit, push, pull, checkout)** | Same reason, and they change the user's repositories. Read-only repo status (F1) is enough. |
| **Run a schedule now, create or edit schedules** | Starts an agent that can run commands. Do it on the phone. |
| **Edit `config.json` or change the port from the page** | A typo can lock the daemon out; rotation and lid already have safe, specific actions. |
| **Show the token or the webhook secret as text** | Violates the spec's token and QR rules. QR and Copy only, and only on the Pair screen. |
| **"Kill process on port N" button** | Observer rule. Show the `kill <pid>` command to copy (V2). |
| **Unblock an IP** | `AuthGuard` has no unblock, blocks expire in one hour, and unblocking helps a guesser. |
| **Disconnect a single phone** | The phone reconnects at once with its valid token. Only rotation really revokes. |
| **Name phones** | The `hello` message carries no name; adding one changes the phone protocol (spec non-goal). |
| **IP geolocation of failed attempts** | Needs an outside lookup that leaks IPs to a third party. Show the address only. |
| **End all sessions, restart daemon (Tier 1)** | Cuts the user's own connection; spec already puts restart in Tier 3 with confirm. |
| **"Approve all" or "allow always" from the portal** | Writes a permanent rule (`sessions.ts:521`). A page must not create standing permissions. |
| **A server-side self-test "portal not reachable via the tunnel"** | True by construction (cloudflared never gets the admin port). A green tick would add nothing and could mislead. |
| **Embedding the knowledge-graph or board canvas** | Large, needs `innerHTML`-style rendering the CSP forbids. Link to the phone instead. |

### 2.3 Open decisions for the user

1. **Approve from the portal (A3).** A prompt-injected agent with shell access can run `rc admin` (the spec accepts this) and then approve its own request. Deny-only is safe. Options: (a) Deny and "open on phone", no Approve (safest); (b) Approve for `allow_once` with a confirm that shows the command (convenient, weakens the permission system against a hostile agent); (c) Approve only for tool kinds that are not `execute` (read, edit, search). My recommendation: **(a) in Tier 1, (c) in Tier 2**, and a note on the screen. Needs your choice.
2. **Always-on sampler.** The spec's rule is "zero extra timers when no portal is open". H4 and H5 need one 60 s `unref()`'d timer all the time (about 300 numbers per day on disk). I recommend allowing it, since it also gives the persisted "rc was not running from A to B" history. Needs your yes or no.
3. **`localStorage` for the last-visit time and preferences.** The spec chose `sessionStorage` for the session secret, which stays. Preferences and "last looked" need to survive a closed tab. They contain no secrets. OK?

---

## 3. Delight ideas (cheap and useful at a laptop)

| Idea | What the user sees | Data | Effort | Notes |
|---|---|---|---|---|
| **Live pulse dots** | A dot per chip that pulses slowly when the stream is alive and turns still and grey when no message arrived for 35 s (the watchdog from the spec). Respects `prefers-reduced-motion`. | stream heartbeat | S | CSS animation, no script. |
| **Reachability strip** | 24 h bar, 288 cells, hover shows time and state. | `timeline` NEW | M | H4. |
| **Sparklines** | CPU, memory, battery as tiny SVG lines drawn with `createElementNS`. | `timeline` NEW | S | No chart library (no build step). |
| **Approvals inbox with Deny (and Approve, see decision 1)** | Cards with the exact command in a monospace block, age "waiting 2 m 10 s", Deny / Approve. Mirrors the phone. | `SessionSummary.pending` | M | A1 to A3. |
| **Activity heatmap** | GitHub-style grid of prompts per day, 14 weeks. | `usageDays(…, 98)` | M | S4. |
| **Command palette** | Ctrl+K, type "pow" and press Enter to go to Power; "copy addr", "probe". | client | M | Q1. |
| **Keyboard shortcuts** | `g p` Pair, `g c` Connection, `/` filter, `?` cheatsheet overlay. | client | S | Q2. |
| **Quick actions** | Four buttons under the health strip. | client | S | Q3. |
| **Copy buttons everywhere** | Address, `rc status`, `powercfg` command, session id, error line; button text changes to "Copied" for 1.5 s. | client | S | `navigator.clipboard` needs a secure context: `http://localhost` counts as secure in browsers. |
| **"What changed since you last looked"** | Card with a count badge: "3 things since 14:02: address changed, phone reconnected, rc paused 55 min". "Mark as seen". | `journal` NEW | M | H6. |
| **Tab title and favicon status** | `(2) rc · approvals` and a coloured dot. | snapshot | S | Q4. |
| **Notification and sound options** | Opt-in switches: browser notification and a soft beep for new approval, tunnel address change, battery under 20 % and not charging, alarm. Beep made with WebAudio `OscillatorNode` (no audio file, CSP safe). Needs one click first (browser autoplay rule). Only works while the tab is open (spec: no push). | stream | S | A5, spec Tier 2 notifications. |
| **Time-since labels that tick** | "changed 3 h ago" updates without refresh; absolute time on hover. | client | S | |
| **Empty states with a next step** | "No phone connected. Pair one." with the button. | client | S | Point 4 of feedback. |
| **Print-friendly support summary** | `Ctrl+P` yields a one-page status. | CSS | S | optional. |
| **Next-24-h schedule strip** | Markers under the reachability strip so you can see runs against uptime. | K5 | S | Tier 3. |
| **Battery runway hint** | "At this rate the battery lasts about 1 h 20 min." Estimate from the last 30 min of samples; hidden when charging or data is thin. | `timeline` | M | UNVERIFIED accuracy on this laptop; label as an estimate or skip. |

---

## 4. Screen map

### 4.1 Layout rules (answers point 4, "empty space")

- A **top health strip** (H1) on every screen, 40 px high, sticky. Below it a **left rail** of navigation groups (collapsible to icons) and a **12-column content grid** with 12 px gaps and 16 px cards. The main content width is fluid up to 1600 px; below 1100 px the grid drops to 6 columns.
- Cards have a fixed header (title, tooltip "?" icon, last-updated time, optional action) and a body that can show a **compact table** (28 px rows) or a **chart**. No card is allowed to be empty: each has an empty-state sentence and a next step.
- Wide tables go in the main column; narrow facts go in a right column (3 of 12 columns) on Overview.

### 4.2 Navigation groups

| Group | Screens | Tier |
|---|---|---|
| **Now** | Dashboard, Approvals (badge), Sessions | 1 (Sessions 1 or 2, see 2.1) |
| **Connect** | Pair, Connection, Diagnose | 1 |
| **Computer** | Power, Resources (ports, terminals, containers, disk) | Power 1, Resources 2 |
| **Automation** | Schedules and runs, Usage and limits | 2 |
| **Exposure and security** | Exposure (internet-facing things), Security and audit | 2 (Security basic parts 1) |
| **System** | Logs, Updates, Settings | 2 |
| **Workspace** (later) | Repos, Boards and knowledge, Rules and memory | 3 |

### 4.3 Global health strip (always visible)

| Chip | Data | Click goes to |
|---|---|---|
| Tunnel: `solid-carry-aids` reachable / not reachable / no tunnel (+ "changed 3 h ago") | `TunnelStatus`, `connhistory` | Connection |
| Phones: 1 | `ClientRegistry.count` | Connection |
| Awake: protected / not protected (reason) | `awake.status()` | Power |
| Battery: 10 % charging (or "no battery info") | `StatsSampler` | Power |
| Approvals: 2 waiting (red when >0) | sessions pending count | Approvals |
| Alarm: quiet / ALARM | `AuthGuard.snapshot().alarm` | Security |
| Stream: live pulse or "reconnecting" | client watchdog | none |
| Portal session: 18 min idle left, Sign out | `session.ts` NEW | none |
| Right side: quick actions (Probe now, Copy address, Palette) | | |

### 4.4 Screens, widgets and the data each needs

**Dashboard** (dense; 12 columns). Row heights are in grid units.

| Row | Widget (columns) | Data it needs |
|---|---|---|
| 1 | **Verdict banner** (12): "Your phone can reach this computer" or the first failing wizard check, with *Why can't my phone connect?* and *Pair a phone* | `diagnose` first non-ok result |
| 2 | Tunnel (3) with host, state, "changed 3 h ago", copy | `/api/tunnel`, `connhistory` |
| 2 | Keep-awake (3) reason, method, lid switch | `awake.status()` |
| 2 | Battery and power (3): level, charging, last sleep | `StatsSampler`, power history |
| 2 | Phones (3): count, newest connection | registry |
| 3 | **Reachability strip 24 h** (8) with sparklines for CPU, memory, battery below it | `timeline` |
| 3 | **Needs you** (4): attention queue (H3) | sessions pending, limits, failed runs, update, battery |
| 4 | **Sessions now** (8): top 8 rows (S1), states, context bars | `sessions.list()` |
| 4 | **Approvals** (4): up to 3 cards, Deny / open | `sessions.list().pending` |
| 5 | **What changed since 14:02** (4) | `journal` |
| 5 | **Usage 14 days** (4): bars of prompts, active minutes, cost when known | `usageDays` (cached) |
| 5 | **Schedules** (4): next 3 runs, last result, failures in red | `scheduler.list()`, `engine.list()` |
| 6 | **Internet exposure** (4): tunnel, previews, board links, webhooks count | V3 |
| 6 | **Security** (4): fails last hour, blocked, alarm, audit last 3 | `AuthGuard.snapshot()`, `audit` |
| 6 | **Daemon and tools** (4): version, commit, uptime, Node, CLI logins, update available | H7, H8, M1 |

**Approvals** (Now). Table-cards of pending permissions and questions: session, tool kind, title, exact command or path (monospace, scrollable), waiting time, buttons per decision (Deny now, Approve per open decision 1, "Open on phone" hint). Below: "Resolved today" counts by `phone`, `policy`, `admin`. Needs: `pending[]`, `questions[]`, `askedAt` NEW, `by` NEW, events from `sessions.on('event')`.

**Sessions** (Now). Full S1 table with filters (state, CLI, project), search (S7), detail drawer (S2), kept worktrees (S5), activity heatmap (S4, Tier 3). Needs: `sessions.list()`, `sessions.log(id)`, `listWorktrees()`.

**Pair** (Connect). QR card with countdown, address changed warning, three steps, computer name, address, "token hidden", Copy code, Rotate token with confirm, token age (G5). Needs: `POST /api/pairing`, `POST /api/pairing/rotate`, `connhistory`.

**Connection** (Connect). Phones table (P1), connect history (P2), address history (C1) with restart reasons (C4), sign-in attempts and blocks (X1), latency chip (C6, Tier 3). Needs: `/api/clients`, `/api/tunnel`, `/api/security`, `timeline`.

**Diagnose** (Connect). The nine checks (C2), Probe now (C3), "this cannot tell you the computer is asleep right now" note, Copy summary (L4). Needs: `/api/diagnose`, probe.

**Power** (Computer). Keep-awake with reason, lid switch (W2), lid timeout (W3), phones-keep-awake explanation (P4), battery (W4), sleep and wake timeline (W5/W6), copy-only commands (W7), critical level (W8). Needs: `awake.status()`, `/api/power-history`, `timeline`.

**Resources** (Computer, Tier 2). Tabs: Dev servers and port lookup (V1, V2), Terminals (T1), Containers and compose (D1, D2), Disk and logs sizes (H9). Needs: `ports.current`, `listListeners`, `terminals.list()`, `containers.list()`, `fs.stat`.

**Schedules and runs** (Automation, Tier 2). Schedules table (K1), run history (K2), failing alert (K3), morning report (K4), next 24 h (K5). Needs: `scheduler.list()` (secret stripped), `engine.list()`, `latestReport()`.

**Usage and limits** (Automation, Tier 2). 14-day chart (U1), limit watch (U2), spend vs budgets (U3), CLI logins (H7). Needs: `usageDays`, `sessions.list().limit`, runs, `Machine.clis`.

**Exposure** (Exposure and security, Tier 2). Everything reachable from the internet (V3) with Close and Revoke (V4). Needs: `previews.list()` minus cookie, `boardShares.list()`, `TunnelStatus`, schedules webhook count.

**Security and audit** (Tier 1 basic, rest Tier 2). Counters and blocked list (X1), checklist (X4), portal audit (X2), session card with Sign out (X3), auth-failure sparkline (X5, Tier 3). Needs: `AuthGuard.snapshot()`, `audit`, fs stats.

**Logs** (System, Tier 2). `daemon.log` and `tunnel.log` tabs, filter, highlights, "Copy visible lines", bundle button (L3). Needs: `admin/logs.ts`.

**Updates** (System, Tier 2). Behind count, commit list, busy and dirty warnings, copy `rc update`, tool versions (M3). Apply update only in Tier 3 (M2). Needs: `Updater.check()`.

**Settings** (System). Read-only config (Z1), preferences (Z2), glossary link (Q6), shortcuts list. Needs: `Config`, `FEATURES`.

---

## 5. New daemon state and endpoints (for the Admin API table)

All responses JSON, `Cache-Control: no-store`, session header required (except `/api/session`). Shapes are short on purpose. Times are ISO strings in UTC unless noted. Nothing here contains the token, webhook secret, preview cookie or board share token.

### 5.1 `timeline` (NEW state, feeds H4, H5, W6, X5, C6)

- **Where**: `daemon/src/timeline.ts`, one `setInterval(60_000)` with `.unref()`. Each tick records one sample. 5-minute cells are written to `timeline.json` (0600) every 5 minutes. 288 cells = 24 h, kept 7 days (2016 cells, about 100 KB).
- **A missing cell means rc was not running** (asleep, off or crashed). That is the "rc was not running from A to B" history the spec lists as Tier 2.

```json
GET /api/timeline?hours=24
{ "stepMin": 5,
  "from": "2026-12-26T14:00:00Z",
  "cells": [ {"t":"2026-12-26T14:00:00Z","tunnel":"up|unreachable|down","cpu":12,"mem":61,"batt":55,"charging":false,"fails":0,"rttMs":240} ],
  "gaps":  [ {"from":"2026-12-27T14:58:00Z","to":"2026-12-27T15:53:00Z","kind":"not_running"} ] }
```

Cell rules: `tunnel` is the worst state seen in the cell; `cpu` and `mem` are averages; `batt` is the last value; absent keys mean unknown, never 0.

### 5.2 `journal` ("what changed", NEW state, feeds H6)

- **Where**: `admin/journal.ts`, ring of 200 entries, persisted to `journal.json` on change (debounced 5 s). Fed from `AdminBus` sources: `TunnelWatch.onChange`, `ClientRegistry` change, session state to or from `needs_you`, run end, update available, alarm raised, gap detected by `timeline`.

```json
GET /api/journal?since=2026-12-27T14:02:00Z
{ "now": "2026-12-27T16:40:00Z",
  "items": [ {"t":"...","kind":"tunnel_changed|phone_connected|phone_lost|paused|approval_waiting|approval_answered|run_failed|update_available|alarm|lid_changed","text":"Tunnel address changed","ref":"connection"} ] }
```

`text` is built by the daemon from fixed templates. Agent text is never copied in.

### 5.3 `ClientRegistry` additions (feeds P1, P2, H1)

```json
GET /api/clients
{ "phones": [ {"ip":"49.36.x.x","via":"tunnel|local","since":"...","lastSeen":"...","host":"solid-carry-aids.trycloudflare.com"} ],
  "history": [ {"t":"...","event":"connected|lost","ip":"49.36.x.x","closeCode":4401,"durationS":720} ] }
```

IP is shortened to its first two octets (`a.b.x.x`) in the response by default; the full address stays in memory only.

### 5.4 `audit` (NEW state, feeds X2)

- **Where**: `admin/audit.ts`, ring of 100, in memory (also one `[rc] admin: ...` line to `daemon.log`).

```json
GET /api/audit
{ "items": [ {"t":"...","action":"login|logout|session_expired|lid_off|lid_on|token_rotated|approval_denied|approval_approved|update_applied|preview_closed|share_revoked","detail":"2 phones disconnected"} ] }
```

### 5.5 Sessions and approvals (feeds S1, S2, A1 to A6, U2)

```json
GET /api/sessions
{ "sessions": [ { "id":"…","title":"Fix login","project":"scd-manager","branch":"main","cli":"claude","model":"opus",
   "state":"working|needs_you|idle|done|error|ended|starting","updatedAt":"…","askBefore":"risky",
   "context":{"pct":71},"queued":1,"added":42,"removed":7,"filesChanged":3,
   "limit":{"cli":"claude","resetsAt":"…"},"schedule":{"name":"nightly review"},"worktree":true,
   "pending":2,"questions":0 } ] }
```

`cwd` is left out by default; `project` is the folder name. `title` and `project` are text only in the page.

```json
GET /api/approvals
{ "items": [ { "sessionId":"…","sessionTitle":"Fix login","requestId":"…","kind":"execute|edit|read|…",
   "title":"Run npm test","detail":"npm test -- --run","askedAt":"…","waitingS":130,
   "options":[ {"optionId":"allow_once","name":"Allow once","kind":"allow_once"}, {"optionId":"reject_once","name":"Deny","kind":"reject_once"} ] } ],
  "resolvedToday": {"phone":4,"policy":31,"admin":1,"cancel":0} }

POST /api/approvals/answer      { "sessionId":"…","requestId":"…","optionId":"reject_once","confirmId":"…(required for allow_*)" }
→ { "ok": true }  | 409 {"error":"already_answered"}
```

NEW needed: (1) `askedAt`, recorded by a listener on `sessions.on('event')` for `kind:"permission"`; (2) `SessionManager.answer(id, requestId, optionId, by = 'phone')` so the log says `by:"admin"` (check that the Android app tolerates the new value, UNVERIFIED); (3) the portal never offers an option whose `kind` is `allow_always`.

```json
GET /api/sessions/:id/events?after=0&limit=30
{ "events": [ {"seq":12,"t":"...","kind":"user|tool|state|permission|permission_resolved|error","text":"edit src/login.ts"} ] }
```

`text` is a short label made by the daemon (tool name plus path), not the agent's output.

### 5.6 Usage, schedules, runs (feeds U1, U3, K1 to K5)

```json
GET /api/usage?days=14                      (cached 60 s, computed only when requested)
{ "days": [ {"date":"2026-12-27","prompts":18,"toolCalls":204,"filesChanged":12,"activeMinutes":96,"costUsd":4.1,"tokens":812000} ],
  "notReported": ["credits"] }

GET /api/schedules
{ "paused": false, "timeZone":"Asia/Kolkata",
  "schedules": [ {"id":"…","name":"nightly review","project":"scd-manager","cli":"claude","ruleKind":"time|commit|files|testFail|webhook","ruleText":"Every day at 02:00",
     "enabled":true,"nextRunAt":"…","budget":{"maxMinutes":30,"maxCostUsdPerDay":5},"last":{"state":"done","endedAt":"…","costUsd":1.2} } ] }
GET /api/runs?limit=50
{ "runs": [ {"id":"…","schedule":"nightly review","trigger":"time","state":"failed","startedAt":"…","endedAt":"…","costUsd":0.4,"filesChanged":2,"message":"…"} ] }
```

`rule.secret` is never in the output. `message` is agent text (text only, clipped to 300 characters).

### 5.7 Exposure (feeds V3, V4)

```json
GET /api/exposure
{ "tunnel": {"host":"solid-carry-aids.trycloudflare.com","healthy":true},
  "previews": [ {"previewId":"…","port":3000,"host":"abc.trycloudflare.com"} ],
  "shares":   [ {"shareId":"…","board":"Admin portal – design","role":"commenter","expiresAt":"…","passcode":true,"status":"active","visitors":1} ],
  "webhooks": [ {"scheduleId":"…","name":"deploy hook","path":"/hook/<id>"} ] }
POST /api/exposure/preview/close   { "previewId":"…" }      (no confirm; reduces exposure)
POST /api/exposure/share/revoke    { "shareId":"…" }        (no confirm; reduces exposure)
```

Stripped: `PreviewInfo.cookie`, share tokens and URLs with a token.

### 5.8 Probe, resources, logs, updates, settings

```json
POST /api/probe                              (rate limit 1 per 10 s; read-only)
{ "healthz": {"ok":true,"ms":212}, "dns": {"ok":true,"ms":35}, "url":"https://solid-carry-aids.trycloudflare.com" }

GET /api/resources
{ "devServers": [ {"port":3000,"process":"node","project":"scd-manager","framework":"next","fromTerminal":true} ],
  "terminals": [ {"termId":"…","cwd":"…","cmd":"npm run dev","running":true,"sessionId":"…","pid":1234,"startedAt":"…"} ],
  "docker": {"state":"ok","version":"27.1","containers":[ {"name":"scd-pg","image":"postgres:16","state":"running","health":"healthy","restarts":0,"ports":["5432"]} ],"projects":[ {"name":"scd","running":2,"total":3} ]},
  "disk": {"home":"/home/rajgupta/.remote-control","bytes":{"daemon.log":6600000,"tunnel.log":412000,"sessions":18200000,"worktrees":0,"cache":3100000}} }
GET /api/ports/7420
{ "port":7420, "listeners":[ {"pid":1234,"process":"node","cwd":"…/daemon","parent":1 } ], "killCommand":"kill 1234" }
```

Environment values of containers are never returned (the daemon already masks them, `ContainerInfo.env`; the portal leaves the field out).

```json
GET /api/logs?file=daemon|tunnel&lines=300&q=alarm        (file is one of two names, never a path)
{ "lines":[ {"n":8123,"text":"[rc] tunnel https://… unreachable 3× …","src":"rc|cloudflared|other"} ], "truncated":false }

GET /api/update
{ "current":"0.1.0","latest":"0.1.1","behind":3,"ahead":0,"commits":[{"sha":"abc1234","subject":"…"}],"dirty":false,"busy":false,"restartable":true,"checkedAt":"…" }

GET /api/settings
{ "name":"ACCTHNLTW0603-Raj-Gupta","port":7420,"adminPort":7422,"adminPortal":true,"lidProtection":true,"lidTimeoutMin":null,
  "recentProjects":6,"features":["sendNow","schedules","boards"], "clis":[{"id":"claude","installed":true,"version":"…","loggedIn":true}] }
POST /api/awake/timeout   { "minutes": 30 | null }          (after extracting applyLidTimeout)
POST /api/session/logout  {}                                 (X3)
GET  /api/security/checklist
{ "items":[ {"id":"config_mode","ok":true,"text":"config.json is readable only by you"} ] }
```

### 5.9 Extension of the existing snapshot and stream

`GET /api/overview` and the first `/events` message gain these keys (all optional, so older pages keep working):

```json
{ "approvals": 2, "sessionsActive": 3, "limits": [{"cli":"claude","resetsAt":"..."}],
  "failedRuns24h": 1, "updateBehind": 3, "attention": [ {"kind":"approval|limit|run|update|battery|alarm","text":"…","age":130,"ref":"approvals"} ],
  "daemon": {"startedAt":"…","node":"v22.19.0","version":"0.1.0","commit":"abc1234"} }
```

### 5.10 New daemon-side hooks, listed once

| Change | File | Used by |
|---|---|---|
| `timeline` sampler and file | `daemon/src/timeline.ts` NEW | H4, H5, W6, X5, C6 |
| `journal` ring | `daemon/src/admin/journal.ts` NEW | H6 |
| `audit` ring | `daemon/src/admin/audit.ts` NEW | X2 |
| `askedAt` tracker | `daemon/src/admin/approvals.ts` NEW (listens to `sessions.on('event')`) | A1 |
| `by` argument on `SessionManager.answer` | `sessions.ts:515` | A2, A3, A4 |
| `onRestart(reason)` callback | `tunnel.ts` (`runTunnel`, `TunnelWatch`) | C4 |
| read-only probe | `daemon/src/admin/probe.ts` NEW | C3, C6 |
| strip functions for schedule, preview, share output | `daemon/src/admin/redact.ts` NEW, each with a test that fails if `secret`, `cookie` or `token` appears | K1, V3 |
| `applyLidTimeout()` extracted from `setLidTimeout` | `server.ts:577` | W3 |
| `Awake.nextPauseAt()` getter | `awake.ts` | W9 |
| `config.tokenChangedAt` | `config.ts`, `types/daemon.ts` | G5 |
| pass `updater`, `sessions`, `scheduler`, `engine`, `terminals`, `containers`, `previews`, `boardShares`, `ports` into `createAdmin(deps)` | `server.ts` | most Tier 2 screens |

---

## 6. Test and safety notes for the new features

- **Redaction tests.** One test per output that contains agent, schedule or share data: feed an object with a known secret and assert the JSON never contains it.
- **Text-only rendering.** `S1`, `K2`, `A1`, `L1` display text written by an agent or a repo. The existing lint test (no `innerHTML` family) covers it; add a case with `<img src=x onerror=…>` as a title to a page-level test.
- **Cost of reads.** `usageDays`, `containers.list()`, `repoStatus()` and `Updater.check()` can take seconds. Each is loaded only while its widget is visible, cached, and run one at a time.
- **No side effects from "refresh".** C3 uses a separate probe (fact 3). Opening a screen must never start cloudflared, docker or a git fetch more than once per cache period.
- **Not verified here.** WSL meaning of `os.cpus()` and `os.uptime()` (fact 8). Whether the Android app tolerates `by:"admin"` in `permission_resolved`. Exact accessors for `Knowledge` and `Boards` listings (B1, B2). The Windows event IDs for W5 (spec already flags this). Constant name for `tunnel.log`.
