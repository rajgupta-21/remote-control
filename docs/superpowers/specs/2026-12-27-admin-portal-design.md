# Admin portal (web interface for the daemon): design, version 2

Date: 2026-12-27 · Status: version 2, draft for approval · Replaces v1 (kept as `2026-12-27-admin-portal-design.v1-backup.md`)

## What changed since v1

Two reviews (`docs/superpowers/reviews/2026-12-27-admin-portal-security-review.md` and `...-test-review.md`) checked v1 against the real code. They found that v1 would have put a page that shows a remote-shell credential on the same port that the public tunnel reaches, with a login that any local program could pass. Version 2 changes the foundation:

1. The portal runs on **its own loopback-only port** (default 7422). `cloudflared` is never pointed at it, so the tunnel cannot reach it, whatever headers are sent.
2. Login uses a **one-time launch code** from a new command `rc admin`, not a cookie given to whoever asks first.
3. The portal needs **new in-memory state** that the daemon does not keep today (phone list, address history, last phone address, guard counters, change events). v1 assumed all of it existed. Section "New state" lists each piece and where it lives.
4. A **"Why can't my phone connect?" wizard** and other features are added, in tiers.
5. Several bugs in existing code that the portal depends on are fixed in the same work (crash on a bad URL, non-atomic config write, no Origin check on the phone WebSocket).

## Why

Today the daemon (`rc`) has no interface of its own. You start it with `node`/`rc supervise`, and everything else happens in the terminal or on the phone. That makes three things hard:

1. **Understanding what the daemon is doing.** Keep-awake state, tunnel health, connected phones and failed logins are only visible through `rc status` or the phone app.
2. **Diagnosing connection problems.** On 2026-12-27 the phone could not reach the laptop. Finding the cause took manual work in the Windows event log: the laptop slept on critical battery, and the Cloudflare quick tunnel was deleted so its address changed (`daemon.log`: "Cloudflare deleted this tunnel ... run rc pair"). The address also changed on 2026-12-07 and 2026-12-09.
3. **Pairing.** The pairing QR is printed only by `rc pair` in a terminal.

The admin portal is a web page served by the daemon itself, opened in the computer's browser. It shows what the daemon is doing, explains problems in plain words, and pairs a phone by QR code.

**Threat model in one sentence.** The pairing token gives a phone a shell on the computer (terminals, files, git, prompts). The portal can show that token, so treat the portal as a "remote shell credential viewer" and design it like one.

## Facts about the current code (verified by reading it)

- `daemon/src/server.ts` creates one `node:http` server on `127.0.0.1:<config.port>` (default 7420, `startServer`). Handled today: `GET /healthz`, `POST /hook/<uuid>`, the MCP path, and a WebSocket upgrade on `/v1`. Everything else is 404.
- `cloudflared` is started with `--url http://127.0.0.1:<config.port>` (`runTunnel` in `tunnel.ts`). The tunnel health check fetches `<public-url>/healthz`, so `/healthz` must stay open to tunnel traffic.
- Auth is one 64-hex token in `~/.remote-control/config.json`, checked only in the WebSocket `hello` message (`tokenOk(msg.token, config.token)`). After `hello`, a socket is never checked again. `AuthGuard` (`authguard.ts`) counts wrong tokens per client IP (5 fails in 10 min block for 1 hour; 50 fails in 1 hour raise the alarm). `clientIp()` trusts `CF-Connecting-IP` when it is non-empty, else uses the socket address.
- `pairPayload(config, httpsUrl)` in `pair.ts` returns `{v:2, url, token, name, id}` as JSON text. It needs a tunnel URL.
- `TunnelWatch` (`tunnel.ts`) keeps only `{url, healthy}` in memory and calls `onChange` when either changes. `rc.ts` uses that callback to call `server.broadcastMachine()`. Nobody stores the history. `tunnel.json` only holds the current `{url, pid, startedAt}`.
- `clients` in `startServer` is a plain `Set<WebSocket>` of authenticated phones. `onConnection(ws, ip)` receives the IP but does not store it.
- `Awake.status()` returns `{holding, lidProtected, lidWanted, method, reason, detail?, lidTimeoutMin?}` and `reason` is one of `protected | off | idle | refused | timed_out` (`LidReason` in `types/protocol.ts`). `Awake` has no change events.
- The phone's "lid protection" switch is the WebSocket handler `setLidProtection` in `server.ts`: validate boolean, set `config.lidProtection`, `saveConfig`, `awake.setLid`, `broadcastMachine`. That logic is not in a reusable function.
- `StatsSampler.sample()` (`stats.ts`) computes CPU since the **previous call**, so two callers disturb each other. Battery is read only on mac and linux/WSL (`/sys/class/power_supply/BAT*`), asynchronously, so the first sample has no battery. `uptimeS` is the computer's uptime, not the daemon's.
- `saveConfig` (`config.ts`) writes the file directly (not atomic). `loadConfig` copies only known fields (an unknown key such as `adminPortal` would be dropped on the next save) and calls `JSON.parse` with no `try/catch`.
- `boardweb.ts` only reads `daemon/web/board.html` for the phone. **The daemon has no HTTP static-file serving**, so the portal's file serving is new, security-relevant code.
- `daemon.log` has no log levels. It mixes `[rc] ...` lines, cloudflared lines, and stray text. It is not rotated (6.3 MB today). The token does not appear in it today.
- `server.ts` calls `new URL(req.url ?? '/', 'http://x')` without `try/catch` in the request handler (for every method) and in the `upgrade` handler. A request line such as `GET //[` makes it throw, and there is no `uncaughtException` handler, so one request can crash the daemon.
- `PreviewManager.open(port)` (`preview.ts`) accepts any listening port, including 7420. The preview proxy rewrites `Host` to `localhost:<port>` and copies all other headers.
- `AuthGuard` and `clientIp` (`authguard.ts`), `pairPayload`, `waitForDns` and `publicResolve` (`preview.ts`), `Updater.check()` (`update.ts`) all exist and are reused.
- Constants live in `daemon/src/constants/index.ts` (one file). Test temp-folder prefixes must be listed in `TEMP_PREFIXES` in `daemon/test/helpers.ts`.

## Goals

- A local web portal at `http://localhost:<adminPort>/` (default `http://localhost:7422/`), reachable only from the computer.
- Real authentication (launch code), not trust-on-first-open.
- Pair a phone from the browser (QR + copy code), with the QR following the tunnel address when it changes.
- A status overview that explains problems in plain words (why the lid is not protected, why the tunnel is unhealthy, why the computer slept).
- A diagnostic wizard that answers "why can't my phone connect?".
- Live updates without refreshing.
- Reuse existing daemon modules. The portal adds no second copy of any logic.

## Non-goals (first version)

- Reaching the portal from outside the computer (through the tunnel or any other route).
- Multi-user accounts or roles.
- Replacing the phone app. The portal is for the person at the computer.
- Changing the phone WebSocket protocol (`/v1`) messages. (Two behaviours around `/v1` change and are listed under "Fixes to existing code": a browser `Origin` is refused, and a recently rotated old token is not counted as a guess.)
- Executing system commands on the user's behalf. The portal may show a command to copy, never run it.

## Anti-goals

- A portal route that the internet can reach through the tunnel.
- A pairing QR or token that appears in a URL, a log, a cached response or browser history.
- A second constants or auth system that duplicates the existing one.
- A build pipeline that makes the daemon harder to install or run.
- A portal that can lock the owner out (or lock the phone's IP out) because a web page sent junk.

## Security design (the most important part)

### Overview of the layers

```
Layer 1  Separate listener      127.0.0.1:7422, cloudflared never gets this port.
Layer 2  Request guard          loopback source, exact Host, no proxy headers, one Host header.
Layer 3  Authentication         one-time launch code (rc admin) -> in-memory session secret.
Layer 4  Write protection       Origin check, JSON-only, session header, server-side confirm step.
Layer 5  Browser hardening      CSP, no-store, frame ban, no innerHTML, text-only rendering.
```

Each layer must hold even if the one above it fails. Why: the review showed that the v1 guard (a deny-list on `CF-Connecting-IP` plus a `Host` check) fails when cloudflared runs with `--http-host-header localhost:7420` or when the preview proxy forwards a request, because both set `Host` to a value the guard accepts.

### Layer 1: separate loopback listener

- `createAdmin(deps)` (NEW) starts its own `http.createServer` on `127.0.0.1:<adminPort>`. `boardshare.ts` already does the same (one server per share on a random port), so this is an existing pattern.
- Default `adminPort` is **7422** (NEW constant `ADMIN_PORT`; 7420 is the daemon, 7421 is the cloudflared metrics port). It is configurable as `adminPort` in `config.json`.
- Why a separate port: no header trick or tunnel setting can make the tunnel reach a port that `cloudflared` is never given. It also gives the portal its own browser origin, so a script injected into the portal cannot call `/mcp` or `/hook` with the page's credentials, and other localhost ports cannot share its storage.
- `PreviewManager.open` must refuse the daemon port, the metrics port and the admin port (NEW constant list `PREVIEW_DENIED_PORTS` built from `DEFAULT_PORT`/`config.port`, `TUNNEL_METRICS_PORT`, `adminPort`). Today a paired phone could open a public preview tunnel to 7420; this closes that, and it protects the portal if someone later changes `adminPort` thinking it is private.
- If the admin port is busy, the daemon logs `[rc] admin portal could not start: <reason>` and **keeps running**. The phone is the primary interface; the portal is optional. (The main port failing still stops the daemon, as today.)
- In health-check mode (`RC_HEALTH_CHECK=1`, used by `rc update` to try new code on a spare port) the portal is **not started**, so it cannot collide with the real daemon's admin port. Tests use `adminPort: 0` (random port).
- The `adminPortal` config flag (default `true`) turns the listener off. The `Config` type and `loadConfig` are extended so the flag survives load and save (see "Fixes to existing code").

### Layer 2: request guard (`daemon/src/admin/guard.ts`, NEW)

Applied to **every** request and every upgrade on the admin listener, before routing. A failure returns the same `404` as an unknown path (same status line, headers and empty body), so the portal's existence is not revealed.

| Rule | Detail |
|---|---|
| Loopback source only | `req.socket.remoteAddress` is exactly `127.0.0.1` or `::ffff:127.0.0.1`. Exact string match, never `startsWith`. `undefined` (socket already gone) is rejected without throwing. |
| Exact Host | Exactly one `Host` header (count it in `req.rawHeaders`; Node keeps the first of two). Lower-case it, then it must equal `localhost:<port>` or `127.0.0.1:<port>`. `<port>` is the **real** listening port (`server.address().port`), not `config.adminPort`, so tests with port 0 work. No trailing dot, no IPv6 literal, no missing port. HTTP/1.0 without `Host` is rejected. |
| No proxy headers, by presence | Reject if **any** of these header names exists (any letter case, any value, including empty): `cf-connecting-ip`, `cf-ray`, `cf-visitor`, `cf-ipcountry`, `x-forwarded-for`, `x-forwarded-host`, `x-forwarded-proto`, `forwarded`, `true-client-ip`, `cdn-loop`, `via`. Test presence by scanning `rawHeaders`, not truthiness: `clientIp()` ignores an empty `CF-Connecting-IP:`, so a truthiness test would let it through. |
| One path parser | Use `requestPath(req)` (below). A `null` result is a `404`. |
| No upgrades | Any `upgrade` event on the admin listener gets `HTTP/1.1 404` and the socket is closed. SSE does not need a WebSocket. |

The `::1` case in v1 is dropped: the listener is IPv4-only (`127.0.0.1`), so `::1` can never be a source. A user typing `http://[::1]:7422` simply gets a connection error; the "Open the portal" help says to use `localhost`.

### Layer 3: authentication (launch code, then session)

Why v1's cookie was wrong: "set a cookie on first open" only proves that the request came from this computer, not that it came from the owner. Any local program, any other Windows user (WSL2 localhost forwarding is shared by all Windows users), a prompt-injected agent, or a container with host networking could open the page and get a cookie that unlocks the token.

Flow:

```
1. You run   rc admin                 (in a terminal, as the same OS user as the daemon)
2. rc admin  reads config, writes ~/.remote-control/admin-launch.json   (mode 0600)
             { codeHash, expiresAt = now + 60 s }       <- NEW file, NEW constant ADMIN_LAUNCH_FILE
3. rc admin  opens  http://localhost:7422/#<code>       (or prints it if it cannot open a browser)
4. The page  reads the code from the URL fragment (#...), calls history.replaceState to remove it,
             and sends  POST /api/session {code}
5. The daemon reads admin-launch.json, checks hash + expiry, DELETES the file, creates a session.
6. The page  keeps the session secret and sends it as  X-Admin-Session  on every call.
```

Details and reasons:

- **The code is 128-bit random, one-time, valid 60 s.** It is not the pairing token, so the anti-goal "token in a URL" still holds.
- **The code is in the URL fragment (`#...`).** A fragment is never sent to the server, never in `Referer`, and not in any server or tunnel log. Browser history stores it, which is why it is one-time and expires in 60 s.
- **`rc admin` and the daemon share no network call.** They share a 0600 file in `~/.remote-control` (mode `0700`). This also means no admin code can be requested from the browser: only a process that can write to your home folder can start a login. A process running as a different OS user cannot. Programs running as you (including an AI agent with shell access) can run `rc admin`; that is the accepted limit (see "Known limits").
- **`rc admin` opens the browser** best effort: `wslview` or `cmd.exe /c start "" <url>` on WSL, `open` on macOS, `xdg-open` on Linux, `start` on native Windows. It always prints the URL too. It never prints the pairing token. If the daemon is not running (`/healthz` on the main port fails), it says so instead of writing a code.
- **Session secret:** 256-bit random, held only in memory, compared with `timingSafeEqual` (the same primitive as `tokenOk` in `server.ts`). Idle expiry 30 min, absolute expiry 8 h. Only **one** session at a time (a new login replaces the old one: simple, and a stolen old session dies). A daemon restart ends all sessions.
- **Header, not cookie.** Cookies are shared by all ports on `localhost`, so another dev server on `:3000` could overwrite or receive it ("cookie tossing"). A custom request header cannot be sent by another site without a CORS preflight, which the portal never answers. So there is no cookie, no `SameSite` and no separate CSRF token to design. The cost: `EventSource` cannot set headers, so live updates use `fetch()` with a streaming reader (about 20 lines).
- **Where the page keeps the secret:** `sessionStorage` (per tab, gone when the tab closes, survives a reload). A script injected into the page could use the in-memory copy just as well, so memory-only storage would add inconvenience (a new `rc admin` on every reload) without real protection.
- **Stale session:** the local-only checks pass but the session is unknown or expired, so the answer is `401 {"error":"session_expired"}`. The page then shows "Session ended. Run `rc admin` again." This is the only distinguishable answer; local-only failures stay an identical 404. (The test review found this contradiction in v1.)
- **Brute force:** the code exchange uses a **separate** `AuthGuard` instance (not the phone's) with a short block. 5 wrong codes in 10 min block the exchange for **60 s**. The key is the constant `'admin'`, not `clientIp()`, because every local caller has the same address and a local caller can fake `CF-Connecting-IP` (a request carrying it is rejected before it gets here anyway). A hostile web page can therefore block the exchange for at most 60 s, never the phone or the local `/mcp` calls for an hour.

### Layer 4: write protection

- Every `POST`, `PUT`, `DELETE` requires: the `X-Admin-Session` header, `Content-Type: application/json`, and an `Origin` header exactly equal to `http://localhost:<port>` or `http://127.0.0.1:<port>` (scheme and port included; a missing `Origin` or `Origin: null` is rejected; `Sec-Fetch-Site`, when present, must be `same-origin`). Bodies are capped at 4 KB and parsed inside `try/catch`.
- **Server-side confirmation.** A confirm dialog in the page protects nothing if the page is attacked. For dangerous actions the page first calls `POST /api/confirm {action}` and gets a one-time `confirmId` (30 s, tied to the session and the action name). The dangerous call must carry it. Dangerous actions: rotate token, lid protection **off**, and later restart and update-apply. The dialog text states the effect ("this disconnects 2 phones").
- Every dangerous action writes one line to `daemon.log`, for example `[rc] admin: token rotated (2 phones disconnected)`. No token or code is ever in that line. (`eventlog.ts` is the per-session replay log for the phone, so it is the wrong place.)
- Rate limit: 20 requests per second per session; extra requests get `429`.

### Layer 5: browser hardening

Every response (HTML, JS, CSS, JSON, SSE, 404) carries:

```
Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:;
                         connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; object-src 'none'
X-Frame-Options: DENY
X-Content-Type-Options: nosniff
Referrer-Policy: no-referrer
Cache-Control: no-store, max-age=0
Cross-Origin-Opener-Policy: same-origin
Cross-Origin-Resource-Policy: same-origin
Permissions-Policy: camera=(), microphone=(), geolocation=()
```

- No `'unsafe-inline'`. The portal is several files, so it does not need inline script or style (unlike the single-file board page). Style changes from script use the DOM `.style` property, which CSP allows.
- **No `innerHTML`, `outerHTML`, `insertAdjacentHTML`, `document.write`, `eval`, `new Function` or string `setTimeout` anywhere in `daemon/web/admin/`.** Build the page with `createElement` and `textContent`. A test greps the folder and fails on these words. Why: portal data includes text written by an AI agent, a commit message from a cloned repo, file names and log lines. One `innerHTML` turns a poisoned commit message into "read the token, open `/v1`, start a terminal".
- The QR is **not** an SVG string from the server. The server returns the QR as a matrix (rows of 0/1) in JSON, and the page draws it with `<canvas>` or `createElementNS` rectangles.
- No external links, images or fonts. Static files are served only from an allow-list (see "Static files").
- `Cache-Control: no-store` matters most on `POST /api/pairing`: token and QR must not sit in the browser cache or back/forward cache.

### Shared URL/path parsing (fixes a crash that already exists)

NEW `daemon/src/requestpath.ts` exports `requestPath(req): string | null`. One function, used by `/healthz`, `/hook`, the MCP path and the `/v1` upgrade in `server.ts` and by every admin route:

1. Check the raw `req.url` first: must start with exactly one `/`, length at most 2048, no `\`, no control characters, no `%2f`, `%5c`, `%00`, and no `..` segment after one decode. Anything starting with `//` or `http:` (absolute form) is rejected.
2. Parse with `new URL` inside `try/catch`.
3. Return the pathname, or `null`. The caller answers `400` (`socket.end('HTTP/1.1 400 ...')` on upgrade).
4. No second decode, ever. Guard, router and static lookup all use this one result, so they cannot disagree.

Why: `GET //[` makes `new URL` throw today and can crash the daemon; `//x/admin` and `\..\` forms make a raw-string check and a parsed check disagree. This is an existing bug, fixed in the same change because the portal relies on the same parsing.

### Fixes to existing code (small, each with a test)

| Change | File | Why |
|---|---|---|
| `requestPath` used at the three `new URL` calls | `server.ts` | Crash on malformed path. |
| Refuse `/v1` upgrades that carry a browser `Origin` (`http(s)://...`) with `403` | `server.ts` | Any web page can open `ws://localhost:7420/v1`, send junk `hello`s, and make `127.0.0.1` blocked for an hour, which breaks local `/mcp`. The phone app is a native client; no `Origin` header found in `android/app/src` by search, **still confirm with a real phone before enabling** (see Rollout). |
| `AuthGuard`: constructor options (`failLimit`, `windowMs`, `blockMs`, default = today's constants), `snapshot()`, pruning of old keys | `authguard.ts` | Separate portal guard with a short block; read counters; the `fails` map never shrinks today. |
| `saveConfig` writes `config.json.tmp` (mode 0600), then renames over the file | `config.ts` | A crash during write leaves a truncated file and the daemon then fails to start (`JSON.parse` in `loadConfig`). Rotation makes this write matter more. |
| `loadConfig`: `try/catch` with a clear message; keep `adminPortal` and `adminPort`; save immediately when it invents a token | `config.ts`, `types/daemon.ts` | Flag would be dropped on the next save; today an invented token changes on every restart until something saves. |
| `PreviewManager.open` refuses the daemon, metrics and admin ports | `preview.ts` | Closes the one second route to the main port. |
| Previous-token grace in `hello`: for 10 min after a rotation a `hello` with the **old** token gets the normal `unauthorized` answer but is **not** counted by `guard.fail` | `server.ts` | The old phone retries fast and would be blocked for an hour, even after scanning the new QR. Only a hash of the old token is kept, in memory. No new error code, so the phone protocol is unchanged. |

Not changed here, listed as follow-ups: pre-authentication limits on WebSocket frame size and socket count, log rotation, and `rc status` reading the whole log file.

## Architecture

```
Browser (on the computer)
   |  http://localhost:7422/#<launch code>        only loopback, exact Host, no proxy headers
   v
admin listener (127.0.0.1:7422)  <-- cloudflared and the preview proxy are never given this port
   guard.ts -> requestpath.ts -> session.ts -> router
        /                    static page      (allow-listed files in daemon/web/admin/)
        /assets/*            JS and CSS       (same allow-list)
        /api/*               JSON API         (X-Admin-Session, Origin on writes)
        /events              live stream      (fetch streaming, text/event-stream format)
   |
   v   createAdmin(deps) gets exactly what it needs, from startServer
daemon/src/ (existing modules, read only)       daemon/src/ (NEW state modules, see below)
  awake  tunnel  stats  usage  sessions         clients.ts  connhistory.ts  AuthGuard.snapshot()
  schedules  containers  config  update         admin/bus.ts (change events)

Main listener (127.0.0.1:7420)  <-- cloudflared, phone /v1, /healthz, /hook, /mcp   (unchanged routes)
```

### New files

| File | Purpose |
|---|---|
| `daemon/src/requestpath.ts` | `requestPath(req)`: the one URL/path parser (see above). |
| `daemon/src/clients.ts` | `ClientRegistry` (see "New state"). |
| `daemon/src/connhistory.ts` | `ConnectionHistory`: tunnel address history and the last phone address, persisted. |
| `daemon/src/admin/index.ts` | `createAdmin(deps)` factory returning `{ port, close() }`. Starts the listener, wires guard, session, router. A factory with injected deps (not `handleAdmin(req, res)` as in v1) so tests can pass fakes. |
| `daemon/src/admin/guard.ts` | Layer 2 checks. Pure function `checkLocal(req, port)`. |
| `daemon/src/admin/session.ts` | Launch-file exchange, session secret, expiry, `confirmId` store, the portal's own `AuthGuard`. |
| `daemon/src/admin/launch.ts` | Used by `rc admin`: writes `admin-launch.json`, builds the URL, opens the browser. |
| `daemon/src/admin/static.ts` | Allow-listed static files and headers. |
| `daemon/src/admin/api.ts` | JSON endpoints. Thin: each calls an existing module or a snapshot function. |
| `daemon/src/admin/snapshot.ts` | Builds the status snapshot used by `/api/overview` and the live stream, so both agree. |
| `daemon/src/admin/events.ts` | Live stream: snapshot on connect, 15 s heartbeat, coalesced updates, limits. |
| `daemon/src/admin/diagnose.ts` | The connection wizard checks (pure function over the snapshot plus a DNS probe). |
| `daemon/src/admin/powerlog.ts` | Sleep/wake history reader (Tier 1) with per-OS parsers. Follows the injected-`runOut` style of `platform/`. |
| `daemon/src/admin/logs.ts` | Bounded log tail (Tier 2). |
| `daemon/src/admin/bus.ts` | `AdminBus`: a small `EventEmitter` named "something changed". |
| `daemon/web/admin/` | `index.html`, `app.js` (ES modules), `style.css`. No build step. |
| `daemon/src/constants/index.ts` | New constants in a new "Admin portal" section of the existing file: `ADMIN_PORT`, `ADMIN_LAUNCH_FILE`, `ADMIN_LAUNCH_TTL_MS`, `ADMIN_SESSION_IDLE_MS`, `ADMIN_SESSION_MAX_MS`, `ADMIN_SSE_MAX`, `ADMIN_BODY_MAX`, `ADMIN_DENY_HEADERS`, `ADMIN_ROUTES` (one route table that tests also read), `PREVIEW_DENIED_PORTS`, `CONNECTION_HISTORY_FILE`, `CONNECTION_HISTORY_MAX`. |
| `daemon/bin/rc.ts` | New command `rc admin`; one line in `start()` to record tunnel changes. |

### New state (this is what v1 assumed already existed)

| State | Lives in | What it holds | Persisted? | Feeds |
|---|---|---|---|---|
| Phone registry | `clients.ts` `ClientRegistry` | per authenticated socket: `ip` (from `CF-Connecting-IP`, else socket address), `host` (the `Host` header at upgrade), `since` (set at successful `hello`, not at socket open), `lastSeen` (updated on message and on pong). Owns `sockets: Set<WebSocket>`; `closeAll(code, reason)`. Emits `change`. | No | Connection screen, rotation, wizard |
| Tunnel address history | `connhistory.ts` | newest-first list of `{host, firstSeen, lastSeen, everHealthy}`, capped at 50. Fed from `TunnelWatch.onChange`. Hostname only, never a token. | Yes, `connection-history.json` in the rc home folder (0600) | Connection screen, wizard, QR warning |
| Last phone address ("pairing record") | `connhistory.ts` | `{host, ip, at}` of the last **successful** `hello` that came through the tunnel (the upgrade `Host` header is the public hostname). Local connections (no `CF-Connecting-IP`) are not recorded. | Yes, same file | "Address changed since a phone last connected" warning |
| Security counters | `authguard.ts` `AuthGuard.snapshot()` | `{alarm, failsLastHour, blocked:[{ip, secondsLeft}], recent:[{ip, count}]}`. Read-only copy; the maps stay private. | No | Connection screen, Overview alarm |
| Daemon start time | `server.ts`, one `const` | `Date.now()` at start | No | Overview "daemon uptime" |
| Pause detector | `admin/events.ts` | A 5 s timer (only while a portal stream is open) that notices a gap over 30 s and records `{from, to}`: the process was frozen (computer asleep). In-memory ring of 20. | No in Tier 1, yes in Tier 2 | Power timeline when PowerShell is unavailable |
| Change events | `admin/bus.ts` `AdminBus` | `emit('changed')`. Sources: `broadcastMachine()` (already runs after tunnel change, lid change and dev-server change), `ClientRegistry` `change`, `AuthGuard` `onChange` option. | No | Live stream |
| Session and confirm state | `admin/session.ts` | session secret, expiry, `confirmId`s | No (a restart ends the session) | Layers 3 and 4 |

Why a ring of "pauses" and a history file rather than reading `daemon.log`: the log has no levels, is mixed with cloudflared output, has 6,000+ lines containing the tunnel host (cloudflared prints it repeatedly), and a line can be forged by agent text. The portal must **never** derive security or history state from log text.

**What is deliberately not added:** events inside `Awake`. Instead the live stream polls `awake.status()` every 5 s **only while at least one portal stream is open**, and pushes only when the snapshot changed. This avoids touching `awake.ts`, and with no portal open there are zero extra timers.

### Changes to `server.ts` (small, but more than one call)

v1 said "one call". The test review counted correctly: the portal needs these edits. Each is a few lines.

1. `const registry = new ClientRegistry(); const clients = registry.sockets;` replaces `const clients = new Set<WebSocket>()`. Everything else keeps using `clients`.
2. In `onConnection`/`hello`: `registry.add(ws, {ip, host})` next to `clients.add(ws)`; `registry.touch(ws)` on message and pong; `registry.remove(ws)` in `gone`. `history.recordPhone(host, ip)` after a successful hello that has `CF-Connecting-IP`.
3. `applyLid(on)`: extract the body of the `setLidProtection` handler (validate, `config.lidProtection`, `saveConfig`, `awake.setLid`, `broadcastMachine`) into one function used by the handler and by the admin API. Why: the "no second copy of logic" goal. A test proves phone and portal produce the same result.
4. `rotateToken()`: write the new token with the atomic `saveConfig` **before** changing `config.token` (so a failed write changes nothing), keep the old token's hash for 10 min (grace above), then `registry.closeAll(CLOSE_UNAUTHORIZED, 'token rotated')`. Closing a socket already runs `gone`, which calls `containers.stopOwner(ws)`. Optional extras in the confirm dialog (off by default): stop previews and board share links (`previews.stopAll()`, `boardShares.stopAll()`, both used in `close()`). **Not reset by rotation:** board share links, preview cookies, MCP session secrets, webhook secrets, running terminals (terminals are not owned by a socket). The dialog says so.
5. The three `requestPath` calls, the `Origin` refusal, the previous-token grace.
6. `broadcastMachine()` also calls `adminBus.emit('changed')`.
7. After `http.listen(...)`: `const admin = await createAdmin({...})` guarded by `config.adminPortal !== false && deps.admin !== false` (NEW optional `ServerDeps.admin`; `rc.ts` passes `admin: !healthCheck`, the same way it already passes `watchUpdates: !healthCheck`), inside `try/catch`; `admin.close()` in `close()`.
8. `RunningServer` also exposes `adminPort` (for `rc admin`'s message and tests).

`rc.ts`: the `watch(onChange)` callback becomes `(s) => { history.recordTunnel(s); void server?.broadcastMachine(); }`.

Why SSE-style streaming over another WebSocket: the portal only needs daemon-to-browser updates. Streaming over plain HTTP reconnects simply and adds no dependency; writes use normal `POST`.

Why no build step: the daemon is a small Node program (`ws`, `zod`, MCP SDK, little else). A React/Vite build would add a toolchain, a `dist/` to ship and slower installs. Plain ES modules fit about 5 screens and match `board.html`.

### Static files

The daemon has no static serving today, so this is new and must be strict:

- At start, list `daemon/web/admin/` (depth 1 only; `.html`, `.js`, `.css`; `lstat` must say regular file, symlinks refused). Build a `Map` from URL path to file name: `/` to `index.html`, `/assets/app.js` to `app.js`, and so on. Files are re-read from disk on each request so an `rc update` is picked up (same as `boardPage()`).
- A request path that is not a key of the map is a `404`. **No file path is ever built from the URL.** `Content-Type` comes from a fixed table.
- Only `GET` and `HEAD`; others get `405` with `Allow`.

## Admin API

All under the admin listener, JSON, `no-store`. Every route except `POST /api/session` needs `X-Admin-Session`. Request and response shapes will be documented in `docs/protocol.md` under a new "Admin portal" section when built. Verified source = the existing function that already holds the data. **NEW** = needs the new state above.

| Method + path | Returns / does | Source | Tier |
|---|---|---|---|
| `POST /api/session` | Exchange `{code}` for `{session, expiresAt}` | `session.ts` | 1 |
| `POST /api/confirm` | `{action}` -> one-time `{confirmId}` | `session.ts` | 1 |
| `GET /api/overview` | The snapshot: computer name, OS, version, daemon uptime, computer uptime, CPU, memory, battery (`undefined` when unknown), tunnel, keep-awake, phone count, alarm | `snapshot.ts`; own `StatsSampler` instance (the shared one would change the phone's CPU deltas); `awake.status()`; `deps.tunnel()` | 1 |
| `GET /api/awake` | `awake.status()` | `awake.ts` | 1 |
| `POST /api/awake/lid` | `{on}`; turning **off** needs `confirmId` | `applyLid` in `server.ts` | 1 |
| `GET /api/tunnel` | `{url, healthy}` plus address history and last change time | `TunnelWatch.status()`, NEW `connhistory.ts` | 1 |
| `POST /api/pairing` | `{matrix, address, payload, tunnelHealthy}` or `{down:true, why}`. POST so it is never in a URL, never prefetched | `pairPayload(config, url)`; NEW QR matrix | 1 |
| `POST /api/pairing/rotate` | Needs `confirmId`. `rotateToken()`; returns `{disconnected: n}` | NEW `rotateToken` | 1 |
| `GET /api/clients` | Connected phones: IP, connected since, last seen | NEW `ClientRegistry` | 1 |
| `GET /api/security` | Counters, blocked IPs with seconds left, alarm | NEW `AuthGuard.snapshot()` | 1 |
| `GET /api/diagnose` | Ordered wizard checks (see Features) | `diagnose.ts` | 1 |
| `GET /api/power-history` | Recent sleeps, wakes, critical-battery events, or an error kind | `powerlog.ts` | 1 |
| `GET /events` | Live stream of the snapshot | `events.ts` | 1 |
| `GET /api/logs?lines=&q=` | Bounded tail of `daemon.log` | `logs.ts` | 2 |
| `GET /api/sessions`, `/api/usage` | Session summaries; usage per day | `sessions.list()`, `usageDays` | 2 |
| `POST /api/diagnostics/bundle` | Redacted support bundle (JSON download) | many | 2 |
| `GET /api/update` | `Updater.check()` result | `update.ts` | 2 |

An endpoint is added only when its screen is built. Unknown path: `404` JSON. Wrong method: `405` with `Allow`. Module error: `500 {"error":"<one short line>"}` with no stack trace and no file paths.

### Live stream rules

- The page opens it with `fetch('/events', {headers})` and reads the body. The first message is always a **full snapshot**, so a reconnect needs no event ids. Heartbeat comment every 15 s; the server re-checks the session on each heartbeat, so an expired or rotated session is dropped within 15 s.
- Updates are coalesced: at most one snapshot per second, and only if the snapshot JSON changed (JSON is built once and written to every stream).
- Limits: at most **4** streams in total and 1 per session (extra get `429` with a message). Why: browsers allow about 6 connections per host, so six tabs would freeze the portal. A stream closes after 1 hour (the page reconnects). A client that stops reading is dropped when `res.writableLength` passes 256 KB. All streams close on rotation, session end and `close()`.
- The snapshot never contains the token, the pairing payload or the QR. The Pair screen fetches those with `POST /api/pairing` only while it is visible.
- Client watchdog: if nothing arrives for 35 s (2 heartbeats plus margin), the page treats the stream as dead and reconnects. After a laptop sleep the socket is usually half-dead and the browser would not notice on its own.

### Pairing QR

- The QR text is exactly the `rc pair` payload (`pairPayload()`), so both QR codes pair the same way. The phone scans a normal QR image; the page draws it from a matrix.
- **Encoder.** `qrcode-terminal` is already a dependency but only prints terminal text. Its encoder lives in `qrcode-terminal/vendor/QRCode/` (a deep import, not a public API). Recommendation: wrap it behind one function `qrMatrix(text)` in `admin/qr.ts` with a test that fails loudly if the import breaks (`^0.12.0`, unmaintained but stable). Fallback if that proves fragile: one small zero-dependency QR package, which needs your approval because it adds a dependency. Writing our own encoder is rejected: about 300 lines of error-correction math for no gain over a tested library.
- **Non-ASCII computer name.** That encoder reads characters with `charCodeAt`, which breaks characters above 255. The payload is JSON, so the portal escapes every non-ASCII character as `\uXXXX` before encoding. It stays valid JSON and decodes to the same name on the phone. Needs a test with an accented name and a real phone scan. (The terminal `rc pair` QR has the same weakness today; it can adopt the same helper later.)
- Payload is about 250 bytes, so the QR is about 60x60 modules, easy to draw.

### Power history (sleep and wake timeline)

Reads the same Windows System log events that were used in the 2026-12-27 diagnosis. **The exact event IDs and provider names must be confirmed against that evidence before the parser is frozen**: an ID alone is ambiguous (ID 1 exists in several providers), and I could not verify 524 or 187 from the code.

- Windows and WSL: `powershell.exe` with a fixed script (no request value goes into it), asking for UTC ISO timestamps and JSON, filtered by **provider + ID**, last 7 days, at most 200 events. Parse the event properties, never the localized message text. Use the absolute path (`/mnt/c/Windows/System32/WindowsPowerShell/v1.0/powershell.exe` on WSL) so a fake `powershell.exe` earlier in `PATH` cannot win. Linux: `journalctl` with fixed arguments. macOS: `pmset -g log`, filtered and size-limited.
- A new small runner (not the existing `runOut`, which has no timeout, no `maxBuffer`, and returns code 1 for "program missing"). It returns a result type with an error kind: `unavailable` (program not found, e.g. WSL interop off), `timeout` (10 s, child killed), `too-large` (2 MB), `failed`, `no-permission`, `parse`. Never a stack trace or stderr text in the response.
- One process at a time (concurrent callers share the same promise), cached 60 s, failures cached 10 s, and never started until the Power screen is opened. A cold `Get-WinEvent` often takes 2 to 5 s, not 1 s as v1 said.
- The pause detector (see state table) gives a fallback "rc was paused from A to B (computer asleep)" when PowerShell is unavailable.

## Features, in tiers

Priority comes from real pain in this project. "New state" means the feature needs something from the "New state" table.

### Tier 1: first version

| Feature | Why it is here | New state? |
|---|---|---|
| **"Why can't my phone connect?" wizard** (`GET /api/diagnose`, one button on Overview) | The 2026-12-27 incident cost manual log digging. The wizard runs the checks in the order a person would and stops at the first failure with a plain sentence and a fix. | Yes: address history, last phone address, guard counters |
| **Plain-words problem cards on Overview** (tunnel, keep-awake, battery, phones, alarm) | The daemon already knows the causes (`LidReason` + `detail`, tunnel `url`/`healthy`); v1's main promise. | No |
| **Pair screen with live QR** that replaces itself when the tunnel address changes, with an "address changed, scan again" notice | A phone scanning a dead QR was the 2026-12-27 failure mode; cheap because the page already receives tunnel changes. | Tunnel history for the notice |
| **Rotate token that really disconnects phones** | A stolen phone keeps its open socket today; this is the only real "revoke". | Registry |
| **Connection screen:** connected phones (IP, since, last seen), address history with times, failed attempts, blocked IPs | Answers "is my phone connected, and did the address change?" | Yes |
| **Power screen:** keep-awake state (same wording as the phone), lid switch, battery with an honest "no battery information", sleep/wake timeline | Laptop sleep on critical battery was the root cause on 2026-12-27. | Timeline: powerlog + pause detector |
| **Battery and sleep warnings with copy-paste fixes** (below) | Turns the diagnosis into an action the user can do. Text only. | No |
| **`rc admin` and launch-code login** | Required for real authentication. | Launch file |

**Wizard checks, in order** (each returns `ok | warn | fail | unknown`, a title, a one-line explanation, and optionally a fix):

| # | Check | How it is decided | Example fix text |
|---|---|---|---|
| 1 | Daemon is running | The page got an answer (trivially true). If the page cannot reach the daemon, it shows the offline help: "Is rc running? Try `rc status`, then `rc supervise`." | `rc status` |
| 2 | Tunnel exists | `tunnel.url !== null` | "Tunnel isn't up. Run `rc install`, or look at `daemon.log`." |
| 3 | Tunnel is reachable | `tunnel.healthy` | "Address known but not reachable yet. cloudflared may be restarting or the computer is offline." |
| 4 | Public name resolves (DNS) | `waitForDns(host, publicResolve(), 5000)` from `preview.ts` | "The new address isn't resolvable yet. Wait a minute." |
| 5 | Address changed since a phone last connected | last-phone host differs from current host | "The address changed. Scan the QR on the Pair screen." |
| 6 | Token problems | recent failed attempts from non-local IPs, or a rotation in this daemon run | "Phone used a wrong token N times. If you rotated the token, re-pair." |
| 7 | Keep-awake | `awake.status().reason`; `refused` shows `detail` | the existing detail text |
| 8 | Battery | percent, charging, from the portal's own sampler | "Battery is at N% and not charging." |
| 9 | Recent sleep or pause | pause detector, and power timeline when available | "rc was paused from 10:15 to 10:40 (computer asleep)." |

The wizard runs **on the computer**. It cannot see that the computer is asleep right now (nothing runs); it can only report earlier sleeps. The screen says this once, so nobody reads "all green" as "the phone will connect".

**Battery and sleep warnings.** The Power screen shows commands as text with a Copy button, labelled "You run this yourself. The portal never runs it." Candidates (each must be checked on a real Windows machine before shipping, since I could not verify them from the code):

- Read-only: `powercfg /query SCHEME_CURRENT SUB_BATTERY` (shows the critical battery level and action).
- Change commands for the critical-battery action or the lid action, shown only with a warning that "do nothing at critical battery" can lose unsaved work.
- The screen does **not** state "will sleep at 5%" unless a reader for the real value exists (v1's example sentence invented that number). A Tier 2 reader can parse the `powercfg /query` output.

### Tier 2: second step

| Feature | Why | New state? |
|---|---|---|
| **Diagnostics bundle** (`POST /api/diagnostics/bundle`, secrets redacted) | Lets you attach one file to a bug report or hand it to an agent. Redact by comparing with the real token and by removing the config `token` and `machineId`; never use a "64-hex" pattern (573 harmless cloudflared checksum lines would match). IPs shown with the last part masked. | Uses Tier 1 state |
| **Browser notifications while the portal tab is open** (tunnel address changed, battery low and not charging, alarm raised) | Cheap on top of the live stream. Works only while the tab is open; no service worker, no push server. | No |
| **Persisted pause history** (`lastAlive` written every 60 s) so the timeline can say "rc was not running from A to B" after a crash or critical-battery shutdown | Distinguishes "asleep" from "daemon stopped". | Yes, small |
| **Critical-battery level reader** (`powercfg /query` parse) | Makes the battery warning a fact instead of a guess. | Reader only |
| **Update available banner** | `Updater.check()` and the phone's `update_available` notice already exist. | No |
| Logs tail with a text filter | `daemon.log` has no levels, so a "level" filter has no meaning. Offer a plain text filter and a "source" hint (`[rc]` lines vs cloudflared lines). Read only the last 256 KB from the end, at most 1000 lines, lines clipped to 2000 chars, control characters stripped. No file or path parameter, ever. | No |
| Sessions (state, pending approvals), usage, settings (lid timeout), schedules, containers | The v1 Tier 2 list. `usageDays` reads every session file synchronously, so cache it 30 to 60 s and load it only when its screen opens. | No |

### Tier 3: later

Boards and knowledge views, restart daemon and apply update buttons (both cut your own rc connection and need the server-side confirm), device management, remote access (its own design).

### Considered and rejected

| Idea | Why not |
|---|---|
| Buttons that run `powercfg` or other fixes | The portal is an observer. Running system commands from a web page would make the portal a remote-code-execution target. Copy-paste only. |
| Push notifications when the portal is closed, or Windows toasts from the daemon | Needs a service worker, a push service, or a new command-execution path. Not worth it for a single-user tool. |
| A log "level" filter | The log has no levels. |
| Cookie and separate CSRF token | A header session removes the ambient credential, so CSRF has no target (see Layer 3). |
| `::1` support | The listener is IPv4-only by design. |
| "Restart daemon" button in Tier 1 | It cuts the user's own rc connection and is a hostile action if misused. Tier 3 with the confirm step. |
| Reading sleep reasons from `daemon.log` | Forgeable, unstructured, huge. |
| Own QR encoder | See Pairing QR. |
| "Last paired" as a stored fact | The daemon cannot know pairing happened (a phone just opens a WebSocket). The honest substitute is "last phone address seen", which the wizard uses. |

## Screens and acceptance criteria (Tier 1)

Applies to every screen (AC-0): an item below is "done" only when a test or the manual list proves it.

- AC-0.1 The portal opens at `http://localhost:<adminPort>/` and `http://127.0.0.1:<adminPort>/` from a Windows browser and from inside WSL, after `rc admin`.
- AC-0.2 A request with any proxy header (even empty), a wrong or duplicated `Host`, or a non-loopback source gets a `404` identical to an unknown path, with no body detail and no session.
- AC-0.3 `/v1`, `/healthz`, `/hook/*` and the MCP path on the main port behave as before, including through the tunnel. `//[` gets `400` and the daemon keeps running.
- AC-0.4 Every write needs the session header, JSON content type and an exact `Origin`; rotate and lid-off also need a `confirmId`.
- AC-0.5 The token, launch code and pairing payload never appear in a URL sent to the server, a log line, a cached response, or the live stream. `POST /api/pairing` is `no-store`.
- AC-0.6 Every screen has loading, empty, error, **stale** (data older than its refresh period, shown as "as of hh:mm:ss") and **disconnected** states.
- AC-0.7 When the daemon stops, the page shows a disconnected banner within 35 s and reconnects within 10 s of the daemon returning. If the session is gone it says "Session ended. Run `rc admin`."
- AC-0.8 All computer-supplied text (names, titles, log lines) is shown as text. The grep test finds no `innerHTML` family in `daemon/web/admin/`.
- AC-0.9 Every response carries the Layer 5 headers.
- AC-0.10 `npm test` and `npm run typecheck` in `daemon/` pass. New tests never use port 7420, 7421, the real home folder, the real PowerShell or the real cloudflared.
- AC-0.11 `adminPortal: false` makes the listener not start, and the setting survives later config saves.
- AC-0.12 Several tabs: the fifth stream gets a clear message; other requests keep working.

**Overview**
- AC-1.1 Shows daemon (version, daemon uptime), tunnel (address, healthy yes/no), keep-awake (one of the five reasons in plain words), battery (percent and charging, or "No battery information"), phones (count).
- AC-1.2 `url null` and `healthy false` show different messages.
- AC-1.3 Each of `protected, off, idle, refused, timed_out` has its own sentence; `refused` includes `detail`; `method null` says keeping awake is not supported here.
- AC-1.4 No problem card shows a number the daemon does not know.
- AC-1.5 A change in tunnel, keep-awake or phone count appears within 5 s without reload.
- AC-1.6 One failing source marks only its own card as an error, with Retry.
- AC-1.7 Battery age is visible when older than 60 s. A missing battery is never shown as 0%.
- AC-1.8 Opening the portal does not change the phone's CPU reading (own sampler).
- AC-1.9 A failed-login alarm shows a warning that links to Connection.
- AC-1.10 The "Why can't my phone connect?" button opens the wizard.

**Pair a phone**
- AC-2.1 The QR is hidden until "Show for 60 s"; it hides again after 60 s, when the tab loses focus, or when the screen is left.
- AC-2.2 The portal QR pairs a real phone, with the same payload fields `v, url, token, name, id` as `rc pair`. Also works for a computer name with an accent.
- AC-2.3 With the tunnel down there is no QR, and the text says why and what to run (same wording as `rc pair`).
- AC-2.4 While shown, a tunnel address change replaces the QR within one tunnel check (about 60 s) with an "address changed, scan again" notice. With the stream disconnected the QR is marked "may be out of date".
- AC-2.5 "Copy code" copies the raw payload text (not a URL) and says so. The page overwrites the clipboard with an empty string after 60 s (best effort) and warns about clipboard history. If the browser refuses, it offers select-and-copy.
- AC-2.6 Rotate token shows a dialog with the effect, then: the new token is saved atomically (file mode 0600 kept), every phone socket is closed, an old-token `hello` fails without counting as a guess for 10 min, the new QR works. The dialog lists what is not reset.
- AC-2.7 If saving fails, the old token still works in memory and on disk, and an error is shown.
- AC-2.8 The "address changed" notice uses the last phone address (`connhistory`). With no phone ever seen it is not shown.

**Connection**
- AC-3.1 Lists connected phones with IP, connected since and last seen; connect and disconnect appear within 5 s.
- AC-3.2 Sockets that did not finish `hello` are not listed.
- AC-3.3 Shows the current address and health, and the address history with times (newest first), surviving a daemon restart; with no history it says "history starts <date>". A corrupt history file shows the current address and a note.
- AC-3.4 Shows failed counts, blocked IPs with remaining time, and the alarm state, matching `AuthGuard` (5 fails block for 1 h; 50 raise the alarm).
- AC-3.5 Empty phones, empty history and no failed attempts each have their own message.

**Power**
- AC-4.1 The keep-awake text equals Overview and the phone, even when PowerShell is unavailable.
- AC-4.2 Turning the lid switch **off** needs the confirm step; the saved config, the live state and the phone Settings agree.
- AC-4.3 The timeline loads only when the screen opens, shows local times converted from UTC, and lists sleep, wake and critical-battery events with reasons.
- AC-4.4 For a saved sample of the 2026-12-27 incident, the timeline shows the critical-battery sleep and the later wake.
- AC-4.5 Each error kind (`unavailable, timeout, too-large, failed, no-permission, parse`) has its own message; the timeline error never breaks the rest of the portal.
- AC-4.6 A refresh within 60 s starts no new command; at most one runs at a time; a timed-out command is killed.
- AC-4.7 Copy-paste commands are labelled "you run this", and none is run by the portal.

**Diagnose wizard**
- AC-5.1 Shows all nine checks in order with a status, a sentence and an optional fix.
- AC-5.2 Reproduces each case from a faked state: no tunnel, unhealthy tunnel, DNS failing, address changed since last phone, wrong-token attempts, `refused`, low battery, recent pause.
- AC-5.3 States that it cannot detect a computer that is asleep now.
- AC-5.4 Takes under 8 s in the worst case (DNS timeout 5 s) and never starts the PowerShell command.

## Required states for every screen

Loading (skeleton, never "0%"), empty, error (what failed and why, with Retry; other cards unaffected), stale ("as of hh:mm:ss") and disconnected (banner; last data greyed). A JavaScript error shows a visible fallback message, not a blank page.

## Testing

Conventions (found in `daemon/test/`): `node --test` with `node:test` and `node:assert/strict`; files `daemon/test/<module>.test.ts`; imports use `../src/x.ts`; plain-sentence titles; hand-written fakes (`runOut`, `spawn`, `fetchFn`, a `clock()` object); temp folders from `tempHome()`/`tempDir(prefix)` with every new prefix added to `TEMP_PREFIXES`; server tests start the server with `port: 0` and `adminPort: 0`. Run with `npm test` and `npm run typecheck` in `daemon/`. Never use port 7420 or 7421, the real `~/.remote-control`, the real `powershell.exe`, or a real tunnel.

**New test files**

| File | Covers |
|---|---|
| `requestpath.test.ts` | `//[`, `http://[`, `//`, `//%zz/`, `//evil/admin`, `\..\v1`, `/%61dmin`, `/ADMIN`, `/admin;x`, `%2f`, `%00`, over-long target: null or a defined path, never a throw. |
| `admin-guard.test.ts` | The negative matrix below, with fake request objects. Also: guard never logs or reads the token; every rejection is the same result type. |
| `admin-session.test.ts` | Launch file: valid, expired, reused (file deleted after first use), wrong code, wrong hash, file mode 0600. Session: 256-bit, constant-time compare, idle 30 min and absolute 8 h with a fake clock, replaced by a new login, ended by restart. `confirmId`: one-time, 30 s, tied to action and session. Portal guard blocks 60 s after 5 wrong codes and does not touch the phone `AuthGuard`. |
| `admin-api.test.ts` | Each endpoint with fakes: `/overview` (missing battery is `undefined`; own sampler), `/awake` for each reason, `/awake/lid` same effect as the WebSocket handler and 400 on non-boolean, `/tunnel` with `url null`, `/pairing` equals `pairPayload()` and is `no-store` and ASCII-escaped, `/pairing/rotate` (file written before memory; failure leaves the old token; sockets closed; returns count), `/clients`, `/security`, 404/405/500 shapes (no stack trace), body cap, wrong content type. |
| `admin-events.test.ts` | First message is a snapshot, 15 s heartbeat, one push per change, coalescing (burst of 100 changes gives at most about 4), JSON built once, slow reader dropped at 256 KB, cap of 4 streams (fifth gets 429), timers cleared on close, `close()` ends streams, no token or QR in any snapshot. No timers run with no stream open. |
| `admin-static.test.ts` | Allow-list map, content types, `HEAD`, 405, traversal strings (`../`, `%2e%2e%2f`, `..%5c`, `%00`, double-encoding), symlink not followed, directory 404. |
| `admin-web-lint.test.ts` | Greps `daemon/web/admin/` for `innerHTML`, `outerHTML`, `insertAdjacentHTML`, `document.write`, `eval(`, `new Function`, string `setTimeout`, and for inline `<script>` and `style=`. |
| `admin-diagnose.test.ts` | One test per wizard case in AC-5.2, plus the order of checks. |
| `powerlog.test.ts` | Pure parsers with inline samples: Windows (array, single object, empty, `null`, other provider same ID ignored, critical battery, BOM + CRLF, non-English text, truncated JSON, "no events found" is `[]`, access denied, 5 MB output), Linux (`journalctl` lines, `-- No entries --`, permission text), macOS (`Sleep`, `Wake`, `DarkWake`). Runner: `ENOENT`, timeout kills child, too large, non-zero exit, garbage. Cache: second call within 60 s runs nothing; concurrent calls share one process; failure cached 10 s. OS selection like `platform-index.test.ts`. |
| `clients.test.ts` | IP from `CF-Connecting-IP`; `since` set at hello success; `lastSeen` moves on message and pong; removed on close and error; unauthenticated socket never listed; `closeAll`. |
| `connhistory.test.ts` | New address appended once, cap 50, survives restart (temp home), corrupt or missing file gives empty history, no token in the file, local connections not recorded as last phone. |
| `admin-server.test.ts` | Integration with the `boot()` pattern: cases below. |
| `admin-launch.test.ts` | `rc admin` helper: writes a 0600 file, the URL has the code only in the fragment, prints the URL when no browser opener exists, refuses when the daemon is down. |

**Changes to existing test files:** `authguard.test.ts` (options, `snapshot()`, pruning); `config.test.ts` (`adminPortal` and `adminPort` survive load and save; atomic write leaves no `.tmp`; invalid JSON gives a clear error; invented token is saved); `helpers.ts` (`TEMP_PREFIXES`); `tunnel.test.ts` (`onChange` receives the new URL); `preview.test.ts` (open refuses the daemon, metrics and admin ports; request through a real `PreviewProxy` aimed at the admin port gets 404); `server.test.ts` (`//[` gets 400 and the server survives; `/v1` upgrade with a browser `Origin` gets 403 and without one still works; previous-token hello is not counted; healthz through a tunnel-style request still `ok`).

**Key negative matrix for the guard** (every row at two levels: `admin-guard.test.ts` and raw HTTP in `admin-server.test.ts`, using `node:http` directly because `fetch` will not send a custom `Host`; every "block" row expects `404`, same bytes as an unknown path, no session):

| Case | Host | Header | Source | Expect |
|---|---|---|---|---|
| Normal browser | `localhost:P` | none | 127.0.0.1 | allow |
| IP form | `127.0.0.1:P` | none | 127.0.0.1 | allow |
| Uppercase host | `LOCALHOST:P` | none | 127.0.0.1 | allow |
| Mapped loopback | `localhost:P` | none | `::ffff:127.0.0.1` | allow |
| Real tunnel request | `x.trycloudflare.com` | `CF-Connecting-IP: 8.8.8.8` | 127.0.0.1 | block |
| Header alone | `localhost:P` | `CF-Connecting-IP: 8.8.8.8` | 127.0.0.1 | block |
| Header empty / spaces / odd case / twice | `localhost:P` | any of these | 127.0.0.1 | block |
| Other proxy headers only | `localhost:P` | `cf-ray`, `x-forwarded-for`, `forwarded`, `via`, ... | 127.0.0.1 | block |
| Host is tunnel name, no header | `x.trycloudflare.com` | none | 127.0.0.1 | block |
| DNS rebinding | `evil.com:P`, `127.0.0.1.nip.io:P` | none | 127.0.0.1 | block |
| Wrong or missing port | `localhost:3000`, `localhost`, `localhost:7420` | none | 127.0.0.1 | block |
| Missing, empty, doubled Host; HTTP/1.0 without Host | | none | 127.0.0.1 | block |
| Host tricks | `localhost:P@evil.com`, `localhost:P.evil.com`, `evillocalhost:P`, `localhost.:P`, `[::1]:P`, `127.0.0.2:P`, `2130706433:P` | none | 127.0.0.1 | block |
| Non-loopback source | `localhost:P` | none | `10.0.0.5`, `172.20.0.1`, `::ffff:10.0.0.5`, `undefined` | block, no throw |
| Absolute-form request line | `GET http://localhost:P/` with `Host: evil` | | 127.0.0.1 | block |
| Upgrade to any path | | | 127.0.0.1 | 404 |
| Path tricks | `/../healthz`, `//x/`, `/Admin`, `/api%2Fx`, `/api/../..` | | | 404 or 400, never a file outside `web/admin` |
| Write without `Origin` / `Origin: null` / foreign origin / wrong port | good session | | 127.0.0.1 | 403, nothing changed |
| Write with wrong content type, no session, expired session, session from another server instance | | | 127.0.0.1 | 415 / 401 / 401 / 401 |
| Repeated wrong launch codes | | | 127.0.0.1 | block exchange 60 s; phone guard and `/mcp` unaffected |
| Known case, recorded | `/v1` from a rebinding page with `Host: evil.com` | | | still needs a valid token; unchanged and accepted |

**`admin-server.test.ts` also covers:** login by launch file then every route; token never in any response except `/api/pairing`; rotation closes a connected phone and the old token is refused but not counted; rotation with a read-only `config.json` keeps the old token working; stream first message, heartbeat (short test interval), tunnel-change push, `srv.close()` finishing while a stream is open, 50 open-and-abort streams leave no timers; `adminPortal: false`; busy admin port does not stop the daemon (log line asserted); health-check mode does not start the portal; big or slow request bodies get `413` or a timeout while the main port still answers `/healthz`.

**Performance checks** (recorded in the pull request, on a test server): 1/5/10/50 streams and idle memory per stream; 1,000 open-and-close streams leave handle count unchanged; one `JSON.stringify` per change however many streams; log tail over a 50 MB temp file reads at most 256 KB and answers in under 100 ms; event-loop lag stays under 100 ms while a 3 s fake PowerShell runs; daemon start is under 50 ms slower; `/v1` round-trip unchanged with 10 streams open.

**Manual tests** (run by the user after restarting rc themselves; the first three involve the real machine):
1. Windows browser to WSL: `http://localhost:7422/`, `http://127.0.0.1:7422/` work after `rc admin`; `http://[::1]:7422/` and `http://<WSL IP>:7422/` fail. Confirm in WSL NAT and mirrored mode that the daemon sees a loopback source. If the source is a gateway address, the guard blocks the real user: decide then, do not widen the rule blindly.
2. Request the portal through the public tunnel host (one request, with your OK): plain 404. Also with cloudflared started with `--http-host-header localhost:7420` (temporary test): still unreachable, because the tunnel does not have the port.
3. Pair with a real phone from the portal QR and from `rc pair`; try a computer name with an accent; use "Copy code" with "Enter code instead".
4. Rotate: phone disconnects, old QR dead, new QR works, phone is not blocked.
5. Kill cloudflared (supervisor restarts it): new address shown, QR changes itself, notice appears, wizard says "address changed".
6. Close the lid on battery for a few minutes, wake: timeline shows the sleep; page recovers without a manual reload.
7. Dummy server on port 7422 before start: daemon still starts, log says the portal could not.
8. Computer name `<img src=x onerror=alert(1)>` in a temp `RC_HOME` config: shown as text, no alert.
9. Browser history and cache hold no token or QR after the whole flow.

## Rollout and risks

- **On by default, local-only.** `adminPortal: false` in `config.json` turns it off. Only an explicit `rc admin` login unlocks it.
- **Restarting the daemon cuts rc connections**, including a conversation with an agent running through rc. Daemon changes are therefore the **last** step (see Implementation order), and you restart rc yourself.
- **Enabling the browser `Origin` refusal on `/v1`.** Before shipping, connect a real phone to a build with the check on. If the app sends an `Origin`, the refusal must be narrowed (for example, refuse only `Origin` values that are not the app's) before release.
- Risk: **tunnel exposure.** Reduced by design (separate port) and by tests that read the route table and fail if any route answers a request that carries a proxy header.
- Risk: **other things on the computer can reach `127.0.0.1:7422`:** other Windows users, other WSL distros, processes, containers with host networking, browser extensions with `localhost` access, and AI agents that run as you. The launch code stops any of them that cannot read your `~/.remote-control` folder. The ones that run as you can run `rc admin` themselves; this is accepted. Use a clean browser profile for the portal if you worry about extensions.
- Risk: **power-history commands** differ by OS and can be slow; mitigated by the runner, cache and "load when opened".
- Risk: **log forging.** Never use log text for security state; the tail strips control characters and renders as text.
- No database or schema changes. New files in the rc home folder: `connection-history.json`, `admin-launch.json` (short-lived). No new dependency is planned except the possible small QR package (needs your approval).

### Known limits (stated so nobody is surprised)

- One pairing token for all phones, no expiry. Any leaked QR works until rotation. Rotation is therefore the revocation tool, and it really disconnects now.
- Browser extensions can read the page. Clipboard history can keep a copied code.
- A program that runs as you can run `rc admin`.
- The wizard cannot run while the computer is asleep.
- Log rotation, and pre-authentication limits on the phone WebSocket, are not part of this work.

## Review finding -> decision

| Finding | Decision |
|---|---|
| Security H-03 (guard defeated by `--http-host-header` or preview proxy), C-06 (preview can reach 7420) | **Accepted.** Separate loopback listener (default 7422); guard kept as second layer using presence tests; preview refuses 7420, 7421 and the admin port. |
| Security H-01 (first-open cookie is not authentication) | **Accepted.** `rc admin` launch code in the URL fragment, one-time, 60 s, exchanged for an in-memory session (idle 30 min, absolute 8 h, one at a time). |
| Security H-02 (stored XSS), H-06 (framing), H-05 (cache and leaks) | **Accepted.** CSP without `unsafe-inline`, banned DOM APIs plus a grep test, QR as matrix, frame/nosniff/no-referrer/no-store headers on every response, POST for pairing, 60 s reveal, clipboard cleared after 60 s. "Copy code" is kept because the phone's "Enter code instead" needs it. |
| Security H-04 (cookies shared across ports) | **Accepted by removing cookies.** Session in a custom header; `Origin` exact on writes; JSON-only; `Sec-Fetch-Site`. A separate CSRF token is **rejected** as redundant. |
| Security H-11 (confirm only in UI) | **Accepted.** Server-side `confirmId` for rotate and lid off (and later restart and update). Audit line in `daemon.log`, not `eventlog.ts`, which is the phone replay log. |
| Security C-01, C-02 (crash on `//[`, parser mismatches) | **Accepted.** One `requestPath()` helper used everywhere, with `400` on bad input. |
| Security C-03 (no `Origin` check on `/v1`) | **Accepted with a gate.** Refuse browser origins; verify the real phone app first. |
| Security C-04 (reusing `AuthGuard`) | **Accepted.** Separate instance, constant key `'admin'`, 60 s block, pruning added. |
| Security C-05 (rotation keeps phones, then blocks the old phone) | **Accepted.** Atomic write first, then close all sockets, 10-minute previous-token grace that is not counted as a guess. A `guard.reset(ip)` is **not** added (grace covers the case). List of what is not reset is shown in the dialog. |
| Security C-08 (config write not atomic, invented token) | **Accepted.** Temp file plus rename; `loadConfig` error message; save the invented token. |
| Security H-08 (static traversal) | **Accepted.** Allow-list map, no path built from URL. |
| Security H-09 (power backends) | **Accepted.** Fixed script, absolute PowerShell path, no request parameters, timeout, `maxBuffer`, single flight, clipped output. |
| Security H-10 (SSE and log DoS) | **Accepted.** Cap 4 streams, slow-reader cut-off, coalescing, 4 KB bodies, 10 s request timeout, 256 KB log tail. |
| Security C-09 (log injection, unbounded log) | **Partly accepted.** Tail is bounded and sanitised, no state from log text. Log rotation is a follow-up outside this work. |
| Security C-07 (pre-auth WebSocket limits) | **Deferred**, not portal-specific; listed in Known limits. |
| Security H-07 (who can reach loopback) | **Accepted as a stated limit**; launch code is the mitigation. |
| Security C-10 (header behaviour: empty, duplicated, no Host) | **Accepted.** Guard tests presence and counts `Host` in `rawHeaders`. |
| Test 1.1 #3, #31 (`clientIp` empty header) | Covered by presence-based guard and tests. |
| Test #5 (no static serving exists) | Stated as new, with its own module and tests. |
| Test #7, #39 (`server.ts` "one call" is wrong, `handleAdmin` not testable) | **Accepted.** Real list of `server.ts` edits; `createAdmin(deps)` factory. |
| Test #8, #11 (uptime meaning, shared `StatsSampler`) | Portal gets its own sampler and a daemon start time. |
| Test #9, #10 (battery gaps, "5%") | Honest "no battery information"; the 5% sentence removed; reader is Tier 2. |
| Test #13 (lid logic copied) | `applyLid` extracted and shared. |
| Test #15, #16 (address history, last paired missing) | New persisted `connhistory.ts`; "last paired" replaced by "last phone address seen" (honest, buildable). |
| Test #17 (client list missing) | New `ClientRegistry`. |
| Test #18, #19 (guard counters, local failures) | `AuthGuard.snapshot()`; separate guard. |
| Test #20, #34-#36 (power history missing, slow, ambiguous) | New `powerlog.ts` with typed errors; event IDs must be confirmed with providers before freezing. |
| Test #21 (log has no levels) | "Level" filter **rejected**; text filter, Tier 2. |
| Test #23 (no change sources) | `AdminBus` fed by `broadcastMachine`, registry and guard; `Awake` is polled every 5 s while a portal stream is open. |
| Test #24 (rotation) | See C-05. |
| Test #25 (`adminPortal` dropped by `loadConfig`) | `Config` and `loadConfig` extended; test added. |
| Test #27 (404 vs stale session) | Local-only failures are an identical 404; an authenticated-local stale session gets `401 session_expired`. |
| Test #28 (copy link) | Button is "Copy code": raw payload text, never a URL. |
| Test #29, #30 (cookie name, headers) | Cookie removed; headers on every response. |
| Test #33 (QR non-ASCII, deep import) | `\uXXXX` escaping, thin wrapper with a breakage test, package fallback needs approval. |
| Test 1.2 (restart, sleep, interop, port busy, several tabs) | Client watchdog, pause detector, typed power errors, busy port does not stop the daemon, stream cap. |
| Test 3 and 5 (test plan and acceptance criteria) | Adopted in "Testing" and per-screen criteria. |

## Implementation order

The running daemon keeps running old code until it is restarted, so everything before Phase 4 can be built and tested without touching it.

1. **Phase 1, pure modules with tests (no wiring):** `requestpath.ts`, `admin/guard.ts`, `admin/session.ts`, `admin/static.ts`, `powerlog.ts` parsers and runner, `admin/diagnose.ts`, `admin/qr.ts`, constants, `AuthGuard` options and `snapshot()`, atomic `saveConfig` and the `loadConfig` fix, the grep lint test.
2. **Phase 2, state modules with tests:** `clients.ts`, `connhistory.ts`, `admin/bus.ts`, `admin/events.ts`, `admin/api.ts`, `admin/snapshot.ts`, `createAdmin(deps)` against fakes on port 0.
3. **Phase 3, frontend:** `daemon/web/admin/` served by a small test harness script on a random port, with fake data (NEW `daemon/scripts/admin-dev.ts`; no real daemon, no real tunnel). This is where the visual options from Open decision 3 are tried.
4. **Phase 4, wiring (changes the running daemon's code):** the `server.ts` edits, `rc.ts` (`rc admin`, history hook), `preview.ts` deny list, `/v1` Origin refusal, integration tests (`admin-server.test.ts`, `server.test.ts` additions). Tests only; nothing is restarted.
5. **Phase 5, restart and manual tests:** **you** restart rc (it cuts the rc connection that is writing this code, so it is the last step and is not done by an agent). Run the manual list, including the phone check for the `Origin` refusal. If it fails, roll back by restarting the previous version (`adminPortal: false` is a quick off switch for the portal alone).
6. **Phase 6, Tier 2** features, one screen at a time, each with its tests.

## Open decisions (need your choice before implementation)

Settled by the reviews and removed from this list: where the portal listens (separate port), how login works (launch code), session transport (header), CSRF, rotation behaviour, copy behaviour.

| # | Decision | Recommendation |
|---|---|---|
| 1 | First-version scope: Tier 1 only, or Tier 1 + 2 | Tier 1, then Tier 2 screen by screen. Tier 1 already has the wizard and the pair screen, which solve the 2026-12-27 problem. |
| 2 | Remote access: local-only, or also reachable through the tunnel with a password | Local-only now. Remote access is its own design (login system, rate limits, a bigger attack surface, and it must not share the tunnel port with `/v1` unless carefully isolated). |
| 3 | Visual design: A) sidebar and cards, B) single status-first page, C) dark console style | Make 2 or 3 options as a board in rc first (Phase 3), then you pick. I lean to B for Overview and the wizard, because the main question is "is it healthy, and if not, why". |
| 4 | Frontend: plain ES modules (no build) or React/Vite | Plain ES modules. Five screens do not need a toolchain, and a strict CSP is easier without one. |
| 5 | QR rendering: wrap the existing `qrcode-terminal` encoder, or add one small QR package | Wrap the existing encoder behind `qrMatrix(text)` with a breakage test. Add a package only if that proves fragile, and only with your approval. |
| 6 | Admin port number | Default 7422. Say if it clashes with something on your machine; it is configurable. |
| 7 | Session storage in the browser tab (`sessionStorage`, survives reload) vs memory only (new `rc admin` after every reload) | `sessionStorage`. Same exposure to a script in the page, much less annoying. |

## Out of scope for this document

Implementation plan and task breakdown. These go in `docs/superpowers/plans/` after you approve this design and answer the open decisions.
