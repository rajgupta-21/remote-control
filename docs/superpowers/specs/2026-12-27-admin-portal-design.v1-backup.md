# Admin portal (web interface for the daemon) — design

Date: 2026-12-27 · Status: draft for approval

## Why

Today the daemon (`rc`) has no interface of its own. You start it with `node`/`rc supervise`, and everything else happens in the terminal or on the phone. That makes three things hard:

1. **Understanding what the daemon is doing.** Keep-awake state, tunnel health, connected phones and failed logins are only visible through `rc status` or the phone app.
2. **Diagnosing connection problems.** On 2026-12-27 the phone could not reach the laptop. Finding the cause took manual work in the Windows event log: the laptop slept on critical battery, and the Cloudflare quick tunnel was deleted so its address changed (`daemon.log`: "Cloudflare deleted this tunnel ... run rc pair").
3. **Pairing.** The pairing QR is printed only by `rc pair` in a terminal.

The admin portal is a web page served by the daemon itself, opened in the computer's browser. It shows what the daemon is doing, explains problems in plain words, and pairs a phone by QR code.

## Facts about the current code (verified)

- `daemon/src/server.ts` creates one `node:http` server on `127.0.0.1:<config.port>` (default 7420). Handled today: `GET /healthz`, `POST /hook/<uuid>`, the MCP path, and a WebSocket upgrade on `/v1`. Everything else is 404.
- `cloudflared` forwards the public Cloudflare quick tunnel to that same port. So **any route added to this server is reachable from the internet** unless it is explicitly blocked.
- Auth is one 64-hex token (`~/.remote-control/config.json`) checked in the WebSocket `hello` frame. `AuthGuard` (`authguard.ts`) counts wrong tokens per client IP, read from `CF-Connecting-IP` by `clientIp()`.
- Pairing payload comes from `pairPayload(config, httpsUrl)` in `pair.ts`. It contains the token.
- A single-file web page pattern already exists: `daemon/web/board.html`, served by `boardweb.ts`.
- Data sources that already exist as modules: `awake.ts` (`status()`), `tunnel.ts`, `stats.ts`, `usage.ts`, `sessions.ts`, `schedules.ts`, `containers.ts`, `eventlog.ts`, `config.ts`, `update.ts`, `knowledge.ts`, `boards.ts`.

## Goals

- A local web portal at `http://localhost:<port>/admin`.
- Pair a phone from the browser (QR + copyable link).
- A status overview that explains problems (why the lid is not protected, why the tunnel is unhealthy, why the computer slept).
- Live updates without refreshing.
- Reuse existing daemon modules. The portal adds no second copy of any logic.

## Non-goals (first version)

- Reaching the portal from outside the computer (through the tunnel).
- Multi-user accounts or roles.
- Replacing the phone app. The portal is for the person at the computer.
- Changing the phone WebSocket protocol (`/v1`) in any way.

## Anti-goals

- A portal route that the internet can reach through the tunnel.
- A pairing QR or token that appears in a URL, a log, or browser history.
- A new constants or auth system that duplicates the existing one.
- A build pipeline that makes the daemon harder to install or run.

## Security design (the most important part)

The portal shows the pairing token, so it must be reachable only from the computer itself.

| Rule | How |
|---|---|
| Never served through the tunnel | Reject any request that has a `CF-Connecting-IP` header (set only by Cloudflare). Also require `req.socket.remoteAddress` to be loopback (`127.0.0.1` / `::1`). Failing requests get `404`, so the portal's existence is not revealed. |
| Blocks DNS rebinding | Require the `Host` header to be `localhost:<port>` or `127.0.0.1:<port>`. Without this, a web page you visit could make your browser call the portal. |
| Browser session | On first open, the portal sets a random per-daemon-start session cookie (`HttpOnly`, `SameSite=Strict`, `Path=/admin`). The raw daemon token is never put in a URL. |
| CSRF | All write calls (`POST`/`PUT`/`DELETE`) need a CSRF token returned by the page load, sent in a header, plus an `Origin` check. |
| Safe actions | Dangerous actions (rotate token, restart, turn off lid protection) ask for a confirmation in the UI. |
| No secrets in logs | The portal never logs the token or the pairing payload. |
| Rate limiting | Reuse `AuthGuard` for any failed portal authentication. |

Reasoning for the two checks: loopback alone is not enough, because `cloudflared` itself connects from loopback, so every tunnel request also looks local. The `CF-Connecting-IP` header is what tells tunnel traffic apart. This must be covered by tests (see Testing).

**WSL note:** the daemon listens inside WSL on `127.0.0.1`. Windows browsers reach it as `localhost:7420` through WSL2's localhost forwarding. The portal URL is therefore the same on every OS.

## Architecture

```
Browser (on the computer)
   │  http://localhost:7420/admin        local only; tunnel requests get 404
   ▼
server.ts  ── request router ──►  /admin            static page (SPA shell)
                                  /admin/assets/*   JS and CSS
                                  /admin/api/*      JSON API (session cookie + CSRF)
                                  /admin/events     Server-Sent Events (live updates)
                                  /v1               phone WebSocket (unchanged)
   │
   ▼
daemon/src/admin/ (new)  ──►  calls existing modules in-process:
   awake, tunnel, stats, usage, sessions, schedules, containers, eventlog, config, update
```

### New files

| File | Purpose |
|---|---|
| `daemon/src/admin/index.ts` | `handleAdmin(req, res)`: guard, routing, static files. Called from `server.ts` before the 404 fallback. |
| `daemon/src/admin/guard.ts` | The local-only checks, session cookie, CSRF. Small and unit-tested on its own. |
| `daemon/src/admin/api.ts` | JSON endpoints that read from the existing modules. |
| `daemon/src/admin/events.ts` | SSE stream. Pushes a snapshot when something changes and a heartbeat every 15 s. |
| `daemon/src/admin/powerlog.ts` | Reads sleep and wake history (see "Power history"). |
| `daemon/web/admin/` | `index.html`, `app.js` (ES modules), `style.css`. No build step. |
| `daemon/src/constants/` | Portal paths, cookie name and limits go in the existing constants folder, not in each file. |

`server.ts` changes by one call, in the existing `createServer` handler. It already has 1000 lines, so the portal code lives in its own folder.

### Why Server-Sent Events, not another WebSocket

The portal only needs updates flowing from daemon to browser. SSE does this over plain HTTP, reconnects automatically, and needs no new dependency. Writes go through normal `POST` calls.

### Why no build step

The daemon is a small Node program (`ws`, `zod`, MCP SDK, and little else). A React/Vite build would add a toolchain, a `dist/` to ship, and slower installs. Plain ES modules are enough for the planned screens and match `board.html`.

## Admin API (first version)

All under `/admin/api`, JSON, local-only.

| Method + path | Returns / does | Source |
|---|---|---|
| `GET /overview` | Computer name, OS, version, uptime, CPU, memory, battery and charging | `stats.ts`, `version.ts` |
| `GET /awake` | `awake.status()` including `reason` and `detail` | `awake.ts` |
| `POST /awake/lid` | Turn lid protection on or off (CSRF + confirm) | `awake.setLid`, `config` |
| `GET /tunnel` | Current address, health, last change time, address history | `tunnel.ts` |
| `GET /pairing` | Pairing payload, QR as SVG, and the human-readable address | `pair.ts` |
| `POST /pairing/rotate` | New token (disconnects every phone; confirm) | `config.ts` |
| `GET /clients` | Connected phones: IP, connected since, last seen | `server.ts` client list |
| `GET /security` | Failed-token counts, blocked IPs, alarm state | `authguard.ts` |
| `GET /power-history` | Recent sleeps and wakes with reasons | `powerlog.ts` |
| `GET /logs?lines=&level=` | Tail of `daemon.log` | file |
| `GET /sessions` | Session summaries | `sessions.ts` |
| `GET /usage` | Usage per day | `usage.ts` |
| `GET /events` | SSE stream of the above changing | `events.ts` |

An endpoint is added only when its screen is built. Request and response shapes are documented in `docs/protocol.md` under a new "Admin portal" section when implemented.

### Pairing QR

The QR is drawn from `pairPayload()` as an SVG on the server. The `qrcode-terminal` package already in dependencies draws terminal text only, so an SVG renderer is needed. The decision is to write a small SVG renderer from the QR matrix rather than add a package. If that proves large, adding one small QR library is the fallback, and that needs your approval since it adds a dependency.

The page shows a warning when the tunnel address changed since a phone last paired, since that is what breaks a phone's connection.

### Power history

On Windows and WSL the portal reads the Windows System log through `powershell.exe` (events 42 sleep, 1 wake, 524 critical battery, 187 suspend API), the same events used for the 2026-12-27 diagnosis. On Linux it reads `journalctl` and on macOS `pmset -g log`. Each backend is a small function returning `{ time, kind, reason }`. This is read-only and best effort: if the command fails, the screen says why and nothing else breaks. The existing platform split (`daemon/src/platform/`) is the place for the per-OS functions.

## Screens

**Tier 1 — first version**
- **Overview:** status cards for daemon, tunnel, keep-awake, battery, phones. Each problem card states the cause in plain words (for example "Battery is at 10% and not charging, the computer will sleep at 5%").
- **Pair a phone:** QR, copy link, address-changed warning, rotate token.
- **Connection:** tunnel address and history, connected phones, failed attempts.
- **Power:** keep-awake state, lid switch, sleep and wake timeline with reasons.

**Tier 2 — second step**
- Sessions (state, pending approvals, diffs), usage, live logs with filter, settings (lid timeout, ask-before level, safe restart), schedules, containers.

**Tier 3 — later**
- Boards and knowledge graph views, update check and apply, device management.

## Required states for every screen

Each screen must have a loading state, an empty state, and an error state. The portal must also show a clear "Daemon restarting / disconnected" banner when the SSE stream drops, and reconnect on its own.

## Testing

- `guard.ts`: unit tests for each rule: loopback request allowed; request with `CF-Connecting-IP` rejected; wrong `Host` rejected; missing or wrong CSRF rejected; cookie flags set.
- An integration test against `server.ts`: a request through a simulated tunnel header gets 404 on every `/admin` path, and `/v1` still works.
- `api.ts`: tests with the existing module fakes used in `daemon/test/`.
- `powerlog.ts`: parsing tests with saved sample output for each OS.
- Run with `npm test` and `npm run typecheck` in `daemon/`.

## Rollout and risks

- The portal is on by default but local-only. A config switch `adminPortal` (default `true`) lets you turn it off.
- Restarting the daemon cuts rc connections, including a conversation with Claude through rc. Daemon changes are done last, and you restart rc yourself, as in earlier work.
- Risk: **the tunnel exposure.** Mitigation is the header check, the `Host` check and tests that fail if a tunnel-style request ever reaches a portal route.
- Risk: **power-history commands differ by OS and may be slow** (`powershell.exe` takes about a second). Mitigation: cached for 60 s and loaded only when the Power screen opens.
- No database or schema changes. No new dependency is planned except the possible QR renderer above.

## Open decisions (need your choice before implementation)

| # | Decision | Recommendation |
|---|---|---|
| 1 | First-version scope: Tier 1 only, or Tier 1 + 2 | Tier 1, then Tier 2 as a second step |
| 2 | Access: local-only, or also reachable through the tunnel with a password | Local-only now. Remote access later as its own design, since it adds a login system and a larger attack surface |
| 3 | Visual design: A) sidebar and cards, B) single status-first page, C) dark console style | Make 2–3 design options as a board in rc first, then you pick |
| 4 | Frontend: plain ES modules (no build) or React/Vite | Plain ES modules |
| 5 | QR rendering: own small SVG renderer or add one small package | Own renderer, fall back to the package with your approval |

## Out of scope for this document

Implementation plan and task breakdown. These go in `docs/superpowers/plans/` after you approve this design and answer the open decisions.
