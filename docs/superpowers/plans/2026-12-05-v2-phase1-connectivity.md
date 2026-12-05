# v2 Phase 1 — Cloudflare tunnel + cross-platform daemon — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace Tailscale with a Cloudflare quick tunnel and make the daemon run (start at login, keep awake, lid-close where allowed) on macOS, WSL, Linux and native Windows; update the Android app just enough to pair and connect over the tunnel.

**Architecture:** The daemon listens on 127.0.0.1 only. `cloudflared` runs as its own user-level service (`rc tunnel`), so daemon restarts keep the URL; the daemon reads the live URL from cloudflared's metrics endpoint. A `platform/` layer picks per-OS backends for keep-awake and services. Pairing payload and protocol move to v2.

**Tech Stack:** Node ≥ 22.18 + TypeScript via type stripping, `ws`, `node --test`; Kotlin/Compose app (JUnit tests).

**Spec:** `docs/superpowers/specs/2026-12-05-remote-control-v2-design.md` (phase 1 of "Delivery order"; sections Daemon changes → Listening, Tunnel manager, Pairing payload v2, Security, Platform layer, No admin rights, WSL mode, cloudflared as its own service, WebSocket keepalive).

## Global Constraints

- Nothing may require admin. Admin-only steps (macOS sudoers rule) are offered, never required; failures are reported as `lidProtected:false`, never hidden.
- Daemon binds `127.0.0.1` only. No Tailscale code remains (`net.ts`, `TAILSCALE_RETRY_MS`, Tailscale strings in app/docs).
- `PROTOCOL_VERSION = 2`; pairing payload `{v:2, url:"wss://<host>/v1", token, name, id}`.
- Hello must arrive within **5 s**. Failed hellos: **5 per IP in 10 min → that IP refused for 1 h**; **50 total in 1 h → alarm** (logged, shown in `rc status`). Client IP = `CF-Connecting-IP` header, else socket address. Constant-time token compare (keep `tokenOk`).
- HTTP: only `/v1` (WebSocket) and `GET /healthz` → `200 ok` (body exactly `ok`); everything else 404.
- Daemon pings each WebSocket every **25 s**; app OkHttp ping interval ≤ 25 s (current 20 s is fine).
- `cloudflared tunnel --url http://127.0.0.1:<port> --no-autoupdate --metrics 127.0.0.1:<TUNNEL_METRICS_PORT>`; URL source of truth = `GET http://127.0.0.1:<metrics>/quicktunnel` → `{"hostname": "..."}`.
- All tunables live in `daemon/src/constants/index.ts` / `android/.../constants/Constants.kt` (existing rule: never hard-code).
- Machine shape: `{ id, name, os: 'mac'|'linux'|'wsl'|'windows', clis, awake: {holding, lidProtected, method: 'pmset'|'systemd-inhibit'|'powercfg'|null}, tunnel: {url: string|null, healthy: boolean}, alarm?: boolean }`.

## Review Focus

1. **Daemon restarts while cloudflared keeps running** → `rc pair` and `machine.tunnel.url` show the *same* URL (read from metrics), no re-pair. Test in Task 6.
2. **Stale `tunnel.json` / dead cloudflared** → URL is `null` and `rc pair` says the tunnel isn't up; it never prints an old address. Test in Task 6.
3. **Daemon crashes while lid protection is on** → next start restores the original lid settings (Windows `lid.json`, macOS `pmset 0`). Tests in Tasks 2 and 4.
4. **Attacker hammering the public URL** → 6th bad hello from one IP is refused before token check; silent clients closed after 5 s; other IPs unaffected. Test in Task 5.
5. **Phone still holding a v1 pairing or scanning a v1 QR** → app shows the normal "pair again" path, no crash. Test in Task 12.

---

### Task 1: OS detection and v2 types/constants

**Files:**
- Create: `daemon/src/platform/os.ts`
- Modify: `daemon/src/types/protocol.ts` (Machine, AwakeStatus, PairPayload), `daemon/src/constants/index.ts`
- Test: `daemon/test/platform-os.test.ts`

**Interfaces:**
- Produces: `type OsKind = 'mac'|'linux'|'wsl'|'windows'`; `detectOs(platform = process.platform, env = process.env, exists = existsSync): OsKind` — `darwin`→mac, `win32`→windows, `linux` + (`env.WSL_DISTRO_NAME` or `exists('/proc/sys/fs/binfmt_misc/WSLInterop')`)→wsl, else linux.
- Produces types: `AwakeMethod = 'pmset'|'systemd-inhibit'|'powercfg'`; `AwakeStatus = { holding: boolean; lidProtected: boolean; method: AwakeMethod|null }`; `TunnelStatus = { url: string|null; healthy: boolean }`; `Machine` per Global Constraints; `PairPayload = { v: 2; url: string; token; name; id }`.
- Produces constants: `PROTOCOL_VERSION = 2`, `HELLO_TIMEOUT_MS = 5_000`, `WS_PING_MS = 25_000`, `AUTH_FAIL_LIMIT = 5`, `AUTH_FAIL_WINDOW_MS = 600_000`, `AUTH_BLOCK_MS = 3_600_000`, `AUTH_ALARM_LIMIT = 50`, `AUTH_ALARM_WINDOW_MS = 3_600_000`, `TUNNEL_METRICS_PORT = 7421`, `TUNNEL_STATE_FILE = 'tunnel.json'`, `LID_STATE_FILE = 'lid.json'`, `TUNNEL_HEALTH_MS = 60_000`, `TUNNEL_FAILS_BEFORE_RESTART = 3`, `CLOUDFLARED_BIN = 'cloudflared'`, `RC_BIN_DIRNAME = 'bin'`, `LAUNCHD_TUNNEL_LABEL = 'dev.remote-control.tunnel'`, `SYSTEMD_DAEMON_UNIT = 'remote-control.service'`, `SYSTEMD_TUNNEL_UNIT = 'remote-control-tunnel.service'`, `WIN_RUN_VALUE = 'RemoteControl'`, `SUPERVISE_BACKOFF_MS = [1_000, 5_000, 30_000]`. Remove `TAILSCALE_RETRY_MS`.

- [ ] **Step 1: Write failing tests** — `detectOs('darwin', {}, () => false) === 'mac'`; `('win32') === 'windows'`; `('linux', {WSL_DISTRO_NAME:'Ubuntu'}) === 'wsl'`; `('linux', {}, p => p === '/proc/sys/fs/binfmt_misc/WSLInterop') === 'wsl'`; `('linux', {}, () => false) === 'linux'`.
- [ ] **Step 2: Run** `cd daemon && node --test test/platform-os.test.ts` → FAIL (module missing).
- [ ] **Step 3: Implement** `os.ts`, update types and constants as listed.
- [ ] **Step 4: Run** the test → PASS. `npm run typecheck` will now fail where `lidSleepDisabled`/Tailscale are used — expected, fixed in Tasks 2, 7, 9.
- [ ] **Step 5: Commit** `daemon: v2 types, constants and OS detection`

### Task 2: Awake with pluggable backends + macOS backend

**Files:**
- Modify: `daemon/src/awake.ts`
- Create: `daemon/src/platform/awake-mac.ts`
- Test: `daemon/test/awake.test.ts` (rewrite), `daemon/test/awake-mac.test.ts`

**Interfaces:**
- Produces: `interface AwakeBackend { method: AwakeMethod; recover(): Promise<void>; engage(): Promise<{ holding: boolean; lidProtected: boolean }>; release(): Promise<void> }`.
- Produces: `class Awake { constructor(backend: AwakeBackend | null); init(): Promise<void> /* backend.recover() */; set(active: boolean): Promise<void>; status(): AwakeStatus }` — keeps v1's serialised "reconcile to latest wish" queue; `null` backend → status `{holding:false, lidProtected:false, method:null}`.
- Produces: `macAwake(run: ExecFn, spawn: typeof nodeSpawn): AwakeBackend` — engage: spawn `caffeinate -i -s -w <pid>` (holding = true), then `sudo -n /usr/bin/pmset -a disablesleep 1` (lidProtected = exit 0); release: kill caffeinate, `pmset … 0` if it was set; recover: `pmset … 0`.

- [ ] **Step 1: Write failing tests.** `awake.test.ts` with a fake backend counting calls: `set(true)` twice → one `engage`; `set(true)` then `set(false)` → `release` once and status back to not holding; racing `set(true); set(false)` without awaiting → final state released; `init()` calls `recover`; `new Awake(null).status()` → `{holding:false,lidProtected:false,method:null}`. `awake-mac.test.ts`: port v1's assertions (spawned args start `['caffeinate','-i','-s']`; runs `[ON]` then `[ON, OFF]`; sudo failure → `{holding:true, lidProtected:false}`; recover runs `OFF`).
- [ ] **Step 2: Run** `node --test test/awake.test.ts test/awake-mac.test.ts` → FAIL.
- [ ] **Step 3: Implement** the backend interface, refactor `Awake`, add `macAwake`.
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `daemon: keep-awake backends; macOS backend`

### Task 3: Linux keep-awake backend (systemd-inhibit)

**Files:**
- Create: `daemon/src/platform/awake-linux.ts`
- Test: `daemon/test/awake-linux.test.ts`

**Interfaces:**
- Consumes: `AwakeBackend` (Task 2).
- Produces: `linuxAwake(spawn: typeof nodeSpawn, settleMs = 1_000): AwakeBackend` with method `'systemd-inhibit'`. Engage spawns `systemd-inhibit --what=idle:sleep:handle-lid-switch --who=remote-control --why="Tasks are running" --mode=block sleep infinity`; if that child exits within `settleMs` (polkit refused), spawn again with `--what=idle:sleep` and report `lidProtected:false`; if that also exits within `settleMs` → `{holding:false, lidProtected:false}`. Release kills the live child. Recover is a no-op (inhibitors die with their process).

- [ ] **Step 1: Write failing tests** with a fake spawn whose children can be told to exit: first child stays alive → `{holding:true, lidProtected:true}` and args contain `--what=idle:sleep:handle-lid-switch`; first child exits immediately → second spawn has `--what=idle:sleep` and result `{holding:true, lidProtected:false}`; both exit → `{holding:false, lidProtected:false}`; release kills the live child. Use `settleMs = 20`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `daemon: Linux keep-awake via systemd-inhibit`

### Task 4: Windows/WSL keep-awake backend (SetThreadExecutionState + powercfg)

**Files:**
- Create: `daemon/src/platform/awake-windows.ts`
- Test: `daemon/test/awake-windows.test.ts`

**Interfaces:**
- Consumes: `AwakeBackend`, `rcHome()`, `LID_STATE_FILE`.
- Produces: `windowsAwake(runOut: (cmd: string, args: string[]) => Promise<{ code: number; stdout: string }>, spawn: typeof nodeSpawn, stateFile: string): AwakeBackend` with method `'powercfg'`. Same code for native Windows and WSL (both call `powershell.exe` / `powercfg.exe` by those names; in WSL they resolve via interop).
- Produces: `parseLidAction(powercfgQueryOutput: string): { ac: number; dc: number } | null` — reads `Current AC Power Setting Index: 0x0000000N` and `Current DC Power Setting Index: 0x0000000N`.
- Holder: spawn `powershell.exe -NoProfile -NonInteractive -Command <script>` with `stdio: ['pipe','ignore','ignore']`; the script P/Invokes `kernel32!SetThreadExecutionState(0x80000001)` (ES_CONTINUOUS|ES_SYSTEM_REQUIRED) then blocks on `[Console]::In.ReadToEnd()`, so closing stdin (daemon exit) ends it. Release = end stdin + kill.
- Lid on: `powercfg.exe /q SCHEME_CURRENT SUB_BUTTONS LIDACTION` → parse → write `{ac, dc}` to `stateFile` → `powercfg.exe /setacvalueindex SCHEME_CURRENT SUB_BUTTONS LIDACTION 0`, same with `/setdcvalueindex`, then `powercfg.exe /setactive SCHEME_CURRENT`. Any non-zero exit → undo what was set, delete state file, `lidProtected:false`.
- Lid off / recover: if `stateFile` exists, set both values back from it, `/setactive`, delete file.

- [ ] **Step 1: Write failing tests:** `parseLidAction` on a captured sample (AC `0x00000001`, DC `0x00000001` → `{ac:1, dc:1}`) and on garbage → `null`; engage with all commands succeeding → state file contains `{"ac":1,"dc":1}`, commands in the order above, result `{holding:true, lidProtected:true}`; `/setacvalueindex` failing → `lidProtected:false`, no state file left; release restores `1`/`1` and removes the file; **recover with a leftover state file** (crash case) restores and removes it; recover without a file runs nothing.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `daemon: Windows/WSL keep-awake and lid via powercfg`

### Task 5: Public-URL hardening in the server

**Files:**
- Create: `daemon/src/authguard.ts`
- Modify: `daemon/src/server.ts`
- Test: `daemon/test/authguard.test.ts`, `daemon/test/server.test.ts` (extend)

**Interfaces:**
- Produces: `class AuthGuard { constructor(now: () => number = Date.now); blocked(ip: string): boolean; fail(ip: string): void; alarm(): boolean }` with the limits in Global Constraints.
- Produces: `clientIp(req: IncomingMessage): string` — `cf-connecting-ip` header (first value) else `req.socket.remoteAddress ?? 'unknown'`.
- Changes `ServerDeps`: drop `hosts`; server listens on `LOCALHOST` only. Add `tunnel: () => TunnelStatus` and `os: OsKind` (used in Task 7). `startServer` returns `{ port, close(), guard: AuthGuard }`.
- HTTP handler: `GET /healthz` → 200 `ok`; else 404. WebSocket upgrade from a `blocked` IP → reject the upgrade with HTTP 429 before any hello. Wrong token → `guard.fail(ip)` then existing unauthorized reply/close. Ping every `WS_PING_MS`; terminate a client that missed the previous pong.

- [ ] **Step 1: Write failing tests.** authguard: 5 fails → `blocked` true, other IP false; after `AUTH_BLOCK_MS` (fake clock) → false; fails older than the window don't count; 50 fails across IPs within an hour → `alarm()` true. server: `GET /healthz` body `ok`; `GET /` 404; a socket that never sends hello is closed with 4401 in ≤ 5.5 s; 5 bad hellos with header `CF-Connecting-IP: 203.0.113.9` → 6th upgrade with that header fails (429) even with the right token, while a different header value connects fine; server address is `127.0.0.1`.
- [ ] **Step 2: Run** `node --test test/authguard.test.ts test/server.test.ts` → FAIL.
- [ ] **Step 3: Implement.** Update existing server tests' `startServer` calls for the new deps.
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `daemon: localhost-only server, healthz, hello timeout, per-IP lockout, pings`

### Task 6: Tunnel module (locate, download, run, read URL, health)

**Files:**
- Create: `daemon/src/tunnel.ts`
- Test: `daemon/test/tunnel.test.ts`

**Interfaces:**
- Produces:
  - `parseQuickTunnelUrl(line: string): string | null` — first match of `/https:\/\/[a-z0-9-]+\.trycloudflare\.com/`.
  - `cloudflaredAsset(os: OsKind, arch: string): { url: string; archive: 'tgz' | null; exe: string }` — base `https://github.com/cloudflare/cloudflared/releases/latest/download/`; mac → `cloudflared-darwin-{amd64|arm64}.tgz` (archive tgz); linux/wsl → `cloudflared-linux-{amd64|arm64}`; windows → `cloudflared-windows-amd64.exe` (exe `cloudflared.exe`). `arch` maps `x64`→`amd64`, `arm64`→`arm64`; other arches throw `Unsupported`.
  - `findCloudflared(home: string, which: (bin: string) => string | null): string | null` — PATH first, then `<home>/bin/cloudflared[.exe]` if it exists.
  - `downloadCloudflared(os, arch, home, fetchFn = fetch): Promise<string>` — downloads into `<home>/bin/`, extracts tgz with `tar -xzf`, `chmod 0755`, returns path.
  - `runTunnel(opts: { bin: string; port: number; metricsPort: number; stateFile: string; spawn }): Promise<number>` — the body of `rc tunnel`: spawns cloudflared with the Global-Constraints args, scans stderr lines with `parseQuickTunnelUrl`, writes `{url, pid, startedAt}` to `stateFile` once found, resolves with cloudflared's exit code.
  - `class TunnelWatch { constructor(o: { metricsPort: number; stateFile: string; fetchFn?: typeof fetch; now?: () => number; kill?: (pid: number) => void }); refresh(): Promise<TunnelStatus>; status(): TunnelStatus; start(intervalMs = TUNNEL_HEALTH_MS): void; stop(): void }` — `refresh`: GET metrics `/quicktunnel` → `https://<hostname>`; if metrics unreachable → `{url:null, healthy:false}` (**never** fall back to `tunnel.json`); else GET `<url>/healthz` (5 s timeout) → healthy if body `ok`. After `TUNNEL_FAILS_BEFORE_RESTART` consecutive unhealthy checks with metrics reachable, `kill(pid from stateFile)` so the service manager restarts cloudflared (new URL); log the event.
  - `wsUrl(httpsUrl: string): string` → `wss://<host>/v1`.

- [ ] **Step 1: Write failing tests** (fake fetch/spawn, temp dirs): URL parse from a real-looking cloudflared banner line `|  https://calm-river-1832.trycloudflare.com  |` and null on an unrelated line; asset names for each OS/arch, `ia32` throws; `findCloudflared` prefers PATH, falls back to `<home>/bin`; `runTunnel` writes the state file after the URL line appears; **TunnelWatch with metrics returning `{"hostname":"a-b.trycloudflare.com"}` and healthz `ok` → `{url:'https://a-b.trycloudflare.com', healthy:true}`; constructing a fresh TunnelWatch (simulated daemon restart) yields the same URL; metrics unreachable + stale state file present → `{url:null, healthy:false}`**; three unhealthy refreshes → `kill` called with the state file's pid; `wsUrl('https://x.trycloudflare.com') === 'wss://x.trycloudflare.com/v1'`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `daemon: cloudflared tunnel module`

### Task 7: Pairing v2 and Machine v2 in the server

**Files:**
- Modify: `daemon/src/pair.ts`, `daemon/src/server.ts` (`machine()`)
- Test: `daemon/test/pair.test.ts`, `daemon/test/server.test.ts`

**Interfaces:**
- Consumes: `wsUrl`, `TunnelStatus`, `OsKind`, `AuthGuard.alarm()`.
- Produces: `pairPayload(c: Config, httpsUrl: string): string` → JSON `{v:2, url: wsUrl(httpsUrl), token, name, id}`.
- `machine()` returns `{ id, name, os, clis, awake: awake.status(), tunnel: deps.tunnel(), alarm: guard.alarm() || undefined }`. Tunnel status changes are broadcast as a `machine` event (TunnelWatch gets an `onChange` callback; add `onChange?: (s: TunnelStatus) => void` to its options).

- [ ] **Step 1: Failing tests:** payload has `v:2`, `url:'wss://x.trycloudflare.com/v1'`, no `host`/`port`; hello reply `machine` contains `os`, `tunnel`, `awake.method`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `daemon: pairing payload v2 and machine os/tunnel/alarm`

### Task 8: Service backends and the supervisor

**Files:**
- Create: `daemon/src/platform/service.ts` (interface + `serviceFor(os)`), `daemon/src/platform/service-mac.ts`, `daemon/src/platform/service-linux.ts`, `daemon/src/platform/service-windows.ts`, `daemon/src/supervise.ts`
- Delete: `daemon/src/launchd.ts` (moved into `service-mac.ts`), `daemon/test/launchd.test.ts`
- Test: `daemon/test/service-mac.test.ts`, `daemon/test/service-linux.test.ts`, `daemon/test/service-windows.test.ts`, `daemon/test/supervise.test.ts`

**Interfaces:**
- Produces: `type ServiceSpec = { node: string; rc: string; log: string; path: string }`; `interface ServiceBackend { kind: 'launchd'|'systemd'|'autostart'|'run-key'; install(s: ServiceSpec): Promise<void>; uninstall(): Promise<void>; installed(): Promise<boolean> }`.
- mac: two LaunchAgents — `LAUNCHD_LABEL` runs `rc start`, `LAUNCHD_TUNNEL_LABEL` runs `rc tunnel`; both RunAtLoad + KeepAlive, log to `spec.log`, `AbandonProcessGroup` true on the tunnel agent. Keep `plist()`/`sudoersLine()` (same tests as v1, ported) plus `plist(…, 'tunnel')`.
- linux: if `systemctl --user show-environment` succeeds → two units in `~/.config/systemd/user/` (`SYSTEMD_DAEMON_UNIT` runs `rc start`, `SYSTEMD_TUNNEL_UNIT` runs `rc tunnel`; `Restart=always`, `RestartSec=2`, `WantedBy=default.target`), `systemctl --user daemon-reload`, `enable --now` both, and print the optional `loginctl enable-linger $USER` hint. Else (`kind:'autostart'`) write `~/.config/autostart/remote-control.desktop` with `Exec=<node> <rc> supervise` and start `rc supervise` detached now.
- windows + wsl (`kind:'run-key'`): write a Windows-side `start.vbs` in `%LOCALAPPDATA%\remote-control\` that runs the command hidden (`CreateObject("WScript.Shell").Run cmd, 0, False`), then `reg.exe add HKCU\Software\Microsoft\Windows\CurrentVersion\Run /v WIN_RUN_VALUE /t REG_SZ /d "wscript.exe \"<vbs path>\"" /f`, and launch it once now. cmd = WSL: `wsl.exe -d <WSL_DISTRO_NAME> --exec <node> <rc> supervise`; native: `"<node.exe>" "<rc>" supervise`. In WSL, get `%LOCALAPPDATA%` via `cmd.exe /c echo %LOCALAPPDATA%` and convert paths with `wslpath -u/-w`. All external commands go through an injected `runOut` so tests capture them.
- Produces: `supervise(children: { name: string; args: string[] }[], spawn, backoff = SUPERVISE_BACKOFF_MS): { stop(): void }` — starts each child (`node rc <args>`), restarts on exit using the backoff steps (reset to the first step after a child has run 60 s), forwards SIGTERM/SIGINT to children and stops. `rc supervise` = `supervise([{name:'daemon',args:['start']},{name:'tunnel',args:['tunnel']}])`.

- [ ] **Step 1: Failing tests:** mac plists (daemon + tunnel labels, args, KeepAlive) and sudoers line; linux unit text contains `ExecStart=<node> <rc> tunnel` and `Restart=always`, systemd path runs `daemon-reload` then `enable --now` for both units, no-systemd path writes the `.desktop` file with `supervise`; windows/wsl: vbs text has `Run` with window style `0`, `reg.exe add` args exact, WSL command includes `-d Ubuntu --exec`; uninstall deletes the Run value / units / plists; supervise restarts an exiting child after the first backoff step and uses the second step on a second quick exit, and `stop()` kills children without restarting.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `daemon: per-OS services (launchd, systemd/autostart, Windows Run key) and supervisor`

### Task 9: `rc` CLI on the platform layer; remove Tailscale

**Files:**
- Modify: `daemon/bin/rc.ts`
- Delete: `daemon/src/net.ts`
- Create: `daemon/src/platform/index.ts` — `platform(os = detectOs()): { os; awake(): AwakeBackend | null; service(): ServiceBackend }`
- Test: `daemon/test/platform-index.test.ts`

**Interfaces:**
- Consumes everything above.
- Commands:
  - `rc start` — load config, `new Awake(platform.awake())`, `init()`, `TunnelWatch` started, `startServer` (localhost), prints `listening on 127.0.0.1:<port>`; graceful stop as v1 (+ `tunnel.stop()`).
  - `rc tunnel` — find cloudflared (exit 1 with the install hint if missing) → `runTunnel` → exit with its code.
  - `rc supervise` — Task 8.
  - `rc pair` — one `TunnelWatch.refresh()`; if `url` null → `The tunnel isn't up yet. Run rc install (or rc status to see why), then rc pair again.` exit 1; else QR + raw payload as v1, plus `The address changes when this computer restarts — run rc pair again then.`
  - `rc status` — Computer, OS, Tunnel (url + healthy/unhealthy/not running), Port, CLIs (as v1), Background (`service.installed()` + kind), Keep awake method, Lid-close (mac: sudoers present; others: "tried when tasks run — the app shows whether it worked"), and a warning line if the server's alarm was raised (read from `daemon.log` marker `[rc] ALARM`; the server logs that marker when `alarm()` first flips true).
  - `rc install` — ensure cloudflared (found, or ask `Download cloudflared from Cloudflare's GitHub releases into ~/.remote-control/bin? [Y/n]`; on no, print brew/winget/apt hint and stop), `service.install(spec)`, then mac-only optional sudoers flow (unchanged text, "Mac password"), then wait up to 30 s for the tunnel URL and run `pair`.
  - `rc uninstall` — `service.uninstall()`, restore lid if `lid.json` exists (via `recover()`), print sudoers removal hint on mac.
- `platform()` mapping: mac → `macAwake` + mac service; linux → `linuxAwake` + linux service; wsl/windows → `windowsAwake` + windows service.

- [ ] **Step 1: Failing test:** `platform('mac').awake().method === 'pmset'`, linux → `'systemd-inhibit'`, wsl and windows → `'powercfg'`; service kinds `launchd`, (`systemd`|`autostart`), `run-key`, `run-key`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement** `platform/index.ts` and rewrite `rc.ts`; delete `net.ts`; `grep -ri tailscale daemon/` returns nothing.
- [ ] **Step 4: Run** `npm test && npm run typecheck` → all PASS, no type errors.
- [ ] **Step 5: Commit** `daemon: rc on the platform layer; tunnel/supervise commands; remove Tailscale`

### Task 10: Native-Windows process and file details

**Files:**
- Create: `daemon/src/platform/spawn.ts`
- Modify: `daemon/src/adapters/kiro.ts`, `daemon/src/adapters/claude.ts`, `daemon/src/config.ts`
- Test: `daemon/test/platform-spawn.test.ts`

**Interfaces:**
- Produces: `cliCommand(bin: string, args: string[], plat = process.platform): { cmd: string; args: string[]; shell: boolean }` — on `win32` returns `{cmd: bin, args, shell: true}` (so npm `.cmd` shims resolve), elsewhere `shell:false`. Adapters use it for every spawn/exec of `kiro-cli`/`claude`.
- `saveConfig` on `win32` additionally runs `icacls <file> /inheritance:r /grant:r <USERNAME>:F` best effort (errors ignored).

- [ ] **Step 1: Failing tests** for `cliCommand` on `win32`/`linux`. **Step 2: Run** → FAIL. **Step 3: Implement** and switch adapters over. **Step 4: Run** `npm test` → PASS.
- [ ] **Step 5: Commit** `daemon: Windows-safe CLI spawning and config permissions`

### Task 11: Docs — protocol v2, setup, smoke

**Files:**
- Modify: `docs/protocol.md`, `docs/setup.md`, `daemon/scripts/smoke.ts`

- [ ] **Step 1:** `protocol.md`: endpoint `wss://<tunnel-host>/v1`; protocol 2; new Machine/AwakeStatus/TunnelStatus/PairPayload shapes; hello 5 s, 429 on blocked IP, `/healthz`; pings 25 s.
- [ ] **Step 2:** `setup.md`: rewrite for Mac and Windows-with-WSL (install Node 22 in Ubuntu, `npm link`, `rc install`, `rc pair`), plain Linux, native Windows; troubleshooting rows: "address changed → `rc pair` and scan", "lid-close not protected → keep lid open (no admin needed otherwise)", "`rc status` shows ALARM → someone is guessing; rotate token by deleting config and re-pairing". Remove all Tailscale content.
- [ ] **Step 3:** `smoke.ts` gains `--tunnel` flag: read URL via `TunnelWatch.refresh()` and connect to `wsUrl(url)` instead of localhost; still prints `SMOKE OK`.
- [ ] **Step 4:** `grep -ri tailscale docs/protocol.md docs/setup.md daemon/` → no matches.
- [ ] **Step 5: Commit** `docs: protocol v2 and setup for Cloudflare tunnel, WSL, Linux, Windows`

### Task 12: Android — pairing v2, tunnel URL, machine v2

**Files:**
- Modify: `android/app/src/main/java/dev/remotecontrol/pairing/PairingPayload.kt`, `model/Pairing.kt`, `model/Protocol.kt`, `net/RcClient.kt`, `model/State.kt`, `constants/Constants.kt`, `ui/screens/SettingsScreen.kt`, `ui/screens/HomeScreen.kt`, `pairing/PairScreens.kt` (manual entry: one "Code" field taking the JSON, no host/port fields)
- Test: `android/app/src/test/java/dev/remotecontrol/pairing/PairingPayloadTest.kt`, `net/RcClientTest.kt`, `model/ProtocolTest.kt`

**Interfaces:**
- `Pairing(url: String, token: String, name: String, id: String)`. A stored v1 pairing fails to decode → `Prefs.pairing` emits `null` → app shows the pairing screen (existing path).
- `parsePairing` accepts `v == 2` and `url` matching `^wss://[a-z0-9.-]+/v1$` (any host, to allow a named tunnel later) or `^ws://(127\.0\.0\.1|10\.0\.2\.2):\d{1,5}/v1$` (development); token rule unchanged; every failure → `NOT_RC_CODE`.
- `RcClient` connects to `pairing.url`. `Constants.PROTOCOL_VERSION = 2`, `PAIR_VERSION = 2`.
- `AwakeStatus(holding, lidProtected, method: String? = null)`, `TunnelStatus(url: String? = null, healthy: Boolean = false)`, `Machine(..., os: String = "mac", tunnel: TunnelStatus = TunnelStatus(), alarm: Boolean = false)`.
- `Conn.Unreachable(since, asleepLikely, addressGone: Boolean = false)` — `addressGone` true when the last failure was `UnknownHostException` or an HTTP 530 upgrade response, for 30 s+ (`Constants.ADDRESS_GONE_AFTER_MS = 30_000`).
- Copy: Settings/Home unreachable text → `addressGone`: "Its address changed — run rc pair on the computer and scan again"; `asleepLikely`: "Computer asleep"; else "Can't reach <name>". Settings shows tunnel URL host and "Keeps running with the lid closed" iff `awake.lidProtected`.

- [ ] **Step 1: Failing tests:** valid v2 payload parses to `Pairing(url=…)`; v1 payload (`v:1`, host/port) → `NOT_RC_CODE`; `http://`, `wss://x/v2`, bad token → `NOT_RC_CODE`; dev `ws://10.0.2.2:7420/v1` ok; decoding a hello fixture with `awake.lidProtected`, `os:"wsl"`, `tunnel` populates the model (update `test/resources/fixtures/hello_ok.json`); RcClient classifies an `UnknownHostException` failure as `addressGone` after the threshold (fake clock).
- [ ] **Step 2: Run** `cd android && ./gradlew :app:testDebugUnitTest` → FAIL.
- [ ] **Step 3: Implement.** `grep -ri tailscale android/app/src` → nothing.
- [ ] **Step 4: Run** tests → PASS; `./gradlew :app:assembleRelease` succeeds.
- [ ] **Step 5: Commit** `android: pairing v2 over the Cloudflare tunnel; machine v2; address-changed state`

### Task 13: End-to-end on the Mac

- [ ] **Step 1:** `cd daemon && npm link && rc install` → downloads cloudflared if missing, both LaunchAgents loaded, prints a QR with a `wss://…trycloudflare.com/v1` URL.
- [ ] **Step 2:** `rc status` → Tunnel healthy, Background launchd, Keep awake pmset.
- [ ] **Step 3:** `node scripts/smoke.ts --tunnel` → `SMOKE OK` (through the public URL).
- [ ] **Step 4:** `launchctl kickstart -k gui/$(id -u)/dev.remote-control.daemon`; after it's back, `rc pair` prints the **same** URL as Step 1.
- [ ] **Step 5:** `curl -s https://<host>/healthz` → `ok`; `curl -s -o /dev/null -w '%{http_code}' https://<host>/` → `404`.
- [ ] **Step 6:** Install the APK, scan the QR, confirm Home connects and Settings shows the tunnel host. (Owner step if no device is attached — report it.)
- [ ] **Step 7:** Record results in `.superpowers/sdd/2026-12-05-v2-phase1/progress.md`; commit any fixes as `daemon: phase 1 e2e fixes`.

WSL verification is an owner step on the Windows laptop (listed in `setup.md`): `rc install` inside Ubuntu, `rc status` shows `run-key` + `powercfg`, reboot Windows → tunnel comes back (new URL) and `rc pair` works.
