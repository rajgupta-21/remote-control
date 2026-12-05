# v2 Phase 6 — Preview and DevTools — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Open a dev server running on the laptop in the app (WebView through a cookie-protected proxy and its own quick tunnel) with Console, Network and Server tabs, inspect, screenshot-to-chat, request replay, and "Ask <agent>" from any entry.

**Architecture:** Daemon `preview.ts`: `PreviewProxy` (HTTP + WebSocket reverse proxy to `127.0.0.1:<port>`, Host/Origin rewritten to `localhost:<port>`, cookie gate, network capture ring) and `PreviewManager` (one proxy + one `cloudflared` child per dev port, cookie rotated per open, stopped when the port stops listening or the daemon stops). Phone: `androidx.webkit` document-start script + `WebMessageListener` for console/inspect, `PreviewState` fed by `preview_net` events, `PreviewTab` with a bottom drawer.

**Tech Stack:** Node/TS (`http`, `net`), `cloudflared`, Kotlin/Compose, `androidx.webkit:webkit:1.12.1`.

**Spec:** `docs/superpowers/specs/2026-12-05-remote-control-v2-design.md` — Goal 3, Approaches/Preview transport (1), "Preview proxy (preview.ts)", "Preview (WebView)".

## Global Constraints

- Proxy listens on 127.0.0.1 only; every request and WebSocket upgrade needs cookie `rc_preview=<32 random bytes hex>`, else 403. The cookie rotates on every `previewOpen`; `rc_preview` is stripped before forwarding.
- Upstream sees `Host: localhost:<port>` and `Origin: http://localhost:<port>` (when an Origin was sent). `Location: http://localhost:<port>/x` → `/x`; `Set-Cookie` loses `Domain=localhost`.
- Capture per request: id, method, url, status, request/response headers, timings (start, ttfb, end ms), sizes, bodies ≤ 64 KB for text types (else size only); ring of 500 per preview; `preview_net` event carries the summary (id, method, url, status, type, size, ms).
- One tunnel per dev port for the daemon's lifetime (stable URL); stopped when the port disappears from `devServers` or the daemon stops. `previewClose` only detaches.
- Phone console: 1,000 entries; levels log/info/warn/error/debug; uncaught errors and unhandled rejections are `error` with stack.
- Inspect returns selector, size, `outerHTML` ≤ 2 KB, key computed styles (display, position, color, background-color, font-size, margin, padding).
- Screenshot: PNG scaled to ≤ 1440 px wide → composer attachment of the session.
- Device widths: Phone (native), Tablet 768, Desktop 1280.
- Ask copy: console → "The preview logged an error:\n```\n<message>\n<stack>\n```\n"; network → "This request in the preview <status>:\n```\n<METHOD> <url> → <status>\nrequest: <body≤2KB>\nresponse: <body≤2KB>\n```\n"; inspect → "About this element in the preview (<selector>):\n```html\n<outerHTML>\n```\n".

## Review Focus

1. **Request without the cookie (anyone who finds the URL)** → 403, also for WebSocket upgrades and `/_next/*`. Test in Task 1.
2. **Next.js HMR WebSocket and streaming responses** → proxied without buffering; HMR connects. Test in Task 1 (ws echo + chunked stream).
3. **Large or binary responses** → streamed through untouched; capture stores size only. Test in Task 1.
4. **Dev server stops** → preview tunnel and proxy stop; reopening after restart works. Test in Task 2.
5. **cloudflared missing or slow** → `previewOpen` fails with a readable error within 30 s. Test in Task 2.

---

### Task 1: Daemon — PreviewProxy
`class PreviewProxy extends EventEmitter` — `constructor({ target: number })`, `start(): Promise<number>` (proxy port), `cookie: string` (`rotate()` makes a new one), `records(): NetRecord[]`, `get(id)`, `replay(id): Promise<NetRecord>`, `stop()`, event `'net' (NetSummary)`. Tests (local target server + `ws` server): 403 without cookie (HTTP and upgrade); Host/Origin rewritten; `rc_preview` stripped upstream; Location and Set-Cookie rewritten; JSON body captured, 2 MB binary streamed with size only; chunked stream arrives incrementally; WebSocket echo through the proxy; replay records a new entry.

### Task 2: Daemon — PreviewManager and requests
`PreviewManager({ tunnel: (port) => Promise<{ url, stop }>, isListening: (port) => boolean })` — `open(port) → { previewId, port, url, cookie }`, `close(previewId)`, `netDetail`, `replay`, `onDevServers(ports)` stops previews whose port vanished, `stopAll()`. Real tunnel factory spawns `cloudflared tunnel --url http://127.0.0.1:<proxy> --no-autoupdate`, resolves on the first `trycloudflare.com` line, rejects after 30 s or on exit. Requests `previewOpen{port}`, `previewClose{previewId}`, `previewNetDetail{previewId, requestId}`, `previewReplay{previewId, requestId}`; event `preview_net {previewId, entry}`. `DevServer` gains `termId?` (terminal it descends from). Tests: reuse per port with a rotated cookie; port vanishes → tunnel stopped; tunnel failure → readable error; unknown port (not listening) → bad_request.

### Task 3: Android — preview state and protocol
Models, Store calls, `PreviewState` (per previewId: net entries ring 500, console entries ring 1,000), `preview_net` events, `consoleFromJson(json)` for messages posted by the page script, `askConsole/askNetwork/askElement` formatters (exact copy above). Tests: rings, formatters, JSON parsing of console/inspect posts.

### Task 4: Android — Preview tab
Session tab "Preview" (after Git). Port picker from `machine.devServers` (framework · project); WebView (cookie set via `CookieManager` for the preview host, document-start script from `assets/preview-hook.js`, `WebMessageListener` "rcBridge"), toolbar: reload, device width (Phone/Tablet/Desktop), inspect toggle, screenshot, full screen; bottom drawer `Segmented` Console · Network · Server with counts; entries tap → detail; "Ask <agent>" on console/network/detail and inspect result; Network detail shows headers/bodies + Replay; Server shows that terminal's output (`termId`) or "Started outside Remote Control — output not available". WebView content is not unit-tested; tests cover the drawer with fakes: console error → Ask prefix; network row → detail → Replay calls replay; Server with/without termId; no dev servers → empty state.

### Task 5: Docs and build
Protocol rows/events, setup note, full suites, release build < 15 MB.
