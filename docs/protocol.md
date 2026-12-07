# Phone ↔ daemon protocol (v2)

One WebSocket per phone: `wss://<tunnel-host>/v1`, where `<tunnel-host>` is the Cloudflare quick-tunnel host (`*.trycloudflare.com`) from the pairing QR. The daemon itself listens on `127.0.0.1:<port>` only; `cloudflared` forwards to it. Every frame is one UTF-8 JSON object. Both plans (daemon, Android) implement exactly this file; change it here first.

## Envelope

- Client → daemon request: `{"id": <int>, "type": "<name>", ...fields}`
- Daemon → client reply: `{"replyTo": <int>, "ok": true, ...result}` or `{"replyTo": <int>, "ok": false, "error": {"code": "<code>", "message": "<text>"}}`
- Daemon → client event: `{"type": "event", "sessionId": "<id>"|null, "seq": <int>, "event": {...}}` — `seq` increases by 1 per session, starting at 1. Machine-level events use `sessionId: null` and are not sequenced (`seq: 0`).

Error codes: `unauthorized`, `bad_request`, `not_found`, `conflict`, `unsupported`, `cli_error`, `internal`. Error objects may carry extra fields, e.g. `paths: string[]` on `discard` conflicts.

State notes: a turn that ends with ACP stopReason `end_turn` moves the session to `done`; other stop reasons (e.g. `cancelled`) move it to `idle`. Both accept new prompts. `turn_end` is always sent after that turn's `changes` event.

## Handshake

First frame must be `{"id":1,"type":"hello","token":"<hex>","protocol":2,"lastSeq":{"<sessionId>":<int>,...}}`.
Wrong token → reply `unauthorized` then close with code 4401. Reply `ok` carries `machine` (see below) and `sessions: SessionSummary[]`. The daemon then sends every event with `seq > lastSeq[sessionId]` for each live or ended session in its log (all events if the session is absent from `lastSeq`).

## Connection rules

- `hello` must arrive within **5 s** of the WebSocket opening, or the daemon closes with 4401.
- Wrong tokens are counted per client IP (`CF-Connecting-IP`): after **5 in 10 min** that IP's upgrades get **HTTP 429** for **1 h**, before any token check. 50 failures across all IPs in an hour raise `machine.alarm`.
- The daemon pings every **25 s** and drops a client that missed the previous pong. Clients ping at ≤ 25 s too (Cloudflare closes idle WebSockets after ~100 s).
- HTTP: `GET /healthz` → `200 ok`; any other path → 404. Only `/v1` upgrades.

## Pairing payload (QR)

`{"v":2,"url":"wss://<host>.trycloudflare.com/v1","token":"<64 hex>","name":"<computer>","id":"<machine id>"}`. v1 payloads (`host`/`port`) are not accepted; re-pair.

## Types

```
Machine        { id, name, os: "mac"|"linux"|"wsl"|"windows", clis: CliInfo[],
                 awake: { holding: bool, lidProtected: bool, method: "pmset"|"systemd-inhibit"|"powercfg"|null, lidWanted: bool, reason: "protected"|"off"|"idle"|"refused", detail?: string },
                 tunnel: { url: string|null, healthy: bool }, alarm?: true }
CliInfo        { id: "kiro" | "claude", name: "kiro-cli" | "Claude Code", installed: bool, version?: string, loggedIn?: bool }
SessionState   "starting" | "working" | "needs_you" | "idle" | "done" | "error" | "ended"
AskBefore      "everything" | "risky" | "nothing"
SessionSummary { id, title, cwd, project, branch?: string, cli, model?: string, agent?: string,
                 askBefore, state, createdAt, updatedAt, lastSeq, added: int, removed: int, filesChanged: int,
                 queued: int, pending: PermissionRequest[] /* oldest first */, pendingPermission?: PermissionRequest /* = pending[0] */ }
PermissionRequest { requestId, toolCallId, title, kind: string, detail?: string,  // command or path
                    options: { optionId, name, kind: "allow_once"|"allow_always"|"reject_once"|"reject_always" }[] }
ChangeFile     { path, status: "M"|"A"|"D"|"R"|"?", added: int, removed: int, fromSession: bool, hadPriorChanges: bool }
SavedSession   { id, cwd, title, updatedAt }
UsageDay       { date: "YYYY-MM-DD", credits?: number, costUsd?: number, tokens?: int, prompts: int, toolCalls: int, filesChanged: int, activeMinutes: int }
```

## Attachments

`attachments: Attachment[]` on `prompt` / `newSession`:
`{"kind":"image","mime":"image/png","dataB64":"…","name"?:"shot.png"}` (≤ 5 MB, `image/*` only) or `{"kind":"file","path":"src/a.ts"}` (relative to the session folder).
Images go to the agent as ACP image blocks when it supports them; otherwise they are saved under `<project>/.remote-control/attachments/` (git-excluded via `.git/info/exclude`) and the path is appended to the prompt text. Files become ACP resource links. Bad attachments → `bad_request`. Frames may be up to 8 MB.

## Requests

| type | fields | ok result |
|---|---|---|
| `hello` | token, protocol, lastSeq | machine, sessions |
| `listProjects` | — | `projects: {path, name, lastUsed?}[]` (recent cwd's + immediate subfolders of `~/` configured roots) |
| `listDirs` | path (absolute; empty = home) | `dirs: {name, path}[]` (folder browser for New session) |
| `listSessions` | — | `sessions: SessionSummary[]` |
| `listSaved` | — | `saved: SavedSession[]` (kiro history) |
| `newSession` | cwd, cli, model?, agent?, askBefore, prompt?, attachments?, worktree? | `session: SessionSummary`. `worktree: true` runs the session in `<repo-parent>/.rc-worktrees/<repo>-<slug>` on branch `rc/<slug>` (base = current branch); not a git repo → `bad_request`. `SessionSummary.worktree?: {path, cwd, branch, base, repo}`; `SessionSummary.savedId` is the agent's session id (pass to `resume`) |
| `resume` | savedSessionId | `session` or error `unsupported` |
| `prompt` | sessionId, text, attachments? | — (progress arrives as events). If a turn is running the prompt is **queued** (max 5, else `conflict`) and runs when the turn ends; `cancel`, errors and `endSession` clear the queue. |
| `cancel` | sessionId | — |
| `endSession` | sessionId, worktree?: `keep`\|`merge`\|`delete` | — . `merge` = `git merge --no-ff` into the base in the main checkout, then the session ends and the worktree is removed; refused with `conflict` while the agent is busy, if either checkout is dirty, the main checkout is off the base, or the merge conflicts (aborted). `delete` removes the worktree and branch. |
| `searchSessions` | query | `hits: {sessionId?, savedId?, title, snippet, cwd}[]` — case-insensitive over titles and user prompts, max 30 |
| `listAllSessions` | cursor?, limit? (50, max 200), cli?, project?, state? | `sessions: {sessionId?, savedId?, cli, title, cwd, project, branch?, state, updatedAt, needsYou}[]`, `next?`, `total` — live + ended + saved (kiro-cli and Claude Code) newest first, needs-you on top; a saved session that is live shows once |
| `renameSession` | sessionId, title | `session: SessionSummary` |
| `designList` | cwd | `artifacts: {id, title, kind, createdAt, updatedAt, versions[], ready[], agent?, sessionId?}[]` from `<cwd>/.rc/artifacts` |
| `designStart` | cwd, request, kind (screen·flow·component·landing·logo·table), cli, device, theme, variations (1–4, default 1), artifactId? (next version), notes?[] | `{artifactId, version, sessionId}` — the agent writes `.rc/artifacts/<id>/v<N>/index.html`; reuses the design's live session |
| `designGet` | cwd, artifactId, version | `{files: {path: base64}, sizeBytes}` (≤ 5 MB) |
| `designDelete` | cwd, artifactId | — |
| `designShare` | cwd, artifactId, version, hours? (24, max 168) | `{shareId, url, expiresAt}` — read-only link through its own tunnel, works while the computer is on |
| `designUnshare` | shareId | — |
| `setLidProtection` | on: boolean | — . Saves the choice (config `lidProtection`, default on) and applies it now; `machine.awake.lidWanted` reports it. `machine.stats` = `{cpu, mem, battery?, charging?, uptimeS}`, re-sent every 15 s while a phone is connected. On = stay reachable: kept awake with lid-close protection from daemon start until it stops, not only during turns. Off = keep awake (lid open) only while an agent works. `awake.reason`/`detail` say why the lid isn't protected. |
| `listWorktrees` | — | `worktrees: {path, cwd, branch, base, repo, title, sessionId?}[]` — worktrees the computer remembers (kept, or from before a restart) whose folder still exists |
| `finishWorktree` | path, action: `merge`\|`delete` | — . For a worktree with no running session (else `conflict`); same merge rules as `endSession`. |
| `permission` | sessionId, requestId, optionId | — ; error `conflict` if already answered |
| `setModel` / `setAgent` | sessionId, value | — or `unsupported` |
| `agentInfo` | sessionId | `info: {modes?, configOptions?, models?} \| null` (what the CLI offers for the model/agent pickers) |
| `getChanges` | sessionId | `files: ChangeFile[], otherSessionInRepo: bool` |
| `getDiff` | sessionId, path | `diff: string` (unified, capped at 256 KB; `truncated: bool`) |
| `listFiles` | sessionId, path | `entries: {name, path, dir: bool, size?: int}[]` |
| `readFile` | sessionId, path | `text: string, truncated: bool` (capped 256 KB; binary → `binary: true`) |
| `commit` | sessionId, message | `commit: "<short sha>"` |
| `discard` | sessionId, paths, confirmPrior: bool | — ; error `conflict` listing paths with prior changes if `confirmPrior` is false and any has `hadPriorChanges` |
| `revertHunk` | sessionId, path, hunk: int (0-based index in `getDiff`), hunkHash: string (sha1 of the hunk text from its `@@` line, lines joined with `\n`) | — ; error `conflict` "the file changed — reload the diff" when the hash no longer matches |
| `searchFiles` | sessionId, query | `files: {path}[]` — fuzzy match over tracked + untracked (not ignored) files, best first, max 50 |
| `grep` | sessionId, query, regex?: bool, caseSensitive?: bool | `matches: {path, line, text}[]`, `truncated: bool` — ripgrep when available, else built in; max 200 matches, 5 s, skips files over 1 MB, `text` capped at 300 chars; invalid regex → `bad_request` |
| `gitBlame` | sessionId, path | `lines: {line, sha, author, time, summary}[]` — `time` in unix seconds; uncommitted lines have author "Not committed yet" |
| `gitFileLog` | sessionId, path | `commits: {sha, author, time, subject}[]` — follows renames, newest first, max 30 |
| `gitStatus` | sessionId | `{branch?, detached, upstream?, ahead, behind, hasRemote, hasCommits, files: {path, status: M\|A\|D\|R\|?, staged, added, removed}[]}` — whole repo limited to the session folder; a file staged and also edited appears twice |
| `gitStage` / `gitUnstage` | sessionId, paths? (absent/empty = all) | — |
| `gitCommit` | sessionId, message, amend?: bool, push?: bool | `{sha}` — commits what is staged; nothing staged (and not amend) → `bad_request` |
| `gitPush` | sessionId | `{branch, setUpstream}` — sets upstream on first push; no remote / detached → `bad_request`; never forces |
| `gitPull` | sessionId | `{updated}` — `--ff-only`; both sides moved → `conflict` |
| `gitFetch` | sessionId | — (network ops time out after 60 s; no credential prompts) |
| `gitStash` | sessionId, action: list\|push\|pop\|drop, ref? (`stash@{n}`), message? | `{stashes: {ref, message, time}[]}` (after the action); pop conflict → `conflict` |
| `gitBranches` | sessionId | `{current?, branches: {name, remote, upstream?, ahead, behind, time}[]}` |
| `gitBranchCreate` | sessionId, name, from? | — (switches to it) ; invalid name → `bad_request` |
| `gitSwitch` | sessionId, name (`origin/x` → local `x` tracking it) | — ; would overwrite local changes → `conflict` with git's reason |
| `gitLog` | sessionId, cursor? | `{commits: {sha, parents[], author, time, subject, refs[]}[], next?}` — 50 per page, topo order over HEAD, branches and remotes |
| `gitShow` | sessionId, sha | `{commit: {…, body}, files: {path, status, added, removed}[], diff, truncated}` |
| `gitRevertCommit` / `gitCherryPick` | sessionId, sha | `{sha}` — conflicts are aborted → `conflict`, nothing changed |
| `gitCreatePr` | sessionId, title?, body? | `{url}` via `gh pr create`; without `gh` → `unsupported` with `compareUrl` (GitHub remotes) |
| `suggestCommitMessage` | sessionId | `{message}` from the staged diff via the session's CLI in one-shot mode; CLI without one-shot → `unsupported` |
| `listScripts` | sessionId \| cwd | `{manager: npm\|pnpm\|yarn\|bun, scripts: {name, cmd}[]}` |
| `termOpen` | sessionId \| cwd (inside a known project), cmd?, cols, rows | `{terminal: TermInfo}` — max 8 running → `conflict` |
| `termInput` | termId, data | — (raw bytes: `\r` for Enter, `\u0003` for Ctrl-C) |
| `termResize` | termId, cols, rows | — |
| `termKill` | termId | — (an exited terminal is removed) |
| `termList` | — | `{terminals: TermInfo[]}` |
| `termReplay` | termId, fromOffset | `{offset, data, dropped}` — `dropped` when output before the ring's 256 KB was discarded |
| `previewOpen` | port | `{previewId, port, url, cookie}` — starts (or reuses) the proxy + tunnel for that dev port; the cookie rotates on every open; nothing listening → `bad_request`; tunnel failure → `internal` with a readable message (≤ 30 s) |
| `previewClose` | previewId | — (detaches; the tunnel stays up while the dev server runs) |
| `previewNetDetail` | previewId, requestId | `{entry: NetRecord}` |
| `previewReplay` | previewId, requestId | `{entry: NetRecord}` — re-sent to the dev server, recorded as a new entry |
| `getUsage` | days (default 7) | `days: UsageDay[]` |

All `path` fields in file/diff requests are relative to the session cwd; anything resolving outside it (`..`, absolute, symlink escape) → `bad_request`.

## Events (`event.kind`)

| kind | payload |
|---|---|
| `state` | `state: SessionState, summary: SessionSummary` |
| `user` | `text`, `attachments?: {kind, name?, path?}[]` (echo of a prompt, so other views see it; no image data) |
| `queued` | `text, position` — a follow-up is waiting; a later `user` event with the same text means it started |
| `queue_cleared` | `count` — waiting follow-ups were dropped (cancel, error, end) |
| `acp` | `update`: the ACP `session/update` `update` object, verbatim (`agent_message_chunk`, `agent_thought_chunk`, `tool_call`, `tool_call_update`, `plan`, `available_commands_update`, `current_mode_update`, …) |
| `permission` | `request: PermissionRequest` |
| `permission_resolved` | `requestId, optionId, by: "phone"|"policy"|"cancel"` |
| `turn_end` | `stopReason` (ACP stop reason) |
| `changes` | `files: ChangeFile[]` (sent after any edit-kind tool call completes) |
| `error` | `message` |
| `machine` (sessionId null) | `machine: Machine` |

## Terminals

`TermInfo = {termId, cwd, cmd?, title, sessionId?, basic, running, exitCode?, offset, pid}`. Offsets count UTF-16 code units of output since the terminal started. `hello_ok` carries `terminals: TermInfo[]`; the phone replays each from its last offset. Events (sessionId `null`): `term {termId, offset, data}` — `offset` is the end offset of `data`; `term_exit {termId, code}`. `basic: true` means no PTY was available (pipes with `FORCE_COLOR=1`).

`machine.devServers: {port, pid?, process, cwd?, project?, framework?, fromTerminal}[]` — refreshed every 10 s while a phone is connected; a `machine` event is sent when it changes.

## Preview

The preview proxy accepts only requests (and WebSocket upgrades) carrying cookie `rc_preview=<cookie>`; the app sets it in the WebView for the preview URL. Upstream sees `Host`/`Origin` as `localhost:<port>`; `Location` headers pointing at `localhost:<port>` become relative and `Set-Cookie` loses `Domain=localhost`. Event `preview_net {previewId, entry: {id, method, url, status, type, size, ms, error?}}` for every completed request (ring of 500). `NetRecord` adds headers, bodies (text types, ≤ 64 KB), sizes and timings (`start`, `ttfb`, `end` in ms since epoch). `DevServer` gains `termId` when the server descends from one of our terminals (the Server tab shows that terminal's output).
