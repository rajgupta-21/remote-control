# v2 Phase 5 — Terminal and dev-server detection — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Real terminals on the laptop from the phone (PTY, colours, `\r` progress, Ctrl-C, package.json script shortcuts, ask the agent about output) and a list of dev servers running on the laptop.

**Architecture:** Daemon `terminals.ts` (PTY via the prebuilt `@lydell/node-pty`, pipe fallback marked basic, 256 KB ring buffer with byte offsets, events `term`/`term_exit`), `scripts.ts` (`listScripts`), `ports.ts` (pure parsers for `lsof`/`ss`/PowerShell output + a 10 s poller feeding `machine.devServers`). Phone: hand-written ANSI subset parser into a line buffer, `TermStore` in `Store`, `TerminalTab`, Home "Running on your laptop".

**Tech Stack:** Node/TS + `@lydell/node-pty@1.2.0-beta.18` (optionalDependency), Kotlin/Compose.

**Spec:** `docs/superpowers/specs/2026-12-05-remote-control-v2-design.md` — Goal 5, Approaches/Terminal, "Terminals (terminals.ts)", "Dev-server detection (ports.ts)", "Terminal view", Risk 4.

## Global Constraints

- Max 8 terminals (`TERM_MAX = 8`); ring buffer 256 KB each (`TERM_RING_BYTES`); killed on `termKill`, daemon shutdown, or after 24 h with no output (`TERM_IDLE_MS`).
- Terminals belong to a project folder: `cwd` must be a known project (a session's cwd or a recent project) or come from `sessionId`; otherwise `bad_request`.
- No PTY available → spawn through pipes with `FORCE_COLOR=1`, `basic: true` (phone shows "basic terminal").
- Ports polled every 10 s (`PORTS_POLL_MS`) only while a phone is connected; a port is listed if its process cwd is inside a known project, it was started from one of our terminals (cwd match), or it answers HTTP on 127.0.0.1 within 500 ms; framework guessed from the project's `package.json` dependencies (next, vite, astro, nuxt, remix, svelte, angular, express).
- Phone ANSI subset: SGR (16/256 colours, bold, reset), `\r`, `\b`, `ESC[K`, `ESC[nA`; everything else ignored; keep the last 5,000 lines.
- Extra keys: Esc, Tab, Ctrl (sticky modifier), ⌃C, ↑ ↓ ← →, `|`, `~`. Long-press a line → Ask · Copy · Open file (for `path:line` patterns).

## Review Focus

1. **Phone reconnects mid-output** → replays exactly from its last offset, no duplicates or gaps (ring overflow: replay from the oldest kept byte and mark "… earlier output dropped"). Tests in Task 1 and Task 5.
2. **Program prints partial UTF-8 / ANSI sequences split across chunks** → phone parser keeps state across chunks. Test in Task 4.
3. **A command that never exits (dev server) and the phone leaves** → keeps running; terminal still listed and replayable later. Test in Task 1.
4. **cwd outside known projects or `..` tricks in termOpen** → `bad_request`. Test in Task 2.
5. **`lsof`/`ss` missing or erroring** → no devServers, no crash, nothing logged per poll after the first. Test in Task 3.

---

### Task 1: Daemon — terminals.ts
`TerminalManager(o: { spawnPty?: PtyFactory; now?: () => number })` with `open({cwd, cmd?, cols, rows, sessionId?}) → TermInfo`, `input(id, data)`, `resize(id, cols, rows)`, `kill(id)`, `list(): TermInfo[]`, `replay(id, fromOffset) → { offset: number; data: string; dropped: boolean }`, `killAll()`, events `'data' (id, offset, data)` and `'exit' (id, code)`. `TermInfo = { termId, cwd, cmd?, title, sessionId?, basic, running, exitCode?, offset }`. Interactive shell = `$SHELL -l` (Windows `powershell.exe`); with `cmd` = shell `-lc cmd`. Tests with a fake PTY: ring keeps the last 256 KB and replay reports `dropped`; offsets monotonically increase; 9th open → conflict; exit event; idle sweep kills after 24 h without output; one real-PTY smoke test (`echo hi`), skipped if the module is missing.

### Task 2: Daemon — scripts and terminal requests
`listScripts(cwd) → { manager: 'npm'|'pnpm'|'yarn'|'bun', scripts: { name, cmd }[] }` (lockfile detection). Requests `termOpen`, `termInput`, `termResize`, `termKill`, `termList`, `termReplay`, `listScripts`; events `term{termId, offset, data}` and `term_exit{termId, code}` broadcast; `hello_ok` includes `terminals`. Tests: scripts per lockfile; termOpen with an unknown cwd and with `../` → bad_request; open/input/replay round trip through the server with a fake PTY.

### Task 3: Daemon — ports.ts
Pure parsers `parseLsof(text)`, `parseSs(text)`, `parseWinNet(json)` → `{ port, pid, process }[]`; `cwdOf(pid)` (mac `lsof -a -p PID -d cwd -Fn`, linux `/proc/PID/cwd`); `guessFramework(dir)`; `DevServerPoller` (10 s while connected) → `machine.devServers: { port, pid?, process, cwd?, project?, framework?, fromTerminal: boolean }[]` emitted in the `machine` event when it changes. Tests on captured outputs; poller with an injected lister that throws → empty list, logged once.

### Task 4: Android — ANSI parser and terminal buffer
`class TermBuffer(maxLines = 5000)` with `append(chunk: String)`, `lines: List<TermLine>`, `TermLine(spans: List<TermSpan>)`, `TermSpan(text, fg: Int?, bold: Boolean)`. Tests: SGR colours/bold/reset; `\r` overwrite (progress bar); `\b`; `ESC[K`; `ESC[2A` rewrites two lines up; unknown sequences dropped; an ESC sequence split across chunks; line cap.

### Task 5: Android — terminal state and protocol
Models (`TermInfo`, `TermEvent`, `ScriptsReply`), Store calls, `Store.terms: StateFlow<Map<String, TermUi>>` (info + buffer + offset) fed by `term`/`term_exit` events; on hello, `termReplay` from each terminal's offset. Test: events applied in order; a duplicate/old offset chunk is ignored; replay with `dropped` adds the marker line.

### Task 6: Android — Terminal tab
Session tab "Terminal" (after Git): terminal chips (title, live dot, ✕), "+" (new shell in the session folder), script shortcuts row (from `listScripts`: "dev", "test", … → opens a terminal running `<manager> run <name>`); output `LazyColumn` (mono, sticks to bottom unless scrolled up); input line (send on IME action with `\r`) + extra-keys row; long-press a line → Ask (onAsk "In the terminal (`<title>`):\n```\n<line>\n```\n") · Copy · Open file. Tests with a fake source: script tap opens `npm run dev`; typing + send calls input with `\r`; Ctrl then `c` sends `\u0003`; long-press → Ask prefix; basic terminals show "basic terminal".

### Task 7: Android — dev servers on Home
`machine.devServers` in the model; Home group "Running on your laptop": port, framework, project, "from terminal" tag. Test with a machine state of two servers.

### Task 8: Docs and build
Protocol rows, setup note (no compiler needed; basic terminal fallback), full suites, release build < 15 MB.
