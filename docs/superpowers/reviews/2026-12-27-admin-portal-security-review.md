# Admin portal: security review of the design

Date: 2026-12-27 · Reviewer role: penetration tester (design review against the real code)
Reviewed: `docs/superpowers/specs/2026-12-27-admin-portal-design.md`
Checked against: `daemon/src/server.ts`, `authguard.ts`, `tunnel.ts`, `pair.ts`, `config.ts`, `preview.ts`, `boardshare.ts`, `boardweb.ts`, `notesmcp.ts` (header and gate), `files.ts`, `platform/*`, `daemon/bin/rc.ts`, `docs/protocol.md`, and the real `~/.remote-control/daemon.log` (read only).

## How this review was done (and its limits)

- Read-only. I did not touch the daemon, cloudflared, port 7420, 7421, or any tunnel.
- To test HTTP parsing I started a **throw-away Node HTTP server on a random free port** inside a temporary script (deleted afterwards) and sent it raw requests. It uses the same `node:http` parser as `server.ts` (Node v22.23.3). I also ran `new URL(...)` on sample strings. Nothing else was run.
- **CONFIRMED** means I saw it in the code, or reproduced the behaviour on the throw-away server. **HYPOTHETICAL** means it follows from the design or from how other software behaves (browsers, Cloudflare, WSL), and I could not prove it without touching live services.
- Why this matters more than a normal admin page: the pairing token gives full control of the computer. The phone protocol has terminals, file reads, git, and session prompts. So **anyone who gets the token gets a remote shell.** The portal shows that token. Treat the portal as a "remote shell credential viewer".

## Severity scale

Critical = remote takeover with no pre-conditions. High = takes the token or crashes the daemon with a realistic attacker. Medium = needs a local foothold or a user mistake. Low = hardening. Info = note.

## Summary table

| ID | Sev | Type | One line |
|---|---|---|---|
| C-01 | High | Confirmed (existing) | A malformed request path (`//[`) makes `new URL()` throw inside the HTTP handler and can crash the daemon |
| C-02 | Medium | Confirmed (existing, hits the design) | Path parsing differs between raw `req.url` and `new URL()`: absolute-URI, `//host/`, backslash |
| C-03 | Medium | Confirmed (existing) | No `Origin` check on the `/v1` WebSocket: any web page can lock out `127.0.0.1` for 1 hour, which also breaks local `/mcp` and would break the portal |
| C-04 | Medium | Confirmed (existing, hits the design) | `AuthGuard` key for local callers is spoofable and shared, so "reuse AuthGuard" for the portal is unsafe |
| C-05 | Medium | Confirmed | Token rotation does not drop connected phones, and the old phone then gets its own IP blocked for 1 hour |
| C-06 | Low | Confirmed | `previewOpen` accepts any port, including the daemon port (7420) and the metrics port (7421); the portal's safety then depends on one incidental header pass-through |
| C-07 | Low | Confirmed | Unauthenticated WebSocket clients can send 8 MB frames and open unlimited sockets |
| C-08 | Low | Confirmed | `saveConfig` is not atomic; `loadConfig` can silently invent a new token that it does not save |
| C-09 | Low | Confirmed | Log injection and unbounded log file (6 MB today, no rotation); `rc status` greps the log for `[rc] ALARM` |
| C-10 | Info | Confirmed | `CF-Connecting-IP` header behaviour on duplicates, empty value, HTTP/1.0 (measured) |
| C-11 | Info | Confirmed | The real `daemon.log` does not contain the token |
| H-01 | High | Design flaw | The "session cookie on first open" is not authentication; any local process gets it |
| H-02 | High | Hypothetical | Stored XSS from agent output turns into token theft and a remote shell |
| H-03 | Medium | Hypothetical | The local-only guard is a deny-list on one header plus a `Host` check; both can be defeated by common tunnel settings |
| H-04 | Medium | Hypothetical | `SameSite=Strict` does not stop other `localhost` ports; cookies are shared by all ports |
| H-05 | Medium | Hypothetical | Pairing QR leaks: clipboard history, screen share, screenshots, browser extensions, cache |
| H-06 | Medium | Hypothetical | Clickjacking and framing are not in the spec |
| H-07 | Medium | Hypothetical | Other things that can reach 127.0.0.1:7420 (Windows users and processes, WSL processes, extensions) |
| H-08 | Medium | Hypothetical | Static file serving and log endpoint: path traversal if built from the URL |
| H-09 | Medium | Hypothetical | Power-history backends: PATH hijack, argument injection, output size and cost |
| H-10 | Medium | Hypothetical | SSE and log tail: connection exhaustion, slow-reader memory growth, big log reads |
| H-11 | Low | Hypothetical | "Confirm" for dangerous actions is only in the UI |
| H-12 | Info | Hypothetical | HTTP request smuggling: no path found |

---

# A. CONFIRMED (seen in code or reproduced on a throw-away server)

## C-01 · High · A bad request path can crash the daemon

**What.** The request handler calls `new URL(req.url ?? '/', 'http://x')` with no `try/catch`. `new URL()` throws on some strings that the Node HTTP parser still accepts. A throw inside the `'request'` listener is an uncaught exception, and the daemon has no `uncaughtException` handler.

**Evidence.**
- `daemon/src/server.ts:939`, `:941`, `:955` (the `upgrade` handler) all call `new URL(...)` bare.
- `grep -rn "uncaughtException\|unhandledRejection" daemon/src daemon/bin` finds nothing.
- Throw-away server test (same parser): `GET //[ HTTP/1.1` is **delivered** to the handler with `req.url === "//["`.
- `new URL('//[', 'http://x')` **throws**. So do `http://[`, `//`, `//%zz/`, `http://a b/`, `http://:99999999/`.
- Only POST requests reach line 939's second `new URL` (`hm` is computed only for POST), but line 941 runs for **every** method, and line 955 for every upgrade.

**Attack in simple words.** Anyone who can send one odd request line can kill `rc`. Locally, a web page can do it: `fetch('http://localhost:7420//[')` (the browser keeps the path). Through the tunnel it is likely too, because the tunnel URL is public. I did not send it to the live tunnel, so the remote part is **unproven**: Cloudflare may reject the path first. The supervisor restarts the daemon, but every phone connection and running session drops. The portal would add another `new URL` call and make this worse.

**Fix for the spec.** Add a shared helper, for example `requestPath(req): string | null`, in one place (constants folder pattern, `daemon/src/http/`), that:
1. checks the raw `req.url` with a strict pattern before parsing: must start with exactly one `/`, no `\`, no control characters, length ≤ 2048;
2. wraps `new URL` in `try/catch` and returns `null`;
3. is used by `/healthz`, `/hook`, `/mcp`, `/v1` upgrade and the admin router. `null` answers `400` (or `socket.end('HTTP/1.1 400 ...')` on upgrade).
Add a test: raw request `GET //[` must get a `400` and leave the server running. This is a pre-existing bug, so fix it in the same change as the portal (the portal depends on the same parsing).

## C-02 · Medium · Raw `req.url` and `new URL()` disagree about the path

**What.** The existing code mixes `req.url === '/healthz'` (raw) with `new URL(req.url).pathname` (parsed). The spec says only that `handleAdmin` is "called before the 404 fallback" and does not say which one it uses. If the guard and the router read the path in different ways, a request can pass one and land on the other.

**Evidence (measured with `new URL(x, 'http://x')`).**

| Raw request target | Parsed `pathname` |
|---|---|
| `http://localhost:7420/admin` (absolute-URI form) | `/admin` (host `localhost:7420`) |
| `//evil.com/admin` | `/admin` (host `evil.com`) |
| `\\x/admin` and `/admin\..\v1` style | backslashes become `/`, so `/admin/../v1` becomes `/v1` |
| `/%61dmin`, `/ADMIN`, `/admin;x`, `/admin%2f..%2f` | unchanged, so they are **not** `/admin` (good, but do not decode again) |

The throw-away server also showed: an absolute-URI request `GET http://localhost:7420/admin` with `Host: evil` is delivered as-is, and HTTP/1.0 with no `Host` header is delivered with `host === undefined`.

**Attack in simple words.** A guard that checks `req.url.startsWith('/admin')` misses `//x/admin` (admin served, guard skipped). A router that uses the parsed path and a guard that uses the raw path can disagree the other way. Either gives a way to reach an admin handler without the local-only checks, or to reach a non-admin handler with admin assumptions.

**Fix for the spec.** One rule: parse once with the C-01 helper, then use that single `pathname` for guard, router and static files. Reject (404) any target that does not match `^/[A-Za-z0-9._~\-/%]*(\?.*)?$`, anything starting with `//`, anything containing `\`, `%2f`, `%5c`, `%00`, or `..` segments after one decode. The guard must run **first** for every path that starts with `/admin` after normalisation, and **also** for every path that does not match any known route (so unknown paths never reach admin code). No second decode. Add tests for the rows in the table above.

## C-03 · Medium · No `Origin` check on the WebSocket; a web page can block local callers for 1 hour

**What.** `http.on('upgrade')` checks the path and the block list only. It never looks at `Origin`. Browsers always allow a page to open `ws://localhost:7420/v1`. The page cannot log in (it has no token), but each wrong `hello` calls `guard.fail(ip)`. For a local connection `clientIp()` falls back to `req.socket.remoteAddress`, which is `127.0.0.1`. After 5 failures in 10 minutes, `127.0.0.1` is blocked for 1 hour.

**Evidence.**
- `server.ts:953-958` (no Origin check), `server.ts:872-874` (`guard.fail(ip)` on bad token), `authguard.ts:45-49` (`clientIp` fallback), `constants/index.ts:15-17` (5 fails, 10 min window, 1 h block).
- `blocked(ip)` is checked first by `/hook` (`server.ts:919`), `/mcp` (`:944`) and `/v1` (`:956`). Local agent sessions call `/mcp` from `127.0.0.1` (see `notesmcp.ts` header), so they get `429` during the block.

**Attack in simple words.** You visit any web page. Its script opens 5 WebSockets to `localhost:7420` and sends junk. For the next hour all local callers (the AI sessions' notes/board tools, local webhooks) get 429. If the portal reuses the same guard (the spec says it will) the portal itself is locked out too. The phone is not affected, because its IP comes from `CF-Connecting-IP`.

**Fix for the spec.**
1. In the `upgrade` handler, if an `Origin` header is present and it is a browser origin (`http(s)://...`), answer 403 for `/v1`. The phone app is a native WebSocket client and sends no `Origin`; check `docs/protocol.md` and the Android client before enabling this (protocol is unchanged, this only rejects browsers). Add a test.
2. Do not count local-socket failures in the same bucket as tunnel clients (see C-04).

## C-04 · Medium · `AuthGuard` is the wrong tool for local portal traffic

**What.** `clientIp()` trusts `CF-Connecting-IP` whenever it is present and non-empty, even on a direct local connection, and uses the socket address otherwise. Two problems:
1. A local process (or a web page via a tunnel-like proxy) can send `CF-Connecting-IP: <random>` on every request, so it **never** hits a block, and it can fill `fails` / `blockedUntil` maps (they only shrink on block or expiry, so memory grows with unique values).
2. All honest local traffic shares one key, `127.0.0.1`.

**Evidence.** `authguard.ts:45-49`; `fails` map is never pruned except when an IP reaches the limit (`:23-34`).

**Attack in simple words.** A local attacker brute-forces the portal's session secret with a different fake IP each time, or fills memory slowly. A web page can use the shared `127.0.0.1` bucket to lock the owner out (C-03).

**Fix for the spec.** The spec's row "Rate limiting: Reuse `AuthGuard`" should become: use a **separate** `AuthGuard` instance for the portal, keyed by a constant (`'admin'`), not by `clientIp()`; for the portal ignore `CF-Connecting-IP` completely (a request that has it is rejected before auth anyway). Use a fail limit with a short block (for example 5 fails then 60 s), not 1 hour, so a hostile web page cannot lock the owner out for long. Also add pruning of stale keys to `AuthGuard` (small change, same file).

## C-05 · Medium · Token rotation: phones stay connected, then the old phone gets blocked

**What.** `POST /pairing/rotate` is described as "New token (disconnects every phone)". The code does not do that by itself.

**Evidence.**
- `server.ts:872` compares `msg.token` to `config.token` only in the `hello` step; once `authed = true` (`:884`) the socket is never re-checked. Changing `config.token` does **not** close open sockets. No rotate code exists today (`grep rotate server.ts` finds none for the token).
- A phone that reconnects with the old token gets `guard.fail(ip)` on each attempt (`:873`). After 5 failures (mobile apps retry fast) its IP is blocked for 1 hour (`authguard.ts:28-30`). `blocked()` is checked before the token (`:956`), so even after the user scans the **new** QR the phone is still blocked until the hour ends.
- `config.token` is also copied into preview cookies? No: preview cookies are separate (`preview.ts:54`), board-share tokens are separate (`boardshare.ts:93`), and `/mcp` secrets are per-session. So rotation does **not** invalidate those; the spec should say so.

**Attack in simple words.** The owner rotates the token because a phone was stolen. The stolen phone **keeps its open connection** and keeps full control until the daemon restarts. And the honest new phone, which still holds the old token for a moment, ends up blocked for an hour.

**Fix for the spec.**
1. Define rotation exactly: generate the new token, write it with an atomic write (see C-08), set `config.token`, then `wss.clients.forEach(ws => ws.close(CLOSE_UNAUTHORIZED, 'token rotated'))`, `clients.clear()`, `containers.stopOwner`, terminals and previews owned by those sockets are stopped, and `broadcastMachine` is not sent to old sockets.
2. Clear the block entry for the **rotating** device's IP, or better: do not count a hello whose token equals the *previous* token as a guess (keep the old token's hash for 10 minutes only for this purpose, and answer a clear `token_rotated` error). Add `AuthGuard.reset(ip)` (small).
3. Say in the spec what is **not** reset: board-share links, preview cookies, MCP session secrets, webhook secrets. Offer "also stop all board links and previews" in the confirm dialog.
4. Test: a connected socket is closed after rotation, and a hello with the old token is rejected.

## C-06 · Low · `previewOpen` can tunnel any local port, including the daemon's own

**What.** `previewOpen` takes any integer port that has a listener (`preview.ts:270`, `server.ts:738`). Nothing excludes 7420 (the daemon), 7421 (cloudflared metrics, `constants/index.ts:22`), or a future admin port. A paired phone can open a public cloudflared tunnel whose backend reaches those ports. `PreviewProxy.upstreamHeaders` rewrites `Host` to `localhost:<target>` (`preview.ts:85`), which would **satisfy the spec's Host check**. The only thing still blocking `/admin` would be the `CF-Connecting-IP` header, which passes through only because `{ ...h }` copies every incoming header (`preview.ts:85`). Nobody wrote that down as a security feature.

**Attack in simple words.** Today the preview needs the preview cookie (given to a paired phone), and a paired phone can already run a shell, so this is not a new privilege. But it means the portal's safety depends on a side effect of unrelated code. If someone later strips "cf-*" headers in the proxy (a reasonable-looking cleanup), the portal is public.

**Fix for the spec.** (a) Refuse `previewOpen` and `ports` entries for the daemon port, the metrics port and the admin port (put the deny-list in `PreviewManager.open`, with the numbers in the constants folder). (b) Add an integration test: send the portal request through a real `PreviewProxy` instance pointed at the daemon port and expect 404. (c) Prefer the separate listener in H-03.

## C-07 · Low · Unauthenticated WebSocket resource use

**What.** Before `hello`, a client can send frames up to `WS_MAX_PAYLOAD` = 8 MB (`constants/index.ts:7`, `server.ts:952`), and there is no cap on open sockets. The hello timeout is 5 s (`:11`), so each socket lives 5 s, but many can be opened at once.

**Attack in simple words.** A few hundred connections each sending a big frame can use gigabytes of memory for a few seconds. This works from the public tunnel. The same applies to a portal SSE endpoint (H-10).

**Fix.** Set a small `maxPayload` until authenticated (for example 8 KB; `ws` cannot change it per socket, so either check `data.length` in the first message and close, or make a second `WebSocketServer` for the first frame), and cap pre-auth sockets (for example 20 total). Not portal-specific; list it as a follow-up.

## C-08 · Low · Config write is not atomic; token can change without being saved

**What.**
- `saveConfig` uses `writeFileSync(file, ...)` directly (`config.ts:303-311`). A crash or power loss during the write leaves a truncated file. `loadConfig` then throws in `JSON.parse` at start (`config.ts:281`), and the supervisor loops. Rotation would make this more likely, since it is the first write that matters to security.
- `loadConfig`: if the file exists but has no `token`, a new random token is returned (`config.ts:285`) but **not saved**. Every restart changes it until something calls `saveConfig`.
- `saveConfig` is called from several handlers (`server.ts:573, 582, 637`). They run in one process, so they do not interleave inside one call, but the `rc` CLI (`rc pair`) reads the file separately.

**Fix for the spec.** For rotation: write to `config.json.tmp` with mode `0600`, `fsync`, then `rename` over the original (atomic on Linux; use the same on Windows). Save immediately in `loadConfig` when it invents a token.

## C-09 · Low · Log injection and unbounded log

**What.** The daemon writes plain text to `daemon.log` and some lines contain attacker- or agent-controlled text with no escaping: `server.ts:213` (`dropped notice with unknown topic ${String(n.topic)}`), `sessions.ts:181, 713, 735` (error messages that can include prompt or CLI text), cloudflared stderr (`tunnel.ts:149`). A value that contains a newline can forge a line such as `[rc] ALARM: ...`. `rc status` greps the last 200 000 characters for `[rc] ALARM` (`bin/rc.ts:129`) and prints a scary warning. The planned portal screens "failed logins" and a log tail would show forged lines as real.
The log has no rotation: it is 6.3 MB today (`~/.remote-control/daemon.log`), with about 6 000 cloudflared lines. `rc status` reads the whole file into memory (`readFileSync`) just to look at the last 200 KB.

**Fix for the spec.**
- Portal log tail: read only the last N bytes with `fs.open` + `read` at `size - N` (N ≤ 256 KB), split on `\n`, cap lines to ≤ 500 and each line to ≤ 2000 characters, strip control characters (`\x00-\x08\x0b-\x1f\x7f`, and ESC sequences) on the server, and render with `textContent`.
- The portal must **not** derive security state (alarm, failed logins) from log text. Use the in-memory `AuthGuard` (it already has `alarm()`); add small getters for the counts.
- Parameters: `lines` integer 1..1000 (default 200), `level` from a fixed allow-list; reject everything else with 400. There must be no `file=` or `path=` parameter, ever.
- Log rotation: out of scope here, but note it in "Risks".

## C-10 · Info · Measured behaviour of the header checks (throw-away server, Node 22.23.3)

| Request | What the handler sees |
|---|---|
| Two `Host:` headers (`localhost:7420`, then `evil.com`) | `req.headers.host` = **the first one** |
| Two `CF-Connecting-IP` headers (any case) | one string joined with `, ` (e.g. `1.1.1.1, 2.2.2.2`), **not an array** |
| `CF-Connecting-IP:` (empty) or only spaces | empty string `""` (falsy) |
| HTTP/1.0 request with no `Host` | `host` is `undefined` |
| `Content-Length` together with `Transfer-Encoding: chunked` | Node answers `400 Bad Request` (no smuggling through Node itself) |
| Absolute-URI request line | `req.url` is the full URL, `Host` header is separate and unchecked by Node |

Consequences for the spec:
- "Reject any request that has a `CF-Connecting-IP` header" must test **presence** (`!== undefined`, or scan `req.rawHeaders` case-insensitively), not truthiness. An empty value is still a tunnel signal. A test is needed for the empty value.
- `clientIp()` has an `Array.isArray` branch that can never run (`authguard.ts:47`). Harmless.
- Multiple `Host` headers: the first wins, so `Host` must be compared with exact string equality after lower-casing, and a request with a `rawHeaders` count of `host` != 1 should be rejected.
- HTTP/1.0 without `Host` must be rejected (`undefined` is not equal to the allow-list), which the spec does implicitly, but write a test.

## C-11 · Info · The token is not in the daemon log

I checked that the current token string does **not** appear in `~/.remote-control/daemon.log` (checked by exact match, without printing it). The 573 lines with a 64-hex string are cloudflared `Checksum` lines. `daemon.log` is in a `0700` folder. The spec's "never log the token" rule holds today, so keep it: add a unit test that scans portal handler output and a captured `console.error` during a pairing request for the token and the payload.

---

# B. HYPOTHETICAL or DESIGN-LEVEL (reasoned, not proven on a live system)

## H-01 · High · "Session cookie on first open" is not authentication

**What.** The spec says: "On first open, the portal sets a random per-daemon-start session cookie". That means any caller who passes the local-only checks gets a valid cookie by just asking. The checks (loopback, no `CF-Connecting-IP`, right `Host`) say "this request came from this computer", not "this is the owner". The thing behind the cookie is the pairing token, which is a shell.

**Who can reach it** (see also H-07): any process on the machine, other Windows users (WSL2 localhost forwarding is shared by all Windows users on the machine), other WSL distros, sandboxed apps that allow loopback, containers with host networking, browser extensions with host access to `localhost`, and the AI agents' own shell tools (they run as you and can `curl` it). A process running as **another** user cannot read `~/.remote-control/config.json` (mode 0600, folder 0700), but **can** use the portal. So the portal is a **new privilege escalation path** for other local users and for confined processes. It is not new for processes running as you (they can read the file).

**Fix for the spec (pick one, recommend the first).**
1. **Launch code.** The daemon creates a one-time random code at start (and on request) and the user opens the portal with `rc admin` (new CLI command), which writes a 0600 file `~/.remote-control/admin-launch` (code + expiry 60 s) and opens `http://localhost:7420/admin#<code>`. The URL **fragment** (`#...`) is never sent to the server, never in `Referer`, and not in server logs. The page script POSTs the code once to `/admin/api/session`, the server deletes the file and the code, and returns the session. The page then calls `history.replaceState` to remove the fragment. The code is 128 bits, one-time and valid for 60 s, so it is not the daemon token and does not break the spec's anti-goal "token in a URL, a log, or browser history". Since the Windows browser cannot read the WSL file, `rc admin` (running in WSL) is the one that opens the browser (`explorer.exe`/`wslview`) or prints the URL.
2. Or require typing a short PIN shown only in the terminal (`rc admin` prints a 6-digit PIN valid 2 min). Weaker (guessable) but simpler; needs strict rate limiting (C-04).
3. Weakest: keep "first open" cookie, and document that any local process is trusted. I would not accept this for a page that shows a shell credential.
Also: per-start random session secret must be 256-bit, stored only in memory, compared with `timingSafeEqual` (the code already has `tokenOk`), expire after idle (30 min) and absolute (8 h) time, and be invalidated by rotate.

## H-02 · High · Stored XSS from agent output

**What.** The portal will display session titles, prompts, file paths, commit messages and diffs (Tier 2), and log lines. All of them can contain text written by an AI agent, by a repository (a commit message from a cloned repo), by a file name (names can contain `<`, quotes, newlines), or by a web page the agent read (prompt injection). If any of it reaches `innerHTML`, a script runs in the portal's origin. That script can call `GET /admin/api/pairing` (same origin, valid cookie, CSRF token readable from the page), read the token, open `ws://localhost:7420/v1`, send `hello`, and open a terminal. Result: **remote shell from a poisoned commit message.**

**Fix for the spec (make these rules, not advice).**
- A rule in the spec: **no `innerHTML`, `outerHTML`, `insertAdjacentHTML`, `document.write`, `eval`, `new Function`, or string-based `setTimeout` anywhere in `daemon/web/admin/`.** Build the DOM with `createElement` and `textContent`. Add a unit test that greps the folder for these tokens and fails (cheap, runs in `npm test`).
- The QR SVG: do not insert server-provided SVG with `innerHTML`. Return the QR **matrix** (array of booleans, or a base64 of bits) in JSON and let the page draw `<rect>` elements with `createElementNS`, or return `image/svg+xml` and show it with `<img src="blob:...">`. Never put free text into the SVG.
- CSP on every portal response: `default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; object-src 'none'`. No `'unsafe-inline'` (unlike `boardshare.ts:47`, which needs it for its single-file page; the portal is multi-file, so it does not). That means no inline `<script>`, no inline `style=` attributes set from HTML (style via the DOM `.style` property is allowed under CSP).
- `X-Content-Type-Options: nosniff`, and the server decides `Content-Type` from a fixed map (H-08).
- Sanitise data also on the server side for control characters (see C-09), because the log tail goes into `textContent` but a terminal-like view may later interpret escape codes.
- A separate **origin** for the portal (separate port, see H-03) means XSS in the portal cannot call `/mcp` or `/hook` on the same origin with the page's credentials; with one port they share the origin.

## H-03 · Medium · The local-only guard is a deny-list plus a spoofable `Host`; use a separate listener

**What.** The guard's two positive facts are weak:
1. "No `CF-Connecting-IP`" is a **deny-list on one header** that Cloudflare adds today. It fails open if the header is missing for any reason. Other tunnels (ngrok, Tailscale Funnel, a reverse proxy the user adds later, `cloudflared access`, cloudflared's `--http-host-header`) do not add `CF-Connecting-IP`.
2. "`Host` must be `localhost:<port>`" is **defeated by a one-line setting**: cloudflared `--http-host-header localhost:7420` (or `httpHostHeader` in config; users add it to make dev servers work) and the preview proxy (`preview.ts:85`) both rewrite `Host` to exactly that value.
So if someone sets that flag or any other proxy is used, **both** checks can pass for internet traffic. The spec's reasoning paragraph is correct that loopback alone is not enough, but the pair of header checks is also not enough on its own.

I also looked at the other two tunnels:
- **Board share tunnels** (`boardshare.ts:93-111`): each share has its **own** `createServer` on `127.0.0.1:0` (random port) that serves only `/b/<token>/...` and a WebSocket on `/b/<token>/ws`. Everything else is 404 (`:189`). Cloudflared is pointed at that random port, **not** at 7420. They cannot reach `/admin`. Good. They also set `no-store`, `nosniff`, `no-referrer`, `X-Frame-Options: DENY` (`:187, :193`): a good template for the portal.
- **Preview tunnels** (`preview.ts:76, 219`): a cookie-gated proxy on a random port forwarding to **any** local port the phone chooses (C-06). That is the only second path to 7420.
- **The main tunnel** (`tunnel.ts:143`): `--url http://127.0.0.1:<port>`, same port as the portal. This is the exposure the spec describes.

**Fix for the spec (primary recommendation).** Do **not** serve the portal on the same port as the tunnel target. Start a second `http.createServer` for the portal on its own loopback port (for example `config.adminPort`, default 7422, `127.0.0.1` only), as `boardshare.ts` already does. cloudflared is never given that port, so the tunnel **cannot** reach it, no matter what headers or tunnel software are used. Keep the `CF-Connecting-IP` and `Host` checks as a second layer. Also deny the admin port in `previewOpen` (C-06). Benefits: removes the largest risk in the spec, gives the portal a separate browser origin (H-02, H-04), and lets the portal's guard be a short, easy-to-test module. Cost: one more port to choose and show; the "server.ts changes by one call" claim becomes "starts one more server", still small. If you still want one port, then at least: positive checks only (exact Host, loopback address from a fixed list, **no** `cf-*`, `x-forwarded-*`, `forwarded`, `true-client-ip`, `cdn-loop`, `via` headers, scan `rawHeaders`), reject if `Host` count != 1, reject absolute-URI targets, and keep the integration test through `PreviewProxy` (C-06).

Also note for the allow-list: `::1` cannot occur because the daemon listens on `127.0.0.1` only (`server.ts:961`, `LOCALHOST`). An IPv4-mapped address such as `::ffff:127.0.0.1` cannot appear on an IPv4 socket either. Compare `remoteAddress` with exact strings (`'127.0.0.1'`), never `startsWith('127.')`, and do not use `includes()` or an unanchored regex for `Host`.

## H-04 · Medium · `SameSite=Strict` does not mean "same origin"

**What.** Cookies are not scoped by port, and "same-site" ignores ports. A page at `http://localhost:3000` (your own dev server, an agent-written app, a preview) is **same-site** with `localhost:7420`. So:
- Cookies for `localhost` (including `Path=/admin`) are sent to **every** localhost port when the path matches, and any localhost server can set or overwrite a cookie of the same name (cookie tossing). A malicious or buggy dev server can make the portal reject the real cookie (denial of service), and can **read** it if it serves `/admin/...` itself and the browser navigates there.
- Cross-origin `fetch` from `localhost:3000` to the portal carries the cookie (same-site). The response is unreadable (no CORS headers), but a **state-changing** request still lands unless CSRF/Origin is enforced. The spec has CSRF plus an `Origin` check, which is right. It must be an exact match including the **port**.

**Fix for the spec.**
- `Origin` check: required on every non-GET request (missing `Origin` = reject, do not treat as local), exact string match against `http://localhost:<port>` and `http://127.0.0.1:<port>`. Also check `Sec-Fetch-Site` is `same-origin` when present.
- Do not rely on cookies at all if you can: after the launch-code exchange (H-01) keep the session secret in JS memory and send it as `Authorization: Bearer ...` or `X-Admin-Session`. Custom headers force a CORS preflight, which the portal never answers, so cross-origin writes are impossible, and no cookie can leak to other ports. The cost: `EventSource` cannot set headers, so use `fetch()` with a streaming reader for the live stream (about 20 lines).
- If you keep a cookie: name `__Host-rc_admin` is not possible (needs `Secure`, `Path=/`; Chrome and Firefox do allow `Secure` on `http://localhost`, but Safari does not), so use `HttpOnly; SameSite=Strict; Path=/admin` as the spec says **and** the header-token above for writes, and the server must reject a cookie unless the matching custom header is present.
- Content-Type of JSON POSTs must be `application/json` (a simple cross-site form cannot send it).

## H-05 · Medium · The pairing QR and the token leak in many quiet ways

| Leak path | Why | Fix |
|---|---|---|
| Clipboard | "copy link" puts the full payload (with the token) on the clipboard; Windows clipboard history (Win+V) and cloud clipboard can keep it and sync it to other devices | The payload is JSON, not a link. Do not offer "copy the payload". Offer "copy" only with a 60 s timer that overwrites the clipboard with an empty string (`navigator.clipboard.writeText('')`), and warn about clipboard history. Prefer showing the QR only. |
| Screen share / screenshot / over-the-shoulder | The QR stays on screen | Hide by default; "Show for 60 s" button; auto-hide when the tab loses focus or the page is idle; blur on `visibilitychange`. |
| Browser cache and history | `GET /admin/api/pairing` response could be cached or stored by the browser, extensions, or a local proxy | `Cache-Control: no-store, max-age=0`, `Pragma: no-cache` on **all** portal responses; use `POST /admin/api/pairing` (never in the URL, not prefetchable), with CSRF. |
| `Referer` | The page links out | `Referrer-Policy: no-referrer`; no external links, no external images, no fonts (the CSP already blocks them). |
| Server and tunnel logs | A URL with the token would land in logs | Keep the "no token in URL" rule and add: the launch code is in the fragment only (H-01). Never log request bodies. |
| Browser extensions | Any extension with access to `localhost` can read the DOM | Cannot be fully fixed. Say so in the spec's risks: tell the user to use a clean browser profile for the portal. Also use an `<img>`/`<canvas>` that is drawn only while visible. |
| Long-lived token | The token never expires and one token is shared by all phones | Out of scope for the portal (protocol change), but list it as a known limit: any leaked QR is valid until rotation. This is why rotation must really disconnect (C-05). |
| Tunnel address | The payload contains the public `wss://...trycloudflare.com/v1` | Not secret by itself, but together with the token it is full access. Treat the QR as secret. |
| The address-changed warning | "tunnel changed since a phone last paired" needs a stored record | Store only a hash or the host, never the token. |

## H-06 · Medium · Clickjacking and framing

**What.** The spec has no `X-Frame-Options` / `frame-ancestors`. Another page, including one on another localhost port (same-site, so the cookie is sent), could frame `/admin` and trick the owner into clicking "Rotate token" or "Turn off lid protection" in the framed page.

**Fix.** On every portal response: `Content-Security-Policy: ... frame-ancestors 'none'` **and** `X-Frame-Options: DENY` (old browsers). Also `Cross-Origin-Opener-Policy: same-origin`, `Cross-Origin-Resource-Policy: same-origin`, `Permissions-Policy: camera=(), microphone=(), geolocation=(), clipboard-read=()`. Add a test that every portal response (HTML, JS, CSS, JSON, SSE, 404) carries them. The spec's confirmation dialogs must be real in-page dialogs that need a typed word or a second click with a short delay, not `confirm()` only; and the server (H-11) must check.

## H-07 · Medium · What else can reach `127.0.0.1:7420`

| Source | Can reach it? | Consequence / mitigation |
|---|---|---|
| Other WSL processes and distros (WSL2 shares the loopback of the VM) | Yes | Same as H-01; launch code. |
| Windows processes, including **other Windows users** | Yes. WSL2 "localhost forwarding" relays Windows `127.0.0.1:7420` into WSL. In WSL the connection shows as `remoteAddress 127.0.0.1`, so it cannot be told apart from a local WSL process. | The `remoteAddress` check gives no protection here; only a secret does (H-01). |
| Web pages in your browser | Yes (browser can connect to localhost). Cannot read responses without CORS | DNS rebinding blocked by exact `Host`; plus Origin check, no CORS headers ever, and (C-03) the WebSocket needs an Origin check. Chrome's Private Network Access rules do not cover all cases, so do not rely on them. |
| DNS rebinding | A page at `evil.com` that re-resolves to 127.0.0.1 sends `Host: evil.com:7420` | Blocked by the exact `Host` check. Reject anything that is not exactly `localhost:7420` or `127.0.0.1:7420` (also reject `localhost.`, `[::1]`, uppercase variants only if you lower-case first). |
| Browser extensions | Yes, with host permission | Cannot be blocked; see H-05. |
| Containers (`docker run --network host`) and VPN clients that bind to loopback | Possible | Same fix. |
| Local sessions' AI agents (shell tools) | Yes | They already read `config.json`. The portal's launch code in a 0600 file is also readable by them; accepted, but keep in mind that a prompt-injected agent can then reach the portal. Mention in "Risks". |
| WSL2 mirrored networking mode | Loopback is shared with Windows directly | Same as the Windows row. |

## H-08 · Medium · Static files and path traversal

**What.** The spec has `/admin/assets/*` and `daemon/web/admin/`. A handler like `readFile(join(WEB, pathname))` is the classic traversal. (`boardweb.ts:25` reads a fixed file, which is safe. `files.ts:9-18` `safeResolve` is correct for project files and handles symlinks.)

**Fix.** Do not build a file path from the URL at all. At start (or per request), build a `Map` of the allowed files by reading the fixed directory listing of `daemon/web/admin/` (only `*.html|js|css` at depth 1, no symlinks via `lstat`), and look up `pathname` in the map: `/admin` → `index.html`, `/admin/assets/app.js` → `app.js` etc. Unknown name → 404. `Content-Type` from a fixed table, not from the extension of user input. Methods: `GET`/`HEAD` only for assets (`405` otherwise). Reject `%2e`, `%2f`, `%5c`, `%00` before lookup (C-02). If you do need `safeResolve`, use it with root = `daemon/web/admin`. Test: `/admin/assets/../../src/config.ts`, `%2e%2e/`, `..%5c`, `/admin/assets/app.js%00.png`, and a symlink inside the folder.

## H-09 · Medium · Power-history backends (`powershell.exe`, `journalctl`, `pmset`)

**What and fixes.**
- **Command injection.** Use `execFile` with an argument array, never `exec` or a shell string. No request value goes into any command. The `/power-history` endpoint should take **no parameters** (or `days` as an integer in 1..30 that you convert with `Number` and re-print yourself). The PowerShell script is a fixed constant: `Get-WinEvent -FilterHashtable @{LogName='System'; Id=42,1,524,187; StartTime=(Get-Date).AddDays(-N)} -MaxEvents 200 | Select TimeCreated,Id,Message | ConvertTo-Json -Compress`. `N` is an integer you substitute after validating it.
- **PATH hijack.** From WSL, `powershell.exe` is found through the PATH that WSL appends from Windows. A file named `powershell.exe` earlier in PATH wins. `awake-windows.ts:67` already does this, but the portal's call runs every time the Power screen is opened. Resolve the absolute path once (`/mnt/c/Windows/System32/WindowsPowerShell/v1.0/powershell.exe`, or `wslpath`), check it exists, and use that. Run with `-NoProfile -NonInteractive -ExecutionPolicy Restricted` or `-EncodedCommand`; set `cwd` to a neutral folder (a UNC cwd prints a warning to stderr).
- **Output as data.** The event `Message` text and journal fields are free text. Parse with `JSON.parse`, then keep only whitelisted fields, map `Id` to your own "kind", clip each string to 200 characters, and render with `textContent`. Never build the "reason" sentence by pasting raw message text into HTML.
- **Log injection / pmset.** `pmset -g log` can be tens of MB. Use `execFile` with `maxBuffer` (for example 2 MB) and a timeout (10 s), or stream and stop after the needed lines. `journalctl`: fixed args `--no-pager -o json -n 500 -b 0 --since -7d` (and `-t systemd-logind -t kernel` if useful).
- **Cost.** `powershell.exe` takes about a second and CPU. Spec says "cached for 60 s". Add: **single-flight** (concurrent callers wait for the same promise), no cache-busting parameter (ignore unknown query strings), and a minimum 30 s between real runs even when the cache is cleared. Do not run it from SSE ticks or on page load of other screens.
- **Failure mode.** Return `{ ok:false, reason:'powershell not found' }` with 200, not stack traces or `stderr` (that could leak paths and user names).

## H-10 · Medium · DoS: SSE and logs

- **SSE connections.** Each `EventSource` holds a socket forever. Browsers allow about 6 HTTP/1.1 connections per origin, so 6 open portal tabs freeze the portal (a self-inflicted DoS), and a local attacker with a valid session can open thousands. Set: max **4** concurrent SSE streams per daemon (extra get `429`), max 1 per session ID, idle absolute lifetime (close after 1 h and let the page reconnect), and close all SSE streams on rotate, on server `close()`, and when the session expires.
- **Slow readers.** If the browser stops reading, `res.write` buffers in memory. After each write check `res.writableLength`; if it passes 256 KB, destroy the stream. Send **snapshots**, not deltas of full session logs, and coalesce updates to at most one per second.
- **Heartbeat** every 15 s is fine; `res.setHeader('X-Accel-Buffering','no')` is irrelevant locally; set `Cache-Control: no-store`.
- **Auth on SSE.** Check the session on connect and again on every heartbeat (so a rotated or expired session is dropped within 15 s). If you go with the header-token (H-04), use fetch streaming, not `EventSource`.
- **Log tail.** `lines` ≤ 1000, read ≤ 256 KB from the end (C-09). Cache the result for 1 s. No `follow`/live tail in v1, or if added, count it as an SSE stream.
- **Request bodies.** Cap portal JSON bodies at 4 KB, parse inside `try/catch`, reject `Content-Type` other than `application/json`, add a `headersTimeout`/`requestTimeout` (Node defaults are 60 s and 5 min; set `requestTimeout` to 10 s on the portal server).
- **Many API calls.** The overview calls (`stats`, battery, `containers`) may spawn processes. Add a global limit of 20 requests per second per session on the portal.

## H-11 · Low · "Confirm" must exist on the server too

The spec's "Safe actions" row says the UI asks for confirmation. A confirmation in the page does not stop an attacker who has a session, an XSS (H-02), or a CSRF slip. Require a **second step on the server** for rotate, restart, lid off, and (Tier 2/3) update-apply: `POST /admin/api/confirm` returns a one-time `confirmId` valid 30 s; the dangerous call must carry it. Show in the dialog what will happen (for example the number of connected phones that will be cut). Also: re-check CSRF, `Origin` and session on these calls, and write an entry to the event log (`eventlog.ts`) with time and result, never with token values. "Restart" is the daemon's `restart` dependency (`bin/rc.ts:50`, exit code 75); a hostile call cuts every session, so it needs the same protection. "Turn lid protection off" is persisted to config (`server.ts:565-575`), so an attacker could make the laptop sleep during a task.

## H-12 · Info · HTTP request smuggling

I found no path. Node's parser rejects `Content-Length` together with `Transfer-Encoding` (tested: `400`), the daemon speaks plain HTTP/1.1 to cloudflared, and the portal has no body-forwarding proxy. `preview.ts` forwards raw header lines for upgrades (`:153-161`) and passes request bodies by `pipe`; it is outside the portal, but keep any portal code from adding a proxy. HTTP/1.0 without `Host` and absolute-URI are covered in C-02 and C-10. WebSocket upgrade to `/admin/...` on the daemon port: today any upgrade path other than `/v1` gets 404 (`server.ts:955`). The portal must keep this: do **not** add an upgrade route for `/admin`; SSE does not need it. Add a test that an upgrade to `/admin/events` through a tunnel-style header gets 404.

---

# C. Answers to the specific questions in the brief

1. **Can a tunnel request bypass the guard?**
   - Header absent: Cloudflare always sets it for tunnel traffic, so normally no bypass. Duplicated/case variations: Node joins duplicates into one string; any presence check works if it uses presence, not truthiness (C-10). Empty value: arrives as `""` (falsy), so a truthiness check **would** miss it, use `!== undefined`.
   - IPv6-mapped addresses: the daemon only binds `127.0.0.1`, so `remoteAddress` is always `127.0.0.1` (H-03). `X-Forwarded-For` is never read by the daemon and adds no bypass, but add it to the deny headers.
   - Smuggling, HTTP/1.0 without Host, absolute-URI: C-02, C-10, H-12. The real risks are path-parsing mismatches (C-02) and the crash (C-01).
   - WebSocket upgrade to `/admin`: 404 today; keep it so.
   - Board-share and preview tunnels: board share cannot reach 7420 (own random-port server). Preview **can** reach 7420 if asked (C-06) and then the guard relies on the header pass-through. A separate listener removes this class (H-03).
2. **Other things that reach 127.0.0.1:7420:** H-07, H-01, H-04. The WebSocket has no Origin check today (C-03).
3. **Cookie, CSRF, SSE, framing, CSP, XSS:** H-01, H-02, H-04, H-06, H-10.
4. **Pairing QR and token:** H-05, C-05, C-08, C-11.
5. **Dangerous actions:** H-08, H-09, H-11, C-09.
6. **DoS:** H-10, C-07, C-01.
7. **Existing vulnerabilities:** C-01, C-03, C-04, C-06, C-07, C-08, C-09 (all listed above).

---

# D. Prioritised list of changes to put into the spec

**Must change before implementation (blockers)**

1. **Serve the portal on its own loopback port** (new `http.createServer`, `127.0.0.1` only, not the cloudflared target). Keep the `CF-Connecting-IP` + `Host` checks as a second layer, using presence (not truthiness), exact string matches, and a deny-list of all proxy headers. Deny that port (and 7420, 7421) in `previewOpen`. (H-03, C-06, C-10)
2. **Real authentication, not "first open".** Launch code from `rc admin` in the URL fragment, one-time, 60 s, exchanged for an in-memory session secret with idle and absolute expiry. (H-01)
3. **Fix `new URL` crashes and path mismatches once, in a shared helper** and use it in `/healthz`, `/hook`, `/mcp`, `/v1`, and the portal. (C-01, C-02)
4. **XSS rules as testable requirements:** no `innerHTML` family, strict CSP with no `unsafe-inline`, QR drawn from a matrix, a grep test. (H-02)
5. **Security headers on every portal response:** CSP with `frame-ancestors 'none'`, `X-Frame-Options`, `nosniff`, `no-referrer`, `no-store`, COOP/CORP. (H-02, H-05, H-06)
6. **Define rotation exactly:** atomic config write, close all phone sockets, stop their terminals/containers/previews, reset the rotating phone's block, say what is *not* reset. (C-05, C-08)
7. **Separate `AuthGuard` instance for the portal** with a short block time, not keyed by `CF-Connecting-IP`; add an Origin check on the `/v1` WebSocket for browsers. (C-03, C-04)

**Should change (before Tier 1 ships)**

8. CSRF details: Origin required on writes and exact incl. port, `Content-Type: application/json`, custom session header so cross-port pages cannot write, `Sec-Fetch-Site`. (H-04)
9. Server-side `confirmId` step for rotate, restart, lid off; event-log entry for each. (H-11)
10. Pairing screen: hidden by default, 60 s reveal, no "copy payload" or clipboard auto-clear, POST not GET, auto-hide on blur. (H-05)
11. Static files from an allow-list map, no path building from the URL; log tail with byte cap, line cap, control-character stripping, no path parameter; no security state derived from log text. (H-08, C-09)
12. Power-history: absolute `powershell.exe` path, fixed script, no request parameters, `maxBuffer` + timeout, single-flight cache, whitelist and clip output. (H-09)
13. SSE limits: max 4 streams, close on rotate/expiry/shutdown, slow-reader cut-off at 256 KB, coalesce updates, request timeouts, body cap 4 KB. (H-10)

**Nice to have / follow-ups (not portal-specific)**

14. Pre-auth WebSocket limits (small first frame, socket cap). (C-07)
15. Prune `AuthGuard` maps; consider per-/64 keys for IPv6 clients. (C-04)
16. Log rotation and an `rc status` that reads only the tail. (C-09)
17. Write "Known limits" into the spec: a single non-expiring token for all phones; browser extensions can read the page; agents running as you can reach the portal.

**Tests to add to the Testing section**

- `GET //[`, `GET http://localhost:7420/admin` with `Host: evil`, `GET //evil/admin`, `GET /admin\..\v1` → no crash, no admin content.
- `CF-Connecting-IP:` with an empty value, duplicated header, any case → 404.
- Two `Host` headers; HTTP/1.0 without `Host`; `Host: localhost.:7420`, `LOCALHOST:7420`, `localhost:7421` → 404.
- Request through a real `PreviewProxy` aimed at the portal port and at 7420 → 404 / refused.
- WebSocket upgrade to `/admin/events` and to `/v1` with a browser `Origin` → 404 / 403.
- Rotation: open socket closed, old token rejected, old phone not blocked for an hour.
- Every portal response carries the security headers; the web folder has no `innerHTML`.
- The token and pairing payload never appear in captured logs or in any non-pairing response.
- Static traversal strings (H-08), SSE limit (5th stream gets 429), log `lines=100000` clamped.
