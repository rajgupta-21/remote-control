# Admin portal: test review of the design

Date: 2026-12-27
Reviewed: `docs/superpowers/specs/2026-12-27-admin-portal-design.md` (draft)
Method: read the spec, then read the real code it will touch (`server.ts`, `awake.ts`, `tunnel.ts`, `stats.ts`, `usage.ts`, `pair.ts`, `config.ts`, `authguard.ts`, `eventlog.ts`, `supervise.ts`, `boardweb.ts`, `platform/*`, `bin/rc.ts`, `constants/index.ts`, `types/index.ts`), the test conventions in `daemon/test/`, and the `docs/setup.md` troubleshooting table.
Read-only review. I did not start or stop anything, did not touch port 7420 or any tunnel, and did not run `npm test` (several existing tests start servers and I could not prove none of them use 7420, so I skipped it). The only non-source files I read were `~/.remote-control/daemon.log`, `tunnel.json` and `config.json`. I only counted matches in them; I did not print any secret.

How to read the verdicts: **TRUE** = the code does what the spec says. **FALSE** = the spec says something the code contradicts. **MISSING** = the spec depends on data or behavior that does not exist yet (so it is new work, and new state to test).

---

## 1. Gaps and contradictions

### 1.1 Claims in the spec checked against the code

| # | Spec claim | Verdict | What the code really does (file) |
|---|---|---|---|
| 1 | One `node:http` server on `127.0.0.1:<port>`; routes are `/healthz`, `POST /hook/<uuid>`, MCP path, WS upgrade `/v1`; all else 404 | TRUE | `server.ts` ~937-951 (`createServer`), `http.listen(config.port, LOCALHOST)` ~961. Upgrades to any other path get `404` (~955). |
| 2 | Cloudflared forwards to the same port, so any new route is internet-reachable | TRUE | `tunnel.ts` `runTunnel` passes `--url http://127.0.0.1:<port>`. The tunnel's own health check fetches `<public-url>/healthz`, so `/healthz` must stay open to tunnel traffic. |
| 3 | `AuthGuard` counts wrong tokens per IP from `CF-Connecting-IP` via `clientIp()` | TRUE, with a catch | `clientIp()` uses the header only if it is **non-empty after trim**, else falls back to the socket address. An **empty** `CF-Connecting-IP:` header therefore looks like a local client. The portal guard must test for header **presence**, not truthiness. |
| 4 | `pairPayload(config, httpsUrl)` contains the token | TRUE | `pair.ts`: `{v:2, url, token, name, id}`. It needs a tunnel URL. If the tunnel is down there is no payload (see 2.3). |
| 5 | Single-file page pattern exists: `board.html` served by `boardweb.ts` | PARTLY FALSE | `boardweb.ts` only **reads** `daemon/web/board.html` (`boardPage()`). It is sent to the phone through the WebSocket handler `boardPage`, not through an HTTP route. The daemon has **no static file serving over HTTP at all**: no content types, no cache headers, no path-traversal protection. `/admin/assets/*` is new, security-relevant code. |
| 6 | Modules `awake, tunnel, stats, usage, sessions, schedules, containers, eventlog, config, update, knowledge, boards` exist | TRUE | All exist. But most are built inside `startServer()` and are **not reachable from outside it** (see 1.3). |
| 7 | `server.ts` changes by one call | FALSE (under-counted) | The portal needs at least: a call to a factory with deps, client metadata capture in `onConnection`, a change hook (SSE), a rotate-token kick of connected phones, and a cleanup hook in `close()`. Each touches the 1000-line file and the `/v1` path. |
| 8 | `GET /overview`: name, OS, version, uptime, CPU, memory, battery, charging | PARTLY TRUE | `machine()` inside `startServer` builds name/os/version/stats. It is a closure and **not exported**. `RunningServer` exposes only `broadcastMachine()`. `uptimeS` is **computer** uptime (`os.uptime()`; in WSL the VM uptime), not daemon uptime. No daemon start time is recorded (only `process.uptime()`). |
| 9 | Battery and charging | PARTLY TRUE | `stats.ts`: battery is read only on mac (`pmset`) and linux/wsl (`/sys/class/power_supply/BAT*`). **Native Windows has no branch, so no battery.** The read is fire-and-forget (`void this.readBattery()`), so the **first sample has no battery**, and it is cached up to 60 s. `charging` is `status !== 'Discharging'`, so `Unknown` counts as charging. On this WSL machine `/sys/class/power_supply` has `AC1` and `BAT1`, so WSL works here. |
| 10 | Example text "battery 10%, will sleep at 5%" | MISSING | The "5%" critical level is not in the code. It lives in the Windows power plan (`powercfg ... SUB_BATTERY BATLEVELCRIT`). Either add a reader or the screen must not state a number it does not know. |
| 11 | `stats.sample()` is cheap to call | TRUE, but shared state | CPU % is computed **since the previous call**. If the portal calls `sample()` on its own timer, it changes the deltas the phone dashboard sees. The portal needs its own `StatsSampler` instance or must read the last value. |
| 12 | `GET /awake` returns `awake.status()` with `reason` and `detail` | TRUE | `Awake.status()` returns `{holding, lidProtected, lidWanted, method, reason, detail?, lidTimeoutMin?}`. `reason` is one of `protected, off, idle, refused, timed_out`. |
| 13 | `POST /awake/lid` uses `awake.setLid` and `config` | PARTLY TRUE | The real flow is in the WS handler `setLidProtection` (`server.ts` ~570): validate boolean, `config.lidProtection = on`, `saveConfig(config)`, `awake.setLid(on)`, `broadcastMachine()`. That logic is **not in a reusable function**. Copying it breaks the "no second copy of any logic" goal; extracting it touches `server.ts`. Either way a test must prove the phone and the portal give the same result. |
| 14 | `GET /tunnel`: current address and health | TRUE | `TunnelWatch.status()` returns `{url, healthy}`. |
| 15 | `GET /tunnel`: **last change time** and **address history** | MISSING | `TunnelWatch` keeps only the current value in memory. `tunnel.json` holds `{url, pid, startedAt}` and is overwritten on each new tunnel. `onChange` fires on change but nobody stores it. After a daemon restart the history is gone. History needs a new persisted file (for example `tunnel-history.json`), plus a cap on its size. `daemon.log` does contain `trycloudflare.com` lines (6050 of them today), so history could be rebuilt from the log, but that is fragile (cloudflared prints the URL many times and the log is mixed). |
| 16 | "Warning when the tunnel address changed since a phone last paired" | MISSING (cannot be answered today) | Nothing records pairing. Pairing is only a phone scanning a QR; the daemon first learns of a phone at WS `hello` (token, protocol, lastSeq). There is no device id, no device name, no "paired at". The daemon cannot know which address a phone was paired with. One workable proxy: on WS upgrade through the tunnel the `Host` header **is** the public hostname, so the daemon could record "last phone seen via host X at time T". That is new state and must be designed and tested. As written, the warning cannot be implemented. |
| 17 | `GET /clients`: IP, connected since, last seen | MISSING | `clients` is a plain `Set<WebSocket>` (`server.ts` ~132). `onConnection(ws, ip)` receives `ip` but does not store it. Nothing stores connect time. "Last seen" has no source (`alive` is a local boolean reset by pong). Only authenticated sockets are in the set (added after hello and replay), so a socket that never authenticated is invisible. IP is the phone's public IP from `CF-Connecting-IP` (or `127.0.0.1` for a local test client). New per-socket metadata is needed. |
| 18 | `GET /security`: failed counts, blocked IPs, alarm | PARTLY MISSING | `guard.alarm()` and `guard.blocked(ip)` exist. The `fails` and `blockedUntil` maps are private, so **counts and the list of blocked IPs cannot be read** without changing `authguard.ts`. `RunningServer.guard` is exposed, which helps. |
| 19 | "Reuse `AuthGuard` for failed portal authentication" | Needs a decision | Every local request has IP `127.0.0.1`. Five bad cookies from the browser would block **all** local portal use for an hour (`AUTH_BLOCK_MS`) and add to the 50-failure "someone is guessing" alarm that is also shown on the phone. Decide: separate `AuthGuard` instance for the portal, or no counting for local cookie failures. Test the chosen behavior. |
| 20 | `GET /power-history` | MISSING | No code reads any power history. The only existing PowerShell uses are `awake-windows.ts` (hold script), `ports.ts` (`Get-NetTCPConnection`-style parse) and `update.ts`. |
| 21 | `GET /logs?lines=&level=` | PARTLY FALSE | `daemon.log` is currently 6.3 MB, 43,874 lines, and **has no levels**. It is a mix of `[rc] ...` lines from the daemon, cloudflared lines (`INF/WRN/ERR`, because `supervise` sends both children's stdout and stderr to the same file), and stray text (for example "session title for ...: Command failed"). A `level` filter has no clear meaning. The log is never rotated. `rc status` reads the **whole file** with `readFileSync` and then slices (`bin/rc.ts` ~128); the portal must not copy that. When `rc start` runs in a terminal (no supervise), the file may be empty or absent. |
| 22 | "No secrets in logs" | TRUE today | I counted: the real token appears 0 times in `daemon.log` and `tunnel.log`. Note: 573 lines contain a 64-hex string (cloudflared `Checksum`). A "redact any 64-hex" filter would hit false positives; redact by comparing with the actual token instead. |
| 23 | SSE "pushes a snapshot when something changes" | MISSING (no change sources) | `Awake` has no events (state is polled with `status()`). `AuthGuard` has none. The client set has none. `TunnelWatch.onChange` exists but is a single callback already used by `rc.ts` to call `broadcastMachine`. `broadcastMachine()` is called after tunnel change and lid change, so it is a natural single hook. But the stats timer only broadcasts **while a phone is connected** (`clients.size > 0`, `server.ts` ~164), so with no phone the portal gets no live CPU or battery unless it runs its own timer. |
| 24 | Rotate token "disconnects every phone" | MISSING | `tokenOk(msg.token, config.token)` reads the live `config.token`, so changing the in-memory value stops **new** logins. **Already-connected phones stay connected** (the check is only at hello). Disconnect requires closing every socket in `clients`, which only `startServer` can do. Also `saveConfig` can throw (disk full, permissions); the order must be: write file first, then change memory, else memory and file disagree. |
| 25 | Config switch `adminPortal` (default true) | MISSING, and risky | `loadConfig()` copies only known fields. An unknown `adminPortal` key is dropped on read, and the next `saveConfig` (lid switch from the phone, for example) deletes it from the file. The `Config` type and `loadConfig` must be changed. `loadConfig` also calls `JSON.parse` with no try/catch (see 2.6). |
| 26 | Daemon change "Restarting the daemon cuts rc connections" | TRUE | `rc start` -> `stop(75)` -> supervisor restarts with backoff `[1 s, 5 s, 30 s]`, reset after 60 s stable (`constants/index.ts`). So the portal can be offline for 1-30+ s after a crash loop. |
| 27 | "Failing requests get 404 so existence is not revealed" vs. "session cookie per daemon start" | CONTRADICTION | After a daemon restart the cookie and CSRF token are invalid. If a stale tab gets 404 for everything it cannot tell "daemon restarted, reload the page" from "I am not local". The spec must say what an **authenticated-local-but-stale-session** request gets (suggest: 401 with a small JSON body, only after the local-only checks pass; keep 404 for the local-only failures). |
| 28 | "Pairing QR or token never in a URL, log or history" with a "copy link" button | CONTRADICTION (unclear) | If "link" means a URL containing the payload, the token ends up in the clipboard, in history and in any app that previews links. Clarify: the copy button copies the raw payload text (as `rc pair` prints it), not a URL. |
| 29 | Session cookie `Path=/admin`, `HttpOnly`, `SameSite=Strict` | OK but incomplete | Cookies are **not isolated by port**. Any other app on `localhost` (a `next dev` on :3000, the `rc update` health-check daemon on a spare port) shares the cookie jar. The browser sends the portal cookie to `localhost:3000/admin` and another localhost app can overwrite it ("cookie tossing"). Use a port-specific cookie name (for example `rc_admin_<port>`) and keep CSRF as the real defense. |
| 30 | Security headers | MISSING | The spec does not mention `Content-Security-Policy`, `X-Frame-Options`/`frame-ancestors 'none'` (a hostile page could frame the portal and click "turn off lid protection"), `X-Content-Type-Options: nosniff`, or `Cache-Control: no-store` on `/pairing` (token and QR must not sit in browser cache or bfcache). |
| 31 | Local-only rule: reject if `CF-Connecting-IP` present, `remoteAddress` loopback, `Host` is `localhost:<port>` or `127.0.0.1:<port>` | TRUE as a design, with test traps | See the negative matrix in 3.4. Notes: (a) the listener is IPv4-only (`127.0.0.1`), so `::1` can never appear as `remoteAddress`; the spec's `::1` is dead code but harmless; accept `::ffff:127.0.0.1` too. (b) The `<port>` in the Host check must be the **real listening port** (`srv.port`), not `config.port`, because tests use `port: 0`. (c) Through the tunnel the `Host` is `*.trycloudflare.com`, so the Host check alone already blocks tunnel traffic; the two checks are independent layers, so test each one alone. (d) Cloudflare also adds `cf-ray`, `cf-visitor`, `x-forwarded-for`, `cdn-loop`; consider rejecting on any of them as a third layer. |
| 32 | Request router handles `/admin` "before the 404 fallback" | TRUE, but check order | The handler order in `createServer` is `/healthz`, `/hook`, MCP, then 404. Admin must not shadow these, and a request to `/healthz` through the tunnel must still return `ok` (tunnel health depends on it). |
| 33 | QR: write an SVG renderer from the QR matrix; `qrcode-terminal` is text only | TRUE, with risks | `node_modules/qrcode-terminal/vendor/QRCode/*` contains the encoder, but it is a deep import, not a public API (fragile). That library is also known for mishandling non-ASCII bytes (it uses `charCodeAt`), and the payload includes the computer **name**. A name like "Raj's laptop" with a curly quote or an accent may scan differently in the SVG than in the terminal. Needs a test with a non-ASCII name and a real phone scan. Payload is ~250 bytes, so QR version ~10-11, ~60x60 modules: fine for SVG. |
| 34 | `powershell.exe` takes about a second | OPTIMISTIC | `Get-WinEvent` cold start is often 2-5 s on a laptop, longer on battery or under load. `runOut` (`platform/index.ts`) has **no timeout** and Node's default `maxBuffer` is 1 MB: a large `pmset -g log` or unfiltered event query **kills the child and returns `code 1` with truncated stdout**. Both need to be handled by the new function (own `execFile` with `timeout` and a larger `maxBuffer`, or an extension of `runOut`). |
| 35 | Windows events 42 / 1 / 524 / 187 | UNVERIFIED | Event IDs are only meaningful with their **provider**: for example ID 1 exists in many providers (Kernel-General uses 1 for a time change; Power-Troubleshooter uses 1 for wake). The spec lists IDs without providers. Also I could not confirm the meaning of 524 and 187 from the code; confirm them from the 2026-12-27 diagnosis evidence before writing the parser. Parse event **properties**, not the localized message text. |
| 36 | `runOut` can tell why a command failed | FALSE | On ENOENT (no `powershell.exe`, interop off) `err.code` is the string `'ENOENT'`, so `runOut` returns `code: 1`, the same as "ran and failed". The awake `RunOut` type has no `stderr`. The Power screen cannot say "interop is down" vs "access denied" without a new result shape. |
| 37 | Existing platform split is the place for per-OS code | TRUE | `platform/index.ts` + `awake-*.ts`/`service-*.ts` use injected `runOut` and `spawn`. Tests inject fakes. `powerlog` should follow this (injected `runOut`, per-OS parser exported and tested with saved text). |
| 38 | "No new dependency", "no build step" | TRUE | `package.json` has `ws`, `zod`, MCP SDK, `qrcode-terminal`. |
| 39 | `handleAdmin(req, res)` signature | INSUFFICIENT | The handler needs `config`, `awake`, `tunnel`, `guard`, client list, `sessions`, `deps.os`, clock and file paths. Without deps injection it cannot be unit tested with the fakes the spec asks for. Use a factory `createAdmin(deps)` returning `handle(req,res)` and `close()`. |

### 1.2 Behavior the spec does not describe (each needs a decision, then a test)

| Situation | What the code does today | What the spec says | Gap |
|---|---|---|---|
| **Daemon restarts** (update, crash, `rc supervise` loop) | `close()` calls `http.closeAllConnections()`, so SSE ends. Supervisor restarts in 1/5/30 s. | A banner and auto reconnect | New session cookie and CSRF per start, so the reconnected tab is unauthenticated (item 27). Define the "session expired, reload" path. SSE needs `retry:` and a "last event id" or full snapshot on reconnect. |
| **Tunnel address changes** | `TunnelWatch.refresh` sees a new `url`, calls `onChange`, which calls `broadcastMachine`. `TunnelStatus` is `{url, healthy}`. After cloudflared restarts the address changes (this happened on 2026-12-07, 12-09 and 12-27 in `daemon.log`). | "Address-changed warning" | No stored previous address, no timestamp (items 15, 16). The `url` is `null` for up to one 60 s poll (`TUNNEL_HEALTH_MS`) after cloudflared restarts. Pairing screen must handle `url = null` (no QR) and `healthy = false` (QR shown but warn). QR on screen must update itself when the address changes, or a user scans a dead QR. |
| **Laptop sleeps / wakes** | Process is frozen. On wake, timers fire late. `Awake` and the tunnel recover on their own. WSL's clock can jump or drift after wake. | Power timeline from Windows log | The daemon can detect its own freeze without PowerShell: a heartbeat timer that fires more than N s late means "suspended". Good fallback when `powershell.exe` is unavailable. The SSE socket is usually half-dead after wake; the browser may not notice for a long time. The page needs a client-side watchdog (no message for ~2x heartbeat -> treat as disconnected and reconnect). Timestamps: ask PowerShell for UTC (`ToUniversalTime().ToString('o')`), never local text. |
| **WSL interop down** (`[interop] enabled=false`, `appendWindowsPath=false`, Windows side not ready at boot) | `Awake` already copes: `engage` returns `refused` with a detail and retries with backoff (60 s up to 10 min). `detectOs` says `wsl` if `WSL_DISTRO_NAME` is set **or** the `WSLInterop` file exists, so it can say `wsl` while interop is off. | "Best effort, the screen says why" | Needs a result type that separates "binary missing" / "timeout" / "non-zero exit" / "parse failed". The screen must show the **reason** and keep Overview working. Optionally try the absolute path `/mnt/c/Windows/System32/WindowsPowerShell/v1.0/powershell.exe` when the bare name is not found. |
| **PowerShell slow or missing** | `awake-windows.ts` spawns a long-lived holder; `runOut` for `powercfg.exe` has no timeout. | 60 s cache, load only when Power screen opens | A hung `powershell.exe` blocks the request and stacks up processes if the user presses refresh. Need: timeout (suggest 10 s), one in-flight call at a time (coalesce), kill on timeout, cache errors for a short time too (so a failing call is not repeated every click). |
| **Port 7420 busy** | `startServer` rejects on `EADDRINUSE`; `rc start` crashes; supervisor retries with backoff. The portal cannot show anything because it is the thing that did not start. | Not mentioned | Only a terminal / `daemon.log` message exists. Test that the error is clear. Also: on Windows+WSL, a Windows program already on 7420 can capture `localhost:7420` and the browser reaches **that app, not rc**. Document and add a manual test. `rc update` starts a health-check daemon on a spare port (`RC_HEALTH_CHECK=1`); the portal there must be inert (no awake, no tunnel). |
| **`config.json` unreadable or invalid** | `loadConfig()` calls `JSON.parse` with no guard, so the daemon **fails to start**. If it becomes unreadable while running, only `saveConfig` (lid switch, rotate token) throws. | "config.json unreadable" is a listed risk class | Startup: not a portal issue but should give a clear message. While running: `POST /awake/lid` and `/pairing/rotate` must return a clear error and leave memory and file consistent. Also note `saveConfig` drops unknown keys (item 25). |
| **Another local user or process** | Any process on the computer (and any Windows process through WSL forwarding) can open `/admin` and get a cookie and the QR. | "Local-only" | This is an accepted limit of "local-only", but the spec should say so. It matters on a shared PC. Add to the manual test: open the portal from a second Windows user session if available. |
| **WSL localhost forwarding sends non-loopback source** | With classic NAT forwarding, connections from Windows usually arrive at WSL as `127.0.0.1`. In some setups (mirrored mode, firewall, `wslrelay` variants) the source can be the gateway address `172.x.x.1`. | Requires loopback `remoteAddress` | If the source is not loopback the portal 404s for the real user. Needs a manual test on this exact machine (see 3.5). |
| **Several tabs** | Not mentioned | One SSE stream per page | Browsers allow ~6 HTTP/1.1 connections per host:port. 6 tabs with SSE leave nothing for normal requests. Cap SSE connections server-side (suggest 10) and share a stream across tabs (`BroadcastChannel`), or document the limit. |

### 1.3 Data the portal needs that no module exposes today

| Needed | Where it lives now | Work required |
|---|---|---|
| Machine snapshot (`machine()`) | closure in `startServer` | export or pass into `createAdmin` |
| Connected phones list | `clients: Set<WebSocket>` (local) | add `Map<ws, {ip, since, lastSeen, host}>` |
| Last seen per phone | nowhere | update on message/pong |
| Failed-token counts, blocked IPs | private maps in `AuthGuard` | add read-only accessors |
| Address history, last change | nowhere | new persisted file |
| Last paired / address a phone used | nowhere | new state (or drop the warning) |
| Power history | nowhere | new `powerlog.ts` per OS |
| Daemon start time | nowhere | record in `startServer` |
| Lid change logic | WS handler `setLidProtection` | extract a shared function |
| Token rotate + disconnect all | `config` + `wss.clients` | new function in `server.ts` |
| Log tail without levels | `daemon.log` text | define "level" as a text heuristic, or drop the filter |
| `adminPortal` flag | not in `Config` | extend type + `loadConfig` |

---

## 2. Failure modes per screen

States each screen must show: **loading**, **empty**, **error** (what failed and why), **disconnected** (SSE down), and **stale** (data older than its refresh period). The spec lists only the first three plus a global banner. The table adds the concrete triggers.

### 2.1 Global behavior (all screens)

| Case | Expected behavior | How to trigger in a test |
|---|---|---|
| SSE drops (daemon restart) | Banner "Daemon restarting / disconnected" within ~1 heartbeat. Last data stays visible but is marked stale (grey, with "as of hh:mm:ss"). Auto reconnect with backoff, no hammering. | Kill the SSE socket from the test server; close the test server and boot a new one on the same port. |
| SSE reconnects | Banner clears; a **full snapshot** arrives first; any action buttons re-enable. No duplicated timeline rows. | Reconnect and compare DOM or API state. |
| SSE half-open (after sleep) | Client watchdog: no event for ~35 s (2x15 s + margin) means disconnected, force reconnect. | Stop writing on the server without closing the socket. |
| Session expired after daemon restart | Page says "Session expired, reload" (not a blank page, not an infinite spinner). | Boot a new server; reuse old cookie. |
| Stale data | Each card shows its own "updated" time; battery can be 60 s old by design. | Fake clock. |
| SSE connection cap reached | Clear message, not a hang. | Open cap+1 streams. |
| API returns non-JSON or 5xx | Card-level error with a Retry button; other cards unaffected. | Fake module throws. |
| Untrusted text (computer name, log lines, session titles) | Shown as text, never as HTML. | Name `<img src=x onerror=alert(1)>` and a log line with `</script>`. |
| Browser has JavaScript errors | Visible fallback message, not a blank page. | Manual. |

### 2.2 Overview

| State | Trigger | Expected |
|---|---|---|
| Loading | first fetch pending | skeleton cards, no "0%" values |
| Empty | no phones connected | "No phones connected" card, not an error |
| Error | one source throws (for example `stats`) | that card shows "Couldn't read X: reason"; other cards fine |
| Disconnected | SSE down | banner; cards stale |
| Daemon card | after restart | uptime resets; shows version string (`package` + optional `commit`) |
| Tunnel card | `url null` | "Tunnel not running" with `rc status` hint (from setup.md) |
| Tunnel card | `url` set, `healthy false` | "Address known but not reachable yet" (cloudflared restarting, or computer offline) |
| Keep-awake card | `reason` = `protected / off / idle / refused / timed_out` | five distinct plain-words messages; `refused` shows `detail`; `timed_out` explains the timeout |
| Keep-awake card | `method null` | "Keeping awake isn't supported on this computer" (from `awake.ts`) |
| Battery card | no battery (desktop, native Windows, first sample) | "No battery information", not "0%" and not hidden errors |
| Battery card | low and not charging | cause sentence; do not invent the "sleeps at 5%" number |
| Alarm | `guard.alarm()` true | visible warning, links to Connection screen |

### 2.3 Pair a phone

| State | Trigger | Expected |
|---|---|---|
| Loading | fetching `/pairing` | placeholder box of the same size (no layout jump) |
| Empty | tunnel `url null` | no QR; text "Tunnel isn't up yet" with the cause and `rc status`/`rc install` hint (same wording as `rc pair`) |
| Error | `pairPayload` or QR render throws | error text, no partial QR |
| Warning | tunnel `healthy false` | QR shown but marked "address not reachable yet" |
| Address changed | `url` differs from the one shown | QR **replaces itself live** and shows "the address changed, scan again" |
| Rotate token | confirm dialog, then success | old QR disappears, phones disconnected, new QR shown |
| Rotate token | `saveConfig` fails | error shown; old token still valid in memory and in file; QR unchanged |
| Rotate token | CSRF missing or wrong | 4xx, nothing changed |
| Copy | button pressed | clipboard has the raw payload, not a URL; confirmation shown; browser denies clipboard (http, permissions) -> fallback "select and copy" |
| Disconnected | SSE down | QR is still displayed but marked "may be out of date" (the address could have changed while disconnected) |
| Sensitive | page leaves the screen | QR cleared from the DOM when the tab is hidden for a long time (optional); `Cache-Control: no-store` |

### 2.4 Connection

| State | Trigger | Expected |
|---|---|---|
| Loading | first fetch | skeleton |
| Empty | no phones | "No phone is connected right now" |
| Empty | no address history yet | "No address changes recorded since <date>" (history starts when the feature ships) |
| Error | history file unreadable or corrupt | screen works with current address; note says history is unavailable |
| Phones list | phone connects / disconnects | row appears / disappears via SSE without reload |
| Phones list | many connects (reconnect storm) | no duplicate rows for the same socket |
| Failed attempts | none | "No failed attempts" |
| Failed attempts | IP blocked | IP, count, and "blocked until" time |
| Failed attempts | alarm | red banner; text from `bin/rc.ts` ("Many wrong pairing codes...") is reused, not re-invented |
| Stale | disconnected | list is greyed; no "connected" claim |

### 2.5 Power

| State | Trigger | Expected |
|---|---|---|
| Loading | `powershell.exe` running (1-5 s) | spinner on the **timeline only**; keep-awake card shows immediately (it needs no PowerShell) |
| Empty | no sleep/wake events in range | "No sleeps or wakes recorded in the last N days" |
| Error: command missing | `ENOENT` | "Windows tools not reachable from WSL (interop off?)", with the fix hint |
| Error: timeout | > timeout | "Windows took too long to answer"; offers Retry; no stacked processes |
| Error: output too large | exceeds `maxBuffer` | "Too much data"; the query limit is lowered (see 4) |
| Error: parse failure | unexpected text | "Couldn't read the result" and a small raw sample in debug mode only |
| Error: no permission | journal not readable (Linux) | "Your user can't read the system journal (add to `systemd-journal`)" |
| Error: not available | WSL without Windows host, or unsupported OS | clear "not available here" |
| Keep-awake | `refused` + detail | the detail text is shown as is (from `engage`) |
| Lid switch | confirm required to turn **off** | confirm dialog; after confirm the state changes via SSE; failure shows reason |
| Stale | cached 60 s | "as of hh:mm"; Refresh respects cooldown |
| Own freeze detection | heartbeat gap | "rc was paused from A to B (computer asleep)" when PowerShell is unavailable |

---

## 3. Test plan

Conventions found in `daemon/test/` (the plan follows them):
- Runner: `node --test` with `node:test` and `node:assert/strict`; files `daemon/test/<module>.test.ts`; imports use `../src/x.ts` with the `.ts` extension. Command: `npm test` (reporter `dot`), `npm run typecheck`.
- Titles are plain sentences, often with the number or rule in them (for example "5 failures from one IP block it; other IPs are unaffected").
- Fakes are injected by hand: `runOut`, `spawn`, `fetchFn`, a `clock()` object `{now, add}`; no mocking library. Examples: `awake-windows.test.ts` (fake `runOut` and fake `spawn` as `EventEmitter`), `tunnel.test.ts` (`fetchFn`, fake `spawn` with `PassThrough`), `authguard.test.ts` (clock).
- Temp folders: `tempHome()` / `tempDir('rc-...-')` from `helpers.ts`. A new prefix must be added to `TEMP_PREFIXES` (a test checks it).
- Server tests: `boot()` helper with `port: 0`, then `fetch('http://127.0.0.1:' + srv.port ...)` and `ws` for sockets; `cleanups` array closed in `after`. This is safe: it never uses 7420.
- **Never** let a test use the real `~/.remote-control` (always `tempHome()`), real `powershell.exe`, real cloudflared, or port 7420/7421.

### 3.1 Unit tests (new files under `daemon/test/`)

**`admin-guard.test.ts`** (pure, no sockets: fake `IncomingMessage` objects with `headers` and `socket.remoteAddress`)
1. loopback request with `Host: localhost:<port>` is allowed
2. `Host: 127.0.0.1:<port>` is allowed
3. request with `CF-Connecting-IP` is rejected, even from loopback with a good Host
4. request with an **empty** `CF-Connecting-IP:` header is rejected (presence, not value)
5. header name in any letter case is rejected (`cf-connecting-ip`, `Cf-Connecting-Ip`)
6. duplicated `CF-Connecting-IP` headers are rejected
7. request with `cf-ray` or `x-forwarded-for` and no `CF-Connecting-IP` is rejected (if the third layer is adopted)
8. non-loopback `remoteAddress` (`10.0.0.5`, `172.20.0.1`, `::ffff:10.0.0.5`) is rejected
9. `::ffff:127.0.0.1` and `127.0.0.1` are accepted; `undefined` remoteAddress is rejected
10. wrong Host values are rejected (list in 3.4)
11. Host port must equal the listening port, not just any port
12. each rejection returns the same result type so the router answers an identical `404`
13. guard does not read or log the token (spy on `console.error/log`)
14. cookie is created with `HttpOnly`, `SameSite=Strict`, `Path=/admin`, and a port-specific name; value has >= 128 bits (32 hex chars) and differs per `createAdmin` call
15. cookie compare is constant-time and rejects a wrong length value without throwing
16. CSRF token is required on `POST`, `PUT`, `DELETE`; not required on `GET`
17. CSRF wrong, empty, or from a previous daemon start is rejected
18. `Origin` present and not equal to `http://localhost:<port>` / `http://127.0.0.1:<port>` is rejected
19. `Origin: null` is rejected
20. `Origin` missing on a write: behavior is the documented one (decide: reject)
21. `Origin` host is case-insensitive but port and scheme must match
22. a stale session (cookie from previous start) gets the "session expired" result, not a crash
23. local failures do not touch the phone `AuthGuard` (or do exactly what the spec decides, see 1.1 item 19)

**`admin-api.test.ts`** (fake `awake`, `tunnel`, `stats`, `config`, `guard`, `clients`)
1. `/overview` returns name, os, version, and uptime from the fakes; missing battery is `undefined`, not `0`
2. `/overview` does not call `StatsSampler.sample()` of the phone sampler (own instance)
3. `/awake` returns exactly `awake.status()` for each reason (`protected, off, idle, refused, timed_out`)
4. `POST /awake/lid` calls `awake.setLid`, saves config, and calls `broadcastMachine` (same effect as the WS handler)
5. `POST /awake/lid` with a non-boolean body returns 400 and changes nothing
6. `/tunnel` returns url, healthy, last change time, history (newest first, capped)
7. `/tunnel` with `url null` returns an explicit "down" shape, not an exception
8. `/pairing` returns payload, SVG and readable address; payload equals `pairPayload(config, url)`
9. `/pairing` with no tunnel url returns the "tunnel down" shape (no QR)
10. `/pairing` response has `Cache-Control: no-store`
11. `POST /pairing/rotate` writes the file **before** changing memory; on `saveConfig` throw, token unchanged
12. `POST /pairing/rotate` closes every authenticated phone socket and returns the count
13. `POST /pairing/rotate` result is never written to the console or log
14. `/clients` returns ip, connectedSince, lastSeen per phone; empty list is `[]`
15. `/security` returns counts, blocked IPs with time left, alarm flag
16. `/logs?lines=0`, `lines=-1`, `lines=abc`, `lines=1e9` are rejected or clamped
17. `/logs` unknown `level` is rejected
18. unknown path returns 404 JSON; wrong method returns 405 with `Allow`
19. any module throwing gives a 500 JSON with a short message, no stack trace
20. responses carry `X-Content-Type-Options: nosniff` and the CSP / frame headers

**`admin-events.test.ts`** (fake clock, fake response object collecting writes)
1. a new SSE client first receives a full snapshot
2. heartbeat comment is written every 15 s (fake timers)
3. a change (tunnel url, awake reason, client joins) is pushed once, not twice
4. changes inside one tick are coalesced (rate cap, for example max 1 snapshot per 250 ms)
5. a client that closes is removed and its timers are cleared (count timers before and after)
6. `res.write` backpressure: a slow client is dropped after a size or time limit
7. more than the connection cap gets `503` with a message
8. `close()` ends all streams and clears the heartbeat
9. snapshot never contains the token or the pairing payload (SSE is a different channel from `/pairing`)
10. event ids and `retry:` field are present

**`admin-static.test.ts`**
1. `/admin` serves `index.html` with `text/html; charset=utf-8`
2. `/admin/assets/app.js` has the JS content type; `style.css` the CSS one
3. `/admin/assets/../../src/config.ts`, `%2e%2e%2f`, `..%5c`, `%00`, double-encoded: all 404
4. a symlink inside `web/admin` pointing outside is not followed
5. missing file is 404; directory request is 404
6. files are read from `daemon/web/admin` only (path built from `DAEMON_DIR`)
7. HEAD works and has no body; unsupported methods get 405

**`powerlog.test.ts`** (parsers are pure functions; the runner is a fake `runOut`)
- Windows parser, Linux parser, macOS parser (see 3.3 for sample inputs)
1. Windows: sleep (42) and wake (1) events become `{time, kind, reason}` in time order
2. Windows: same Id from another provider is ignored (provider filter)
3. Windows: critical battery (524) produces kind `critical-battery`
4. Windows: localized (non-English) message text still parses (properties used, not text)
5. Windows: empty result gives `[]`, not an error
6. Windows: single event (PowerShell returns an object, not an array) still parses
7. Windows: timestamps are UTC ISO strings and sorted correctly across a day boundary and a DST change
8. Linux: logind `Lid closed`, `Suspending...`, `System resumed` lines parse
9. Linux: "No journal files were opened due to insufficient permissions" gives `error: 'no-permission'`
10. macOS: `pmset -g log` `Sleep`, `Wake`, `DarkWake` lines parse; `DarkWake` is not shown as a user wake
11. runner: `ENOENT` gives `error: 'unavailable'`
12. runner: timeout gives `error: 'timeout'` and kills the child
13. runner: stdout over the buffer limit gives `error: 'too-large'`
14. runner: non-zero exit gives `error: 'failed'` with a one-line reason
15. runner: garbage output gives `error: 'parse'` and does not throw
16. cache: second call within 60 s does not run the command; after 60 s it does
17. cache: concurrent calls share one run (one fake process)
18. cache: a failure is cached briefly (for example 10 s)
19. OS selection: `wsl` and `windows` use PowerShell, `mac` uses `pmset`, `linux` uses `journalctl` (same style as `platform-index.test.ts`)

**`admin-tunnel-history.test.ts`** (if the history file is adopted)
1. a new url is appended with a timestamp; the same url twice is stored once
2. the history is capped (for example 50 entries)
3. history survives a restart (read back from a `tempHome()` file)
4. corrupt or missing file gives an empty history and does not throw
5. file contains no token

**`admin-clients.test.ts`** (extra metadata in `server.ts`)
1. connected phone shows ip from `CF-Connecting-IP`
2. `connectedSince` is set at hello success, not at socket open
3. `lastSeen` moves on message and pong
4. entry is removed on close and on error
5. unauthenticated socket never appears

**Changes to existing test files**
- `authguard.test.ts`: add tests for the new read-only accessors (counts, blocked list, time left).
- `config.test.ts`: `adminPortal` survives load and save; unknown keys are kept (or the documented behavior); `loadConfig` on invalid JSON gives a clear error.
- `helpers.test.ts` / `helpers.ts`: add any new temp prefix to `TEMP_PREFIXES`.
- `tunnel.test.ts`: `onChange` is called with the new url (feeds history).

### 3.2 Integration tests against `server.ts`

New file `daemon/test/admin-server.test.ts`, using the same `boot()` pattern as `server.test.ts` (`port: 0`, `tempHome()`, fake `awake`, fake `tunnel`). **No test touches port 7420.**

Helper: `rawRequest(port, {method, path, headers})` using `node:http` directly, because `fetch` (undici) will not let a test send an arbitrary `Host` header or a forbidden header. This matters for the bad-Host tests.

| # | Test title | Request | Expect |
|---|---|---|---|
| 1 | local request to /admin gets the page and a session cookie | `GET /admin`, `Host: 127.0.0.1:<port>` | 200 `text/html`, `Set-Cookie` with `HttpOnly; SameSite=Strict; Path=/admin` |
| 2 | page does not contain the raw daemon token | same | body has no 64-hex string equal to `config.token` |
| 3 | tunnel-style request gets 404 on every /admin path | every path in the list below with `CF-Connecting-IP: 1.2.3.4` and Host `x.trycloudflare.com` | 404, empty body, **no** `Set-Cookie`, same headers as `GET /nothing` |
| 4 | tunnel header alone is enough | good Host + loopback + `CF-Connecting-IP` | 404 |
| 5 | bad Host alone is enough | no CF header + `Host: evil.com:<port>` | 404 |
| 6 | 404 for a blocked request is byte-identical to the normal 404 | compare raw response of `/admin` (blocked) and `/zzz` | same status line, same headers (except `Date`), same body |
| 7 | `/v1` still works with and without the tunnel header | WS hello with a good token, with `CF-Connecting-IP` header | hello ok, same as before the portal existed |
| 8 | `/healthz` still answers `ok` through a tunnel-style request | `CF-Connecting-IP` + trycloudflare Host | 200 `ok` |
| 9 | `/hook/<uuid>` and the MCP path are unchanged | existing tests keep passing | no change |
| 10 | WebSocket upgrade to `/admin/events` gets 404 | WS client | 404 |
| 11 | POST without CSRF is rejected | `POST /admin/api/awake/lid` with cookie only | 403, config unchanged (read config file) |
| 12 | POST with CSRF but a foreign Origin is rejected | `Origin: http://evil.com` | 403 |
| 13 | POST with a CSRF token from another server instance is rejected | token from server A on server B | 403 |
| 14 | POST with good cookie, CSRF and Origin works | toggle lid | 200; `config.json` has `lidProtection` changed; fake `awake.setLid` called |
| 15 | GET `/admin/api/pairing` without cookie is rejected | no cookie | 401 or 404 as the spec decides, with no payload |
| 16 | GET `/admin/api/pairing` with cookie returns a payload that decodes to the same `pairPayload` | cookie | JSON equals `pairPayload(config, fakeTunnel.url)` |
| 17 | rotate token disconnects a connected phone | WS hello, then `POST /pairing/rotate` | WS closes; a new hello with the old token gets `unauthorized`; new token works |
| 18 | rotate token with `config.json` made read-only | `chmod 400` the temp file | error; old token still works |
| 19 | SSE: first message is a snapshot | `GET /admin/events` with cookie | `content-type: text/event-stream`, first event within 1 s |
| 20 | SSE: heartbeat arrives (use a short test interval) | wait | comment line seen |
| 21 | SSE: tunnel change is pushed | change fake tunnel url, call `srv.broadcastMachine()` | event with the new url |
| 22 | SSE: no cookie or tunnel header gets 404 and the socket is closed | | closed |
| 23 | SSE: `srv.close()` completes while a stream is open | | resolves within 2 s; no open handles |
| 24 | SSE: client disconnect releases its timers | open and abort 50 streams | server timer count back to baseline |
| 25 | SSE: connection cap | open cap + 1 | last gets 503 |
| 26 | `adminPortal: false` | boot with config switch off | every `/admin` path 404, `/v1` fine |
| 27 | path tricks | `/admin/../healthz`, `//admin`, `/ADMIN`, `/admin%2Fapi`, `/admin/api/../..`, `/admin;x`, `/admin?x=1` | defined result each; never a file outside `web/admin` |
| 28 | huge or slow request body to a POST | 10 MB body; slow loris | 413 / timeout; server still serves `/healthz` |
| 29 | HTTP/1.0 request with no Host | raw | 404 |
| 30 | absolute-form request line `GET http://localhost:<port>/admin` with a wrong Host header | raw | 404 |
| 31 | repeated bad cookies do not lock out the real browser (or do, as decided in 1.1 item 19) | 6 bad cookies then a good one | documented behavior |
| 32 | a client with a `CF-Connecting-IP` that is `blocked` in `AuthGuard` gets the same 404 (not 429) on /admin | | 404 |

Paths for test 3 (loop over all of them, any method): `/admin`, `/admin/`, `/admin/index.html`, `/admin/assets/app.js`, `/admin/assets/style.css`, and every `/admin/api/*` from the spec (`overview, awake, awake/lid, tunnel, pairing, pairing/rotate, clients, security, power-history, logs, sessions, usage`), `/admin/events`.
Keep this list in **one exported constant** (spec: constants folder) and derive the test from the router's route table, so a new route added later is automatically covered. A test should fail if the router has a route that is not in the list.

### 3.3 `powerlog` parsing: sample inputs per OS

Save sample files under `daemon/test/fixtures/powerlog/` (a folder does not exist yet; follow how other tests inline their samples, such as `QUERY` in `awake-windows.test.ts`, and inline short samples as constants; use files only for long ones). **The Windows event ids and providers below must be checked against the real 2026-12-27 evidence before they are frozen; I could not verify them from code.**

**Windows / WSL.** Recommended command shape (UTC, JSON, provider + Id filter, bounded count, one call):

```
powershell.exe -NoProfile -NonInteractive -Command
  "Get-WinEvent -FilterHashtable @{LogName='System'; ProviderName='Microsoft-Windows-Kernel-Power','Microsoft-Windows-Power-Troubleshooter'; Id=42,1,524,187; StartTime=(Get-Date).AddDays(-7)} -MaxEvents 200 |
   Select-Object @{n='t';e={$_.TimeCreated.ToUniversalTime().ToString('o')}},Id,ProviderName,@{n='p';e={$_.Properties|ForEach-Object Value}} |
   ConvertTo-Json -Compress"
```

Sample inputs to test:

| Case | Sample stdout | Expect |
|---|---|---|
| Normal (array) | `[{"t":"2026-12-27T10:15:02.0000000Z","Id":42,"ProviderName":"Microsoft-Windows-Kernel-Power","p":[...]},{"t":"2026-12-27T10:40:11.0000000Z","Id":1,"ProviderName":"Microsoft-Windows-Power-Troubleshooter","p":[...]}]` | one sleep and one wake, sorted |
| Single event | `{"t":"...","Id":42,...}` (object, not array) | one item |
| Empty | empty string, or `null`, or `[]` | `[]` |
| Same Id, other provider | `Id:1, ProviderName:"Microsoft-Windows-Kernel-General"` | ignored |
| Critical battery | `Id:524` | `kind: 'critical-battery'` |
| Unknown Id | `Id:999` | ignored |
| BOM + CRLF | `\uFEFF[...]\r\n` | still parses |
| Non-English | message text in German or Hindi, properties unchanged | same result |
| Truncated JSON | `[{"t":"2026-12-2` | `error: 'parse'` |
| Error text | `Get-WinEvent : No events were found that match the specified selection criteria.` with exit 1 | `[]` (this is "no events", not a failure) |
| Access denied | `Get-WinEvent : Attempted to perform an unauthorized operation.` | `error: 'no-permission'` |
| Huge output | 5 MB of text | `error: 'too-large'` and the query limit is respected |
| Event with sleep reason code | property array with the numeric reason | mapped to plain words; unknown number gives "reason code N" |

**Linux** (`journalctl -u systemd-logind -u systemd-sleep --since "7 days ago" -o short-iso --no-pager`):

```
2026-12-27T10:15:01+0530 host systemd-logind[512]: Lid closed.
2026-12-27T10:15:02+0530 host systemd-logind[512]: Suspending...
2026-12-27T10:40:10+0530 host systemd-logind[512]: Lid opened.
2026-12-27T10:40:11+0530 host systemd[1]: Reached target sleep.target / System resumed.
-- No entries --
No journal files were opened due to insufficient permissions.
```
Expect: suspend/resume pairs with local-time offsets converted to UTC; `-- No entries --` is `[]`; the permission text is `no-permission`; empty stdout is `[]`.

**macOS** (`pmset -g log`, filtered to Sleep/Wake/DarkWake lines):

```
2026-12-27 10:15:02 +0530 Sleep               Entering Sleep state due to 'Clamshell Sleep':TCPKeepAlive=active Using Batt (Charge:12%)
2026-12-27 10:40:11 +0530 Wake                Wake from Normal Sleep [CDNVA] : due to LID/Lid Open
2026-12-27 10:55:00 +0530 DarkWake            DarkWake from Normal Sleep [CDN] : due to EC.LidOpen/Lid Open
```
Expect: reason text taken from `due to '...'`; `DarkWake` marked as background wake or skipped; the `Charge:12%` part may be shown; a 20-60 MB log must hit the size limit, so filter with `grep` equivalent in code or use `pmset -g log` with a bounded read.

### 3.4 Negative-test matrix for the local-only guard

Every row must be tested at **two levels**: the unit level (guard function, `admin-guard.test.ts`) and the server level (raw HTTP, `admin-server.test.ts`). Expected for every row marked "block": status `404`, empty body, no `Set-Cookie`, identical to a request to an unknown path.

| # | Case | Host | CF header | remoteAddress | Expect |
|---|---|---|---|---|---|
| 1 | Normal browser | `localhost:P` | none | 127.0.0.1 | allow |
| 2 | Normal browser, IP form | `127.0.0.1:P` | none | 127.0.0.1 | allow |
| 3 | Real tunnel request | `abc.trycloudflare.com` | `CF-Connecting-IP: 8.8.8.8` | 127.0.0.1 | block |
| 4 | Tunnel header only | `localhost:P` | `CF-Connecting-IP: 8.8.8.8` | 127.0.0.1 | block |
| 5 | Tunnel header, empty value | `localhost:P` | `CF-Connecting-IP:` (empty) | 127.0.0.1 | block |
| 6 | Tunnel header, whitespace value | `localhost:P` | `CF-Connecting-IP:  ` | 127.0.0.1 | block |
| 7 | Header name in odd case | `localhost:P` | `cF-CoNnEcTiNg-iP: 1.1.1.1` | 127.0.0.1 | block |
| 8 | Header sent twice | `localhost:P` | two values | 127.0.0.1 | block |
| 9 | Only `cf-ray` / `x-forwarded-for` | `localhost:P` | other CF headers | 127.0.0.1 | block (if layer adopted) |
| 10 | Host is the tunnel name, no CF header | `abc.trycloudflare.com` | none | 127.0.0.1 | block |
| 11 | DNS rebinding | `evil.example.com:P` | none | 127.0.0.1 | block |
| 12 | Rebinding to a name that resolves to 127.0.0.1 | `127.0.0.1.nip.io:P` | none | 127.0.0.1 | block |
| 13 | Host has wrong port | `localhost:3000` | none | 127.0.0.1 | block |
| 14 | Host has no port | `localhost` | none | 127.0.0.1 | block (unless P is 80) |
| 15 | Host missing (HTTP/1.0) | (none) | none | 127.0.0.1 | block |
| 16 | Host empty | `` | none | 127.0.0.1 | block |
| 17 | Userinfo trick | `localhost:P@evil.com` | none | 127.0.0.1 | block |
| 18 | Suffix trick | `localhost:P.evil.com` | none | 127.0.0.1 | block |
| 19 | Prefix trick | `evillocalhost:P` | none | 127.0.0.1 | block |
| 20 | Trailing dot | `localhost.:P` | none | 127.0.0.1 | block (or allow, but decided and tested) |
| 21 | Uppercase host | `LOCALHOST:P` | none | 127.0.0.1 | allow (hosts are case-insensitive; decide) |
| 22 | IPv6 literal | `[::1]:P` | none | 127.0.0.1 | block (listener is IPv4 only; the user must use `localhost`) |
| 23 | Other loopback address | `127.0.0.2:P` | none | 127.0.0.1 | block |
| 24 | Decimal / hex IP form | `2130706433:P`, `0x7f.1:P` | none | 127.0.0.1 | block |
| 25 | Non-loopback source | `localhost:P` | none | `10.0.0.5` | block |
| 26 | WSL gateway source | `localhost:P` | none | `172.x.x.1` | block (see manual test: confirm real users are not hit by this) |
| 27 | IPv4-mapped loopback | `localhost:P` | none | `::ffff:127.0.0.1` | allow |
| 28 | IPv4-mapped other | `localhost:P` | none | `::ffff:10.0.0.5` | block |
| 29 | `remoteAddress` undefined (socket destroyed) | `localhost:P` | none | undefined | block, no throw |
| 30 | Cross-site write | `localhost:P` | none | 127.0.0.1 | `POST` with `Origin: http://evil.com` -> 403 |
| 31 | Cross-site write, `Origin: null` | `localhost:P` | none | 127.0.0.1 | 403 |
| 32 | Same-origin write, no CSRF | `localhost:P` | none | 127.0.0.1 | 403 |
| 33 | Same-origin write, stale CSRF | `localhost:P` | none | 127.0.0.1 | 403 |
| 34 | Cross-site GET read of pairing | `localhost:P` | none | 127.0.0.1 | needs cookie; `SameSite=Strict` means a foreign page cannot send it; test: no cookie -> no payload |
| 35 | Query-string / path smuggling | `localhost:P` + `CF-Connecting-IP` in the **query** (`?CF-Connecting-IP=1`) | none | 127.0.0.1 | allow (header only) and **no** token in any URL anywhere |
| 36 | Case/encoding of the route | `/Admin`, `/admin%2fapi`, `/admin/%2e%2e/healthz` | | | 404, never a portal response |
| 37 | Method override | `POST` with `X-HTTP-Method-Override: GET` | | | override ignored |
| 38 | WebSocket upgrade to a portal path | upgrade request | | | 404 (existing upgrade handler) |
| 39 | `/v1` WS from a rebinding page | `Host: evil.com:P` | none | 127.0.0.1 | unchanged: still needs a valid token (spec says `/v1` is not changed; record this as a known, accepted behavior) |

Regression guard: a test that reads the router's route table and fails if any `/admin` route is served when the CF header is present (spec risk 1).

### 3.5 Manual and browser tests

Run these by hand on the real machine, **after** the user has restarted rc themselves (spec: "you restart rc yourself"). Do not run any of them against the user's live session without telling them.

**A. Windows browser to WSL localhost (this machine: Windows + WSL2 Ubuntu)**
1. Open `http://localhost:7420/admin` in Edge/Chrome on Windows. Expect the page.
2. Open `http://127.0.0.1:7420/admin`. Expect the page.
3. Open `http://[::1]:7420/admin`. Expect 404 or connection refused; the page should not load. Check the **error text** the user would see.
4. Open `http://<WSL IP>:7420/admin` (the `172.x` address). Expect failure (daemon listens on 127.0.0.1 inside WSL).
5. Open the portal via the public tunnel URL + `/admin`. Expect a plain 404 (page not found). Do this with the tunnel address from `rc status`; this sends one request to the tunnel, so **get the user's OK first**.
6. Check `wsl --status` / `.wslconfig` for `networkingMode`: repeat 1 to 4 under NAT and mirrored mode if the user can switch. Confirm the source address the daemon sees is loopback (a temporary debug log in a test build, not in production).
7. Start a dummy server on Windows port 7420 while rc is stopped, then start rc: check what the user sees and that the daemon log has a clear message.
8. Firefox and a second Windows user: same pages. Record behavior.
9. `wsl --shutdown`, wait, start WSL: the portal comes back by itself after supervise starts (check the time).
10. Sleep the laptop 2 minutes and wake: the page shows "disconnected" then recovers without a manual reload; Power timeline shows the sleep; compare with Windows Event Viewer.

**B. Phone pairing end to end**
1. Open Pair screen; scan the QR with the phone app (Settings, "Scan a new pairing code"). Expect connected; Connection screen lists the phone with its IP and time within a few seconds.
2. Scan the **terminal** QR from `rc pair` and the **portal** QR on the same machine: both must pair. Repeat with a computer name that has a non-ASCII character (for example an accent or curly quote).
3. Copy button: paste into the app's "Enter code instead". Expect success. Check the clipboard contains the payload, not a URL.
4. Rotate token: confirm dialog appears; after confirm the phone is disconnected; old QR no longer works; new QR works.
5. Cloudflared restart (user-driven, for example kill cloudflared; the supervisor starts a new one): the portal shows the new address, the QR changes by itself, the "address changed" warning appears, the old phone shows "Its address changed" (setup.md row 1). Pair again from the portal.
6. Wrong token attempts from a second device: 5 bad tries show in Security; the block time shows.
7. Browser history and cache: after the whole flow, search the browser history and `chrome://cache`-equivalent for the token; expect none. Check that the pairing response is `no-store` in DevTools.
8. Print/screen share is not tested, but the confirm text before showing the QR (if any) is reviewed.

**C. Keep-awake states (match `LidReason`)**
For each, confirm the Overview card, the Power screen and the phone Settings text agree.
1. `protected`: lid switch on, powercfg works. Close the lid for 1 minute with power connected; the phone stays connected.
2. `off`: turn the switch off through the portal (confirm dialog). Phone Settings updates within seconds. Config file changes.
3. `idle`: right after start, before engage finishes.
4. `refused`: simulate by running with interop off (`wsl.conf` change, user-driven) or with a policy-locked laptop; the `detail` text shows ("Windows refused to change the lid action..."). Verify retry 60 s, 2 min, 4 min... visible as "will retry".
5. `timed_out`: set the lid timeout (setting exists: `lidTimeoutMin`), disconnect all phones, wait; portal shows "paused after N minutes without a phone"; connect a phone, it returns to `protected`.
6. Same state changed from the phone and from the portal at the same time: last write wins, no stuck spinner.
7. `method null` (unsupported OS): not testable on this machine; covered by unit test.
8. Lid closed on battery: Wi-Fi may drop (setup.md row 6). The portal after reopening shows the gap.

**D. Failure and recovery**
1. Stop the daemon (user-driven): browser banner appears within ~one heartbeat and later reconnects after the user restarts it; with a new session the page asks to reload.
2. Corrupt `config.json` on a copy of the home (`RC_HOME=/tmp/...`), never on the real one: start the daemon there; read the error message.
3. Make `daemon.log` huge (copy test file in a temp `RC_HOME`) and open the logs screen (Tier 2).
4. Remove `powershell.exe` from `PATH` (`appendWindowsPath=false` in a temp WSL setting, user-driven): Power screen shows the interop message, Overview unaffected.
5. Slow PowerShell: run a CPU stress on Windows; Power screen shows the spinner then timeout, not a hang.
6. Open 8 tabs on the portal: other requests still work (connection cap).
7. XSS: set the computer name to `<img src=x onerror=alert(1)>` in a temp config; no alert, text shown literally.

---

## 4. Performance and resource checks

Run these against a test server on `port: 0` (not the live daemon). Record numbers in the PR; suggested limits are starting points.

| Area | Check | How | Suggested limit |
|---|---|---|---|
| SSE connections | Open 1, 5, 10, 50 streams; measure server RSS, event-loop lag, CPU | script with `fetch` streams | no growth per idle stream above ~50 KB; lag < 50 ms with 10 streams |
| SSE cap | Cap is enforced and reported | open cap+1 | 503 with message |
| SSE leak | Open and close 1,000 streams; heap and handle count return to baseline | `process._getActiveHandles()` count or `--expose-gc` heap diff | no growth |
| SSE fan-out cost | One snapshot to N clients: JSON built **once**, written N times | spy on `JSON.stringify` | 1 stringify per change |
| Snapshot rate | Burst of 100 changes in 1 s sends <= ~4 snapshots | fake clock | coalesced |
| Slow client | Client that never reads | pause the stream | dropped after a limit; server memory flat |
| Backpressure | `res.write` returns false is handled | unit | no unbounded buffer |
| Browser connection limit | 6+ tabs on HTTP/1.1 | manual | other requests not starved |
| Polling by the portal itself | SSE open on an idle daemon: the portal must not start timers that run when **no** portal client is connected | count timers | zero extra timers with no client (stats timer today runs only with phones; do the same) |
| Log tail | `/logs?lines=N` reads from the **end** of the file | test with a 50 MB temp file | read <= N lines or a max byte count (suggest 256 KB), never the whole file; response time < 100 ms |
| Log tail edge cases | file shrinks/rotates between calls; last line without newline; cut inside a UTF-8 character; file missing; file empty | unit | no throw, no broken characters |
| Log size cap | `lines` max (for example 1,000) and response max bytes (for example 512 KB) | unit | clamped |
| Log live tail (Tier 2) | follow mode uses `fs.watch`/polling by offset, one watcher shared | test | no watcher leak |
| Blocking calls | Portal code uses no `readFileSync` of big files and no `execFileSync` on a request path | review + a test with a stalled fake that checks the event loop stays responsive | event-loop lag < 100 ms while a 3 s powershell fake runs |
| `usageDays` | The existing function reads **every** session `.jsonl` synchronously (`readFileSync`) for the window. With many/large sessions this blocks the whole daemon, including phone traffic | measure on the real `~/.remote-control/sessions` size (read-only: count files and bytes only) | cache for 30-60 s; or run only on demand (Tier 2) |
| PowerShell cost | Time one `Get-WinEvent` call (cold, warm, on battery); count processes | manual stopwatch | cold < 5 s; never more than one at a time; not started until the Power screen opens |
| PowerShell storm | Refresh pressed 20 times | unit with fake runner | 1 process |
| PowerShell leak | After timeout the child is killed | fake `kill` called | yes |
| `maxBuffer` | Large output handled | fake 5 MB stdout | clean `too-large` error |
| Memory | Daemon RSS before and after opening the portal and leaving it 1 hour with 2 tabs | manual, `ps -o rss` | growth < ~10 MB |
| Static files | Files are read per request or cached? | decide | cache with mtime check; `boardPage()` reads fresh each call (precedent) |
| Address history file | stays small | unit | capped entries |
| Daemon start time | Adding the portal does not slow `rc start` | time to "listening" line | < +50 ms |
| `/v1` regression | Phone round-trip latency unchanged with 10 portal streams open | existing `server.test.ts` timing or a small script | no measurable change |

---

## 5. Suggested acceptance criteria (Tier 1)

Each criterion is written so a person (or a test) can answer yes or no. IDs help trace tests.

### 5.0 Applies to every screen
- AC-0.1 The portal is reachable at `http://localhost:<port>/admin` and `http://127.0.0.1:<port>/admin` from a Windows browser and from inside WSL.
- AC-0.2 Every request that carries a `CF-Connecting-IP` header (even empty), or has a Host other than the two allowed forms, or a non-loopback source, gets a `404` that is identical to an unknown path. No cookie is set.
- AC-0.3 `/v1`, `/healthz`, `/hook/*`, and the MCP path behave exactly as before, including through the tunnel.
- AC-0.4 Every write call needs the session cookie, a valid CSRF header and a matching `Origin`.
- AC-0.5 The raw daemon token never appears in a URL, a log line, `daemon.log`, a server console line, or a cached response. `/pairing` is `no-store`.
- AC-0.6 Every screen has loading, empty, error, and stale/disconnected states from section 2.
- AC-0.7 When the daemon stops, the page shows the disconnected banner within 35 s and reconnects within 10 s after the daemon is back; if the session is no longer valid the page says so and offers a reload.
- AC-0.8 All text from the computer (names, titles, logs) is shown as text, never as HTML.
- AC-0.9 `npm test` and `npm run typecheck` in `daemon/` pass; the new tests never use port 7420, the real home folder, or the real PowerShell.
- AC-0.10 Turning off `adminPortal` in `config.json` makes every `/admin` path return 404 after a restart, and the setting survives later config saves.
- AC-0.11 The portal works with no build step and no new dependency (or the QR dependency is approved).

### 5.1 Overview
- AC-1.1 Shows daemon (version, daemon uptime), tunnel (address, healthy yes/no), keep-awake (one of 5 reasons in plain words), battery (percent, charging, or "no battery information"), phones (count).
- AC-1.2 A tunnel with `url null` and a tunnel with `healthy false` show **different** messages.
- AC-1.3 Each of the 5 keep-awake reasons shows a distinct sentence; `refused` includes the `detail` text.
- AC-1.4 Any problem card names a cause in plain words and never shows a number the daemon does not know (no invented "5%").
- AC-1.5 A change in tunnel, keep-awake, or phone count appears within 5 s without a reload.
- AC-1.6 One failing data source marks only its own card as an error.
- AC-1.7 Battery shown is no older than ~2 minutes while the page is open, and its age is visible when older than 60 s.
- AC-1.8 Opening the Overview does not change the phone's CPU % reading (own sampler).

### 5.2 Pair a phone
- AC-2.1 The QR scanned from the portal pairs a real phone, and the result is the same as scanning the `rc pair` QR (same payload fields `v, url, token, name, id`).
- AC-2.2 With the tunnel down there is no QR, and the text explains why and what to run.
- AC-2.3 When the tunnel address changes, the QR and readable address update on their own within one tunnel check (~60 s) and an "address changed" notice appears.
- AC-2.4 The copy button puts the payload text (not a URL) on the clipboard, and tells the user when it fails.
- AC-2.5 Rotate token asks for confirmation, then: the new token is saved to `config.json` (mode 0600 kept), every connected phone is disconnected, the old token fails at hello, the new QR works.
- AC-2.6 If saving fails, nothing changes and an error is shown.
- AC-2.7 Token and payload are not in browser history, URL bar, or `daemon.log`.
- AC-2.8 The "changed since last paired" warning is shown **only if** the daemon really records pairing information (see item 16); otherwise this criterion is removed from the first version, so the portal does not claim something it cannot know.

### 5.3 Connection
- AC-3.1 Lists connected phones with IP, connected-since time, and last-seen time; the list updates when a phone connects or disconnects within 5 s.
- AC-3.2 Unauthenticated sockets are not listed.
- AC-3.3 Shows the current tunnel address and health, and the history of addresses with times, newest first, surviving a daemon restart (if history is adopted); otherwise states "history starts now".
- AC-3.4 Shows failed-token counts, blocked IPs with remaining block time, and the alarm state, matching `AuthGuard` (`5` fails in `10 min` block for `1 h`; `50` fails in `1 h` raise the alarm).
- AC-3.5 Empty list and empty history each have their own empty message.

### 5.4 Power
- AC-4.1 Shows the keep-awake state with the same text as Overview and the phone, even when PowerShell is unavailable.
- AC-4.2 Turning the lid switch **off** needs a confirm dialog; the state change and the saved config agree; the phone's Settings reflects it.
- AC-4.3 The sleep/wake timeline loads only when the screen is opened, shows UTC-correct local times, and lists sleep, wake, and critical-battery events with reasons for the last N days.
- AC-4.4 For the 2026-12-27 incident data set (saved sample) the timeline shows the critical-battery sleep and the later wake.
- AC-4.5 Each failure (missing PowerShell, timeout, too large, parse, no permission, unsupported) shows its own plain message, and the rest of the portal keeps working.
- AC-4.6 A refresh within 60 s does not start another command; at most one command runs at a time; a timed-out command is killed.
- AC-4.7 Works on Windows+WSL (primary), and has tested parsers for Linux and macOS.

---

## 6. Summary of the spec edits I recommend before implementation

1. Replace `handleAdmin(req, res)` with a `createAdmin(deps)` factory so it can be tested with fakes (item 39).
2. Decide: portal failures versus `AuthGuard` (item 19), and what a stale session gets (item 27).
3. Test the CF header by **presence**, add the port-specific cookie name, CSP/frame/no-store headers (items 3, 29, 30).
4. List the new state honestly: client metadata, address history, `adminPortal` in `Config`, daemon start time, guard accessors, rotate-and-kick, change events. Remove or redesign "last paired" (items 15 to 18, 24, 25).
5. Specify the power-history runner: provider-qualified event ids, UTC JSON output, timeout, `maxBuffer`, one in-flight call, error kinds (items 34 to 36).
6. Clarify "copy link" (item 28), "level" filter for logs (item 21), and the SSE connection cap (1.2 last row).
7. Do not state the battery "sleeps at 5%" example unless a reader for that value is added (item 10).
