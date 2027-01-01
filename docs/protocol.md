# Phone ↔ daemon protocol (v2)

One WebSocket per phone: `wss://<tunnel-host>/v1`, where `<tunnel-host>` is the Cloudflare quick-tunnel host (`*.trycloudflare.com`) from the pairing QR. The daemon itself listens on `127.0.0.1:<port>` only; `cloudflared` forwards to it. Every frame is one UTF-8 JSON object. The same frames can also travel through the optional [relay](#relay-optional-second-way). Both plans (daemon, Android) implement exactly this file; change it here first.

## Envelope

- Client → daemon request: `{"id": <int>, "type": "<name>", ...fields}`
- Daemon → client reply: `{"replyTo": <int>, "ok": true, ...result}` or `{"replyTo": <int>, "ok": false, "error": {"code": "<code>", "message": "<text>"}}`
- Daemon → client event: `{"type": "event", "sessionId": "<id>"|null, "seq": <int>, "event": {...}}` — `seq` increases by 1 per session, starting at 1. Machine-level events use `sessionId: null` and are not sequenced (`seq: 0`).

Error codes: `unauthorized`, `bad_request`, `not_found`, `conflict`, `unsupported`, `cli_error`, `internal`. Error objects may carry extra fields, e.g. `paths: string[]` on `discard` conflicts.

State notes: a turn that ends with ACP stopReason `end_turn` moves the session to `done`; other stop reasons (e.g. `cancelled`) move it to `idle`. Both accept new prompts. `turn_end` is always sent after that turn's `changes` event.

A request may carry `reqId: "<string>"`. The daemon runs a `reqId` once and gives a repeat within 10 minutes the first answer; a failed request can be tried again with the same id. The app sends it with `prompt` and `newSession`, so a message whose answer got lost is not run twice.

## Handshake

First frame must be `{"id":1,"type":"hello","token":"<hex>","protocol":2,"lastSeq":{"<sessionId>":<int>,...}}`.
Wrong token → reply `unauthorized` then close with code 4401. Reply `ok` carries `machine` (see below) and `sessions: SessionSummary[]`, and `relay: {url, key}` when a relay is set up, so a phone paired earlier learns it. The daemon then sends every event with `seq > lastSeq[sessionId]` for each live or ended session in its log (all events if the session is absent from `lastSeq`).

## Connection rules

- `hello` must arrive within **5 s** of the WebSocket opening, or the daemon closes with 4401.
- Wrong tokens are counted per client IP (`CF-Connecting-IP`): after **5 in 10 min** that IP's upgrades get **HTTP 429** for **1 h**, before any token check. 50 failures across all IPs in an hour raise `machine.alarm`.
- The daemon pings every **25 s** and drops a client that missed the previous pong. Clients ping at ≤ 25 s too (Cloudflare closes idle WebSockets after ~100 s).
- HTTP: `GET /healthz` → `200 ok`; any other path → 404. Only `/v1` upgrades.

## Pairing payload (QR)

`{"v":2,"url":"wss://<host>.trycloudflare.com/v1","token":"<64 hex>","name":"<computer>","id":"<machine id>"}`. v1 payloads (`host`/`port`) are not accepted; re-pair. With a relay it also has `"relay":{"url":"https://<host>","key":"<64 hex>"}`; `url` may then be `""` when the tunnel is not up. The phone replaces the saved tunnel address with `machine.tunnel.url` whenever the daemon reports a new one. `sealed`, `key` and `code` are described under "Keys of each device".

## Relay (optional second way)

A Cloudflare Worker (`relay/`) that phone and computer both connect **out** to on port 443, for networks that block the tunnel's port 7844. Set up with `rc relay setup`; the setting is in `~/.remote-control/relay.json`.

**Routes.** The phone tries: relay over WebSocket, tunnel, relay over plain HTTPS. The route that worked last goes first (plain HTTPS always last). The next one starts when the one before fails or stays silent for 2 s; the first good `hello` wins and the others are closed. The computer keeps one link to the relay: WebSocket, or plain HTTPS where WebSockets are blocked. For each phone it opens a local connection to `/v1`, so everything else in this file is unchanged.

**Addresses.** All need `Authorization: Bearer <key>`; a wrong key or path gives 404.

- `/r/<room>/<computer|phone>/ws`: WebSocket with binary frames, at most 1 MB each.
- `POST …/open` → `{sid}`; `POST …/send?sid&n` (body: `[length u32][frame]…`, `n` counts up, a repeated `n` is ignored); `GET …/recv?sid&ack` (held up to 20 s; header `x-last` is the next `ack`); `POST …/close?sid`.
- `GET /r/<room>/status` → `{computer: bool, phones: int}`.
- A refused or ended link answers 410 with the close code in `x-close`: 4404 the computer is not connected, 4409 replaced by a newer connection, 1001 gone, 1009 too big, 1013 too many phones (16).

A phone's link carries bare payloads. The computer's link carries `[type u8][phone id u32][payload]`: 1 open (payload: the phone's IP address), 2 data, 3 close (payload: code u16).

**Seal.** The relay can't read what passes through. Numbers are big-endian; `HKDF` is HKDF-SHA256 with the 32 token bytes as key material.

1. `room` = hex of HKDF(salt empty, info `rc relay v1 room`, 16 bytes).
2. The phone sends a greeting `[1][16 random bytes]`; the computer answers with its own.
3. Two keys = HKDF(salt = phone random ‖ computer random, info `rc relay v1 from phone` / `rc relay v1 from computer`, 32 bytes).
4. Each record is AES-256-GCM of `[kind u8][body]` with the 16-byte tag at the end. The nonce is 4 zero bytes and a u64 counter per direction, so a changed, repeated, lost or reordered record does not open and the link is dropped.

Kinds: 0 last (or only) piece of a JSON frame, 1 piece with more to follow (pieces are at most 256 KB), 2 ping, 3 pong, 4 bytes next to the messages (a live picture): `[meta length u16][meta JSON][bytes]`, at most 256 KB in one record. An unknown kind is ignored. The phone pings every 20 s or so; each side drops a link that was silent too long (phone 45 s, computer 75 s). A first record that does not open counts as a wrong token and closes with 4401.

Both implementations check the same fixed values: `daemon/test/relaycrypto.test.ts` and `RelaySealTest.kt`.

**On the tunnel too** (feature `sealedTunnel`, and `sealed: true` in the pairing code). The phone may open `/v1` with the same greeting as a binary frame; the computer answers with its own, and from then on every frame is a sealed record. Text frames are then refused (4400). A record that does not open closes with 4401 before `hello` (counted as a wrong token) and with 4400 after it. Once the phone knows that a computer seals, it never again sends a readable `hello` to it, not even when the sealed attempt fails: falling back would let anyone on the way get the token by breaking that attempt. After going back to an older rc, scan the code again.

**What is protected.** Neither the relay nor the tunnel's provider receives the token or can read what passes. Exceptions: an older app or an older rc on the tunnel (readable `hello`), and the first connection after an update, when the phone doesn't know yet that the computer seals. A token that was once sent readable should be replaced after both sides are updated. With seal v1, someone who recorded the traffic and later gets the token can read it; v2, below, prevents that.

## Types

```
Machine        { id, name, os: "mac"|"linux"|"wsl"|"windows", clis: CliInfo[],
                 awake: { holding: bool, lidProtected: bool, method: "pmset"|"systemd-inhibit"|"powercfg"|null, lidWanted: bool, reason: "protected"|"off"|"idle"|"refused", detail?: string },
                 tunnel: { url: string|null, healthy: bool }, alarm?: true,
                 features?: string[],                       // optional protocol features, see below; absent = none
                 version?: { package: string, commit?: string } } // daemon/package.json version + git short sha (absent outside a git checkout)
CliInfo        { id: "kiro" | "claude", name: "kiro-cli" | "Claude Code", installed: bool, version?: string, loggedIn?: bool }
SessionState   "starting" | "working" | "needs_you" | "idle" | "done" | "error" | "ended"
AskBefore      "everything" | "risky" | "nothing"
SessionSummary { id, title, cwd, project, branch?: string, cli, model?: string, agent?: string,
                 askBefore, state, createdAt, updatedAt, lastSeq, added: int, removed: int, filesChanged: int,
                 queued: int, pending: PermissionRequest[] /* oldest first */, pendingPermission?: PermissionRequest /* = pending[0] */,
                 context?: { pct: int, used?: int, size?: int },   // feature contextMeter: context fill as the CLI last reported it (Kiro: percent only)
                 limit?: { cli, resetsAt: ISO } }                 // feature failover: waiting for this CLI's usage limit to reset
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
| `memory` | `count, items: {title, from: "note"\|"decision"\|"claude"\|"kiro"}[]` — feature `memoryLine`: what a new session was told about the project (see "Project memory"); right after the session's first `state` event |
| `context_tidied` | `by?: "rc"` — feature `contextMeter`: the context was compacted, by rc (`by: "rc"`) or by the CLI itself (fill fell sharply) |
| `limit` | `cli, resetsAt: ISO, estimated?: true` — feature `failover`: the CLI is out of usage and no other CLI can take over; the session is `needs_you`, its queue is kept, and the failed prompt is sent again after `resetsAt` (`estimated`: the CLI gave no time, rc tries again in an hour) |
| `failover` | `from, to, sessionId, resetsAt?: ISO` — feature `failover`: the CLI is out of usage, so the task continues in the new session `sessionId` (other CLI); this session ends right after |
| `machine` (sessionId null) | `machine: Machine` |
| `notice` (sessionId null) | `topic: "schedule_run"\|"board_comment"\|"update_available", title, text, ref?: string` — show as a phone notification; `title` ≤ 100, `text` ≤ 500, `ref` ≤ 128 characters, single line, control and bidi-override characters removed; not replayed on reconnect. Clients ignore topics they do not know. |

## Keys of each device

The token alone says "someone who scanned the code". With keys, each side also proves which device it is (feature `phones`; `"key"` in the pairing code). Everything in "Seal" stays the same except the greeting and how the record keys are made.

- The computer has a P-256 key of its own (`~/.remote-control/computer-key.pem`). Its fingerprint, base64url of the first 16 bytes of SHA-256 over the 65-byte public point, is `"key"` in the pairing code.
- Each phone has a P-256 key inside the Android Keystore. It can sign, but can't be copied out of the phone.
- `"code"` in the pairing code adds **one** phone, once, within 10 minutes.

1. Phone → `[2][16 random][65-byte temporary public key]`.
2. Computer → `[2][16 random][65-byte temporary key][65-byte own key][signature]`. The signature (ECDSA, SHA-256, DER) covers `rc computer v2` ‖ the phone's greeting ‖ the answer up to the signature. The phone checks the signature and the fingerprint, and sends nothing when either is wrong.
3. Record keys = HKDF-SHA256(key material = 32 token bytes ‖ ECDH secret of the temporary keys, salt = SHA-256(both greetings), info `rc relay v2 from phone` / `rc relay v2 from computer`, 32 bytes). The temporary keys are thrown away, so a recording can't be opened later, also not with the token.
4. `hello` has `"phone":{"key":"<SPKI, base64>","name":"…","sig":"<base64>","code":"<only the first time>"}`. `sig` covers `rc phone v2` ‖ both greetings, so it is worth nothing on another connection.

Once one phone has a key, a `hello` without a known key is refused with `unauthorized`, also with the right token, also from older apps, and also after the last phone was removed. A new token clears the list. Requests: `phoneList` → `{phones:[{phoneId,name,addedAt,lastSeenAt,you,online}]}`, `phoneRemove {phoneId}` (its connection is closed at once). On the computer: `rc phones`, `rc phones remove <number>`.

## Optional features

`Machine.features` lists what this daemon offers beyond the base protocol. The phone shows the UI for a feature only when it is listed, so a new app works with an old daemon. Additive requests get a feature name instead of a `PROTOCOL_VERSION` bump.

| feature | meaning |
|---|---|
| `sendNow` | `queued` events carry `queueId`; `sendNow` request |
| `lidTimeout` | `setLidTimeout` request, `awake.lidTimeoutMin` |
| `newSessionTitle` | `newSession` accepts a title |
| `questions` | `question` / `question_resolved` events and answers |
| `update` | `updateCheck`, `updateApply`, `update_progress` (below) |
| `schedules` | the scheduler (below); left out when `schedules.json` or `runs.json` was saved by a newer rc (scheduler requests then reply `unsupported`) |
| `boards` | boards (below) |
| `boardShare` | board links (below) |
| `boardAi` | board AI helpers and board to code (below) |
| `recap` | `recap` (below) |
| `webhooks` | the webhook schedule rule (below) |
| `knowledge` | the knowledge graph and memory for new sessions (below) |
| `notes` | written notes in the vault: the `notes*` / `note*` requests and `notes` in `knowledgeGraph` (below) |
| `containers` | Docker containers and compose projects (below); always listed — `containerList` says whether Docker is installed and running |
| `phones` | every phone has its own key ("Keys of each device"); `phoneList`, `phoneRemove` |
| `browser` | an agent's browser that the phone can watch and take over (below) |
| `memoryLine` | `memory` events: every new session gets project memory (below) |
| `contextMeter` | `SessionSummary.context` and `context_tidied` events: rc compacts Claude's context by itself (below) |
| `failover` | `failover` and `limit` events, `SessionSummary.limit`: a usage limit switches CLI or waits for the reset (below) |
| `codeMap` | the code map: `code_*` tools for sessions, and `repos` in `knowledgeGraph` adds repo nodes and repo→repo edges (below) |

## The AI handles it (features `memoryLine`, `contextMeter`, `failover`)

Automatic, no requests and no settings.

- **Project memory.** Every new session (and a resumed Claude session) is told, without a model call, what rc knows about the project: the project's written notes and decisions (while the knowledge graph is on; with its `memory` setting, also matching notes from other projects) and what the *other* CLI remembers about the project (for Kiro: `<project>/CLAUDE.md`, `<project>/.claude/CLAUDE.md`, `~/.claude/projects/<slug>/memory/*.md` except `MEMORY.md`; for Claude: `<project>/.kiro/steering/*.md` except `inclusion: manual|fileMatch`). Read-only, ≤ 4,000 characters, worktrees use their main repo. Claude receives it as `systemPrompt: {mode: "append"}` on `session/new` (`session/load` when resumed); other CLIs before the first prompt (not shown in the chat). One `memory` event lists the items.
- **Context.** `SessionSummary.context` follows the CLI's reports (Claude `usage_update` `used/size`; Kiro `session_info_update._meta.kiro.contextUsage.usagePercentage`); it is not broadcast on every change (the phone reads the same `acp` events). When a turn ends with a Claude session ≥ 80% full and the agent offers `/compact`, rc sends `/compact <keep/drop hint>` as a hidden turn (state `working`, no `user` event, its output not logged), then `context_tidied {by: "rc"}`; prompts sent meanwhile queue. Once per crossing: armed again below 60%. A fall of ≥ 20 points from ≥ 30% (Kiro summarises itself at 80%; Claude compacts when idle) gives `context_tidied` without `by`.
- **Usage limits.** A turn the CLI rejects for a usage limit (Claude: error data `errorKind: "rate_limit"` with `rateLimit.status: "rejected"`, or a known limit text; Kiro: *unverified* "monthly usage limit" texts) is not an `error`. Throttling, login errors and crashes stay errors. If another CLI is installed, logged in and not out of usage itself, rc starts a session there in the same folder (same worktree, `askBefore`, schedule tag; title + ` · Kiro`) whose first message is the failed prompt, with a carry-over brief built from the log (goal, recent prompts, files changed, last reply) and project memory hidden before it; queued prompts move over (`queue_cleared` here); then `failover` and this session ends. Otherwise the `limit` event, `needs_you`, and the prompt is sent again after the reset; any new prompt from the user cancels that. Scheduled runs follow the task into the new session.

## The agent's browser (feature `browser`)

Agents get `browser_*` tools that drive a hidden Chromium in a process of its own. One browser is open at a time, for one session. Logins are kept in `~/.remote-control/browser/profile`, apart from the person's own browsers.

**State** is the session event `browser`, whole with every change: `{kind:"browser", open, control:"agent"|"you", site, title, step?:{n,text,at}, ask?, dialog?:{text,choice}, why?}`. `ask` is why the agent wants the person; `why` is why it closed unplanned. The notice topic `browser` (`ref`: the session) is sent when the agent asks for the person.

**Pictures** are made only while a phone watches, and only over a sealed connection (otherwise `unsupported`). Each is a record of kind 4 with meta `{kind:"browser",sessionId,n,w,h,mark?:{x,y,n}}` and a JPEG of at most 64 KB. `mark` is where the agent clicked, 0 to 1. The next picture is sent only after `browserGot`, so a slow line gets fewer pictures and never a queue of old ones.

| request | body | reply |
|---|---|---|
| `browserWatch` | `sessionId`, `on`, `ratio` (width / height of the view) | `conflict` when no browser is open |
| `browserFit` | `ratio` | |
| `browserGot` | | |
| `browserControl` | `sessionId`, `take` | |
| `browserInput` | `sessionId`, `kind`: `tap{x,y}`, `scroll{x,y,pages}`, `text{text}`, `clear`, `key{key}`, `back`, `reload`, `dialog{ok}` | `{field:{kind:"none"|"text"|"secret",label}}`. `conflict` unless the person has control |
| `browserSteps` | `sessionId` | `{steps:[{n,text,at,pic}]}`, the last 40 |
| `browserStepPic` | `sessionId`, `n` | `{pic}`: base64 WebP or null |
| `browserClose` | `sessionId` | |
| `browserClear` | | closes the browser and removes its logins and cookies |

**What needs the person.** A button that is hard to undo asks for approval first (`permission` of kind `browser`). Paying is always left to the person, and so are passwords and codes. While the person has control the agent's tools wait, and what the person types is neither logged nor given to the agent.

## Terminals

`TermInfo = {termId, cwd, cmd?, title, sessionId?, basic, running, exitCode?, offset, pid}`. Offsets count UTF-16 code units of output since the terminal started. `hello_ok` carries `terminals: TermInfo[]`; the phone replays each from its last offset. Events (sessionId `null`): `term {termId, offset, data}` — `offset` is the end offset of `data`; `term_exit {termId, code}`. `basic: true` means no PTY was available (pipes with `FORCE_COLOR=1`).

`machine.devServers: {port, pid?, process, cwd?, project?, framework?, fromTerminal}[]` — refreshed every 10 s while a phone is connected; a `machine` event is sent when it changes.

## Preview

The preview proxy accepts only requests (and WebSocket upgrades) carrying cookie `rc_preview=<cookie>`; the app sets it in the WebView for the preview URL. Upstream sees `Host`/`Origin` as `localhost:<port>`; `Location` headers pointing at `localhost:<port>` become relative and `Set-Cookie` loses `Domain=localhost`. Event `preview_net {previewId, entry: {id, method, url, status, type, size, ms, error?}}` for every completed request (ring of 500). `NetRecord` adds headers, bodies (text types, ≤ 64 KB), sizes and timings (`start`, `ttfb`, `end` in ms since epoch). `DevServer` gains `termId` when the server descends from one of our terminals (the Server tab shows that terminal's output).

## Update (feature `update`)

The daemon runs from a git checkout. `rc update` and the app update it with a fast-forward pull, check that the new code starts, and roll back if it does not.

| type | fields | ok result |
|---|---|---|
| `updateCheck` | — | `UpdateInfo` (runs `git fetch` first) |
| `updateApply` | force?: bool | `{from, to}` (short shas), then `update_progress` events. `conflict` if the checkout has local changes, has commits that are not on the tracked branch, is already up to date, another update is running, or an agent is working (unless `force`). `unsupported` if the daemon does not run from a git checkout with a tracked branch. |

```
UpdateInfo { current: string, latest?: string, branch?: string, behind: int, ahead: int,
             commits: {sha, subject}[] /* newest first, max 50 */, dirty: bool, busy: bool,
             restartable: bool /* false when rc was started by hand: the app says "restart rc to finish" */ }
```

Event `update_progress` (sessionId null): `{step: "fetch"|"pull"|"install"|"typecheck"|"health"|"rollback"|"restart"|"done", ok?: bool, message?: string, to?: string}`. Steps run in that order (`install` only when `daemon/package-lock.json` changed). Any failure is followed by `rollback` (`git reset --hard` to the previous commit; safe because a dirty tree is refused) and a final `{step: "done", ok: false, message}` with the reason. On success the daemon sends `{step: "restart", ok: true, to}` and exits about one second later; its service (systemd, launchd or `rc supervise`) starts the new code and the phone reconnects. Not restartable → `{step: "done", ok: true, message: "restart rc to finish"}` instead.

The daemon also checks every 12 hours while running and sends `notice {topic: "update_available", ref: <latest sha>}` once per new commit.

## Scheduler (feature `schedules`)

Schedules run agent prompts on a timer or on an event. Every run is a normal session (shown in the Sessions list, `SessionSummary.schedule = {id, name, runId}`), so every existing tool works on it. Stored in `~/.remote-control/schedules.json` and `runs.json`.

```
Schedule  { id, name, cwd, cli, model?, steps: Step[] /* 1–10, run in order in one session */,
            askBefore: "everything"|"risky"|"nothing" /* default risky; "nothing" only with worktree: true */,
            worktree: bool, rule: Rule, budget: Budget, missed: "skip"|"run_once",
            approvalTimeoutMin: int /* default 30; a run waiting on an approval longer is cancelled as "needs_you" */,
            enabled: bool, createdAt, updatedAt, nextRunAt?: string /* ISO, time rules only */, lastRun?: RunSummary }
Step      { prompt: string /* ≤ 8000 chars */, continueOnFailure: bool, passSummary: bool /* prefix the previous step's last reply */ }
Rule      { kind: "time", cron: string /* 5-field, local time; presets: "*/N * * * *", "M H * * *", "M H * * 1-5", "M H * * d,d" */ }
        | { kind: "commit", branch: string, remote: bool /* also watch the remote branch */ }
        | { kind: "files", paths: string[] /* relative to cwd, ≤ 20 */ }
        | { kind: "testFail", command: string /* run in cwd */, everyMinutes: int /* ≥ 5 */ }
        | { kind: "webhook", secret?: string /* set by the daemon */, rotate?: bool }
Budget    { maxMinutes: int /* per run, default 30, max 480 */, maxCostUsd?: number /* per run */, maxCostUsdPerDay?: number /* all runs of this schedule today */ }
Run       { id, scheduleId, scheduleName, trigger: "time"|"manual"|"commit"|"files"|"testFail"|"missed"|"webhook", startedAt, endedAt?,
            state: "running"|"done"|"failed"|"cancelled"|"needs_you"|"interrupted"|"skipped",
            sessionId?, step: int /* current or last step, 0-based */, steps: {state: "pending"|"running"|"done"|"failed"|"skipped", summary?}[],
            costUsd?: number, filesChanged: int, message?: string /* plain reason for failed/cancelled/skipped */ }
MorningReport { enabled: bool, at: "HH:MM" }
Report    { id, at, since, text, runs: Run[] }
```

| type | fields | ok result |
|---|---|---|
| `listSchedules` | — | `{schedules: Schedule[], paused: bool, report: MorningReport, timeZone: string, maxConcurrent: int}` |
| `saveSchedule` | schedule (no `schedule.id` = create) | `{schedule}`; bad fields → `bad_request` with a readable message |
| `deleteSchedule` | scheduleId | — (its runs are kept) |
| `setScheduleEnabled` | scheduleId, enabled | `{schedule}` |
| `setSchedulesPaused` | paused | — (pausing does not stop running runs; `cancelRun` does) |
| `runScheduleNow` | scheduleId | `{run}`; `conflict` if a run of it is still going or the concurrency limit is reached |
| `cancelRun` | runId | — |
| `listRuns` | scheduleId?, limit? (default 50, max 200) | `{runs: Run[]}` newest first |
| `setMorningReport` | enabled, at | `{report: MorningReport}` |
| `getMorningReport` | — | `{report?: Report}` the latest one |

Event `schedule_run` (sessionId null): `{scheduleId, runId, state, run: Run}` on every run change. A finished, failed, cancelled, skipped or needs-you run also sends `notice {topic: "schedule_run", ref: scheduleId}`. `Machine.nextRun?: string` is the earliest `nextRunAt` of enabled schedules (absent when paused).

Request fields never use the name `id` (it is the envelope's request id); schedules are addressed by `scheduleId`.

Rules: at most 2 scheduled runs at once (`maxConcurrent`); a schedule whose previous run is still going skips with state `skipped`. Missed time runs (computer asleep or rc stopped) follow `missed`: `skip`, or `run_once` (one run with trigger `missed`, however many were missed). Event rules are checked every 60 s and fire once per change (a commit triggers one run; a failing test command triggers when it starts failing, not again until it passes). A run left `running` when rc stopped is marked `interrupted` on start.

## Boards (feature `boards`)

A board is a canvas of frames (screens) with arrows, comments and approvals, stored in the project: `<cwd>/.rc/boards/<boardId>/board.json`, `comments.json`, `approvals.json` (append-only) and `versions/<n>.json` (the last 50 board states). The board UI is one web page, `daemon/web/board.html`. The phone shows it in a WebView and passes its requests over this connection, adding `cwd` and `boardId`. A client link (feature `boardShare`, below) serves the same page from a separate server.

```
Board     { id, title, createdAt, updatedAt, version: int /* +1 on every change */, frames: Frame[], links: Link[], tokens?: Record<string,string> }
Frame     { id, title, x, y, w, h, device: "phone"|"tablet"|"desktop", status: "draft"|"in_review"|"changes_requested"|"approved",
            source: {kind: "html", artifactId, version} | {kind: "wireframe", nodes: Node[]} | {kind: "image", dataUrl} ,
            missing?: true /* boardGet only: the design or version is gone */, pending?: true /* boardGet only: the agent is still making it */,
            task?: {sessionId?, pr?: string} /* never sent to board links */ }
Node      { id, type: "rect"|"text"|"line"|"arrow"|"path"|"image"|"kit"|"group", x, y, w, h, props: object, children?: Node[] /* group: positions relative to it */ }
Link      { id, from: frameId, to: frameId, label?: string }
Comment   { id, frameId, anchor: {selector?: string, x: number, y: number} /* x, y in 0–1 of the frame */, frameVersion?: int,
            author: {name, role: "owner"|"editor"|"commenter"|"reviewer"}, text, createdAt, resolved: bool,
            replies: {id, author, text, createdAt}[], voice?: bool, sentAt?: string, task?: {kind: "issue"|"session", url?, sessionId?} }
Approval  { id, frameId, version?: int, decision: "approved"|"changes_requested", by: string, at, note?: string }
```

| type | fields | ok result |
|---|---|---|
| `boardList` | cwd, or all: true | `boards: {id, title, updatedAt, frames: int, openComments: int}[]`; with `all` each also has `cwd` and `project`, from every known project and every folder with boards (below) |
| `boardCreate` | cwd, title | `{board}` |
| `boardDelete` | cwd, boardId | — |
| `boardGet` | cwd, boardId | `{board, comments, approvals}` |
| `boardApply` | cwd, boardId, ops: Op[] (≤ 100) | `{board}` — ops apply in order, all or nothing; last change wins per element |
| `boardHistory` | cwd, boardId | `versions: {version, at}[]` newest first |
| `boardRestore` | cwd, boardId, version | `{board}` (as a new version) |
| `commentAdd` | cwd, boardId, frameId, anchor, text (≤ 4000), voice? | `{comment}` |
| `commentReply` | cwd, boardId, commentId, text | `{comment}` |
| `commentResolve` | cwd, boardId, commentId, resolved | `{comment}` |
| `commentsSend` | cwd, boardId, frameId, cli? | `{artifactId, version, sessionId, sent: int}` — open comments of an `html` frame go to the agent as notes for the next design version; the frame moves to that version and the comments are marked sent |
| `commentToTask` | cwd, boardId, commentId, kind: "issue"\|"session", cli? | `{comment}` — `issue` runs `gh issue create`; `session` starts a session with the comment as the prompt |
| `frameDecision` | cwd, boardId, frameId, decision, note? | `{approval, board}` — also sets the frame status |
| `boardExport` | cwd, boardId | `{html}` — a printable sign-off sheet (frames, versions, approvals) |
| `boardPage` | — | `{html}` the board web page |

```
Op = {op: "addFrame", frame: Partial<Frame>} | {op: "updateFrame", frameId, set: Partial<Frame>} | {op: "removeFrame", frameId}
   | {op: "addLink", link: {from, to, label?}} | {op: "removeLink", linkId} | {op: "rename", title} | {op: "setTokens", tokens}
```

**Folders with boards.** The daemon remembers every folder a board was created in (`~/.remote-control/board-folders.json`, seeded from the known projects at start; folders that are gone or have no boards left are dropped). `boardList {all: true}` looks there as well as in known projects, and board, comment and design requests (`board*`, `comment*`, `frameDecision`, `suggestion*`, `designList`, `designGet`) accept those folders as `cwd`. Other requests (terminals, files, …) still need a known project.

**Board tools for sessions.** rc's MCP server (`/mcp`, wire name `rc-notes`, see notes below) also gives sessions `board_list`, `board_create`, `design_add`, `board_link` and `board_read`. They use the same code as the requests above and send `board_changed`. A session reads boards in any of the folders above but writes only in its own folder (the main repo for rc worktrees). rc's own design, Board AI, comment-task and design-token sessions don't get them. `design_add` takes one self-contained HTML page (≤ 2 MB UTF-8) and adds a frame, or with `frameId` saves the next version of that frame's design, marks its open comments sent and sets it back to `in_review`.

Limits: 200 frames, 500 links, 2000 comments per board; titles ≤ 200 characters; a wireframe ≤ 2000 nodes; an image frame ≤ 2 MB. Event `board_changed {boardId, version}` (sessionId null) after any change, so other views reload. Owner-side comments and approvals do not notify; client ones do (see `boardShare`).

## Board links (feature `boardShare`)

A client opens a board in any browser through a link. Each link has its **own server on its own port and its own Cloudflare tunnel**, never the control tunnel, so a leaked link cannot reach sessions, terminals, files or git. Links live in memory: they stop at their expiry, on revoke, and when rc restarts.

| type | fields | ok result |
|---|---|---|
| `boardShare` | cwd, boardId, role: "viewer"\|"commenter"\|"editor", hours (default 168, max 720), passcode? (4–32 chars), suggest? (editor edits wait for your OK; default true) | `{shareId, url, expiresAt, ready: bool}` — the URL holds a 256-bit token, stored only as a hash. `ready: false`: the new address had not reached public DNS when the daemon stopped waiting (it answers within about 45 s in all); the link usually works within a minute. The same request made twice at once returns one link |
| `boardUnshare` | shareId | — closes every open visitor connection |
| `boardShares` | cwd?, boardId? | `shares: {shareId, boardId, role, expiresAt, passcode: bool, suggest: bool, status: "active"\|"dead", error?: string, visitors: {name, since}[], recent: {name, at}[]}[]` |
| `suggestions` | cwd, boardId | `suggestions: {id, by, at, ops}[]` |
| `suggestionDecide` | cwd, boardId, suggestionId, accept: bool | `{board?}` |

A link is `dead` when its tunnel (cloudflared) stopped by itself after the link was handed out: the URL no longer works; it stays listed (with `error`) until revoked or expired.

Events (sessionId null): `board_visitor {shareId, boardId, name, joined: bool}`, `board_comment {boardId, frameId, commentId, name}`, `board_approval {boardId, frameId, decision, name}`, `board_suggestion {boardId, suggestionId, name}`. Client comments and decisions also send `notice {topic: "board_comment"}`.

**Visitor side** (served by the link's server):
- `GET /b/<token>/` → the board page (`Content-Security-Policy: default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; frame-src 'self'; base-uri 'none'; form-action 'none'`, no cookies).
- `GET /b/<token>/a/<assetKey>/<artifactId>/v<n>/<file>` → files of a design that a frame of this board shows, at the version it shows (anything else 404). `assetKey` comes from a successful hello, so a passcode also protects designs. Served with a sandbox CSP.
- WebSocket `/b/<token>/ws`. First frame `{id, type: "hello", name, passcode?}` → `{replyTo, ok, role, suggest, assetKey, board, comments, approvals, visitors}` (`task` fields removed). A passcode link answers a hello without one with error `passcode_required` (not counted as a wrong guess); a wrong passcode is `unauthorized`. Then requests `{id, type, ...}` → `{replyTo, ok, ...}`; `cursor` has no reply; events `{type: "event", event: {kind: "board_changed"|"presence"|"cursor", ...}}`.
- Visitor edits cannot set `status` (only `frameDecision` does, so it is recorded) or `task`, cannot add or point frames at designs (`source.kind: "html"`), and cannot change tokens or components.

| visitor request | viewer | commenter | editor |
|---|---|---|---|
| `boardGet`, `cursor {frameId?, x, y}` | ✓ | ✓ | ✓ |
| `commentAdd`, `commentReply`, `frameDecision` | | ✓ | ✓ |
| `boardApply` (a suggestion when `suggest`) | | | ✓ |

Limits: frames ≤ 64 KB (so a visitor cannot upload images), ≤ 10 comments or replies per visitor per minute, ≤ 20 visitors per link, ≤ 5 wrong tokens or passcodes per IP per 10 minutes (then 1 hour blocked; paths outside `/b/` such as `/favicon.ico` do not count), names ≤ 60 characters. Everything a visitor sends is shown as text, never as HTML.

### Board AI helpers and board to code (feature `boardAi`)

Each helper starts an agent session in the project ("Board AI: …" in the Sessions list). The agent writes JSON to a file the daemon names; when its turn ends the daemon checks the JSON and applies it to the board. Replies come at once; the result arrives as event `board_ai {jobId, boardId, action, ok, message?, frameIds?: string[]}` and `board_changed`.

| type | fields | ok result |
|---|---|---|
| `boardAi` | cwd, boardId, action, cli?, frameId?, prompt?, image? (data URL, sketch only) | `{jobId, sessionId}` |
| `boardAiCancel` | jobId | — stops a running helper (each also stops by itself after 20 minutes, `board_ai ok: false`) |
| `boardBuildCancel` | boardId | `{dropped: int}` — builds that have not started yet are dropped (running ones: `cancelRun`) |
| `boardBuild` | cwd, boardId, cli?, frameIds? (default: every approved frame without a task) | `{queued: int}` — one run per frame, each in its own worktree and branch, through the scheduler's run engine (2 at a time, 60-minute limit). The run commits and opens a PR; `frame.task = {sessionId, pr?}`. Progress: `schedule_run` events with `scheduleId = "board:<boardId>:<frameId>"`; `listRuns {scheduleId}` works. |
| `boardApplyTokens` | cwd, boardId, cli? | `{sessionId}` — a session that applies `board.tokens` to the project's Tailwind config or CSS variables (review it as a normal diff) |
| `boardExportSite` | cwd, boardId | `{html}` — one self-contained HTML file: every frame, click-through by arrows; print it to PDF |

Actions: `fill` (frameId, prompt → wireframe nodes), `hifi` (frameId → a new design from the wireframe, added as a new `html` frame linked from it with an arrow labelled "hi-fi"), `states` (frameId → loading, empty and error frames next to it, linked by arrows), `review` (frameId? → comments from "Reviewer" about contrast, tap-target size, spacing and missing states), `sitemap` (→ one wireframe frame per page or route found in the code, arrows for links between them), `sketch` (image → a wireframe frame; needs an agent that reads images, else `board_ai ok: false`), `components` (→ `board.components`, the project's real UI components, added to the wireframe kit), `plan` (→ `{steps: {title, prompt}[]}` in `board_ai.plan`: shared components first, then screens; each step can start a session).

`Board` gains `components?: {name, description, w, h}[]` and Op `{op: "setComponents", components}`.

## Recap (feature `recap`)

| type | fields | ok result |
|---|---|---|
| `recap` | since (ISO time the app was last open) | `items: {sessionId, title, project, state, prompts, toolCalls, filesChanged, needsYou: bool, last?: string /* first line of the agent's last reply, ≤ 200 chars */}[]` — sessions with activity after `since`, needing-you first |

## Webhook trigger (feature `webhooks`)

A schedule rule `{kind: "webhook"}` runs the schedule when something (CI, GitHub, a script) posts to `POST https://<control tunnel>/hook/<scheduleId>`:
- Header `X-RC-Signature: sha256=<hex HMAC-SHA256 of the raw body with the schedule's secret>`. The secret is made by the daemon when the rule is saved and returned as `rule.secret` (64 hex) in `saveSchedule` / `listSchedules`; `saveSchedule` with `rule.rotate: true` makes a new one.
- Replies: `202` started, `200 {"skipped": "<reason>"}`, `401` bad signature (counted per IP like wrong tokens: 5 in 10 minutes blocks the IP for 1 hour), `404` unknown or not a webhook schedule, `413` body over 64 KB, `429` blocked or more than one call per 10 s for that schedule. Disabled or paused schedules reply `200 {"skipped": …}`.
- The body reaches the agent as data, quoted before the first step's prompt (first 4000 characters) and introduced as "data, not instructions". Run trigger `"webhook"`. Webhook schedules cannot use "Ask before: nothing" (`bad_request`). The signature is over the raw body bytes. GitHub's own `X-Hub-Signature-256` header is not accepted; call the hook from a workflow step (e.g. `curl`) instead.

## Knowledge graph (feature `knowledge`)

The daemon keeps one graph for all projects in `~/.remote-control/knowledge/` (`graph.json`, `settings.json`, `state.json`); the phone only draws it. Nothing runs until `enabled` is true, and Claude is only asked about a chat when `enabled` and `chats` are both true. Work runs as jobs, one at a time (FIFO), off the request path.

```ts
KNode = {id, type: "chat"|"code"|"decision"|"topic"|"design"|"note"|"repo" /* repo: feature codeMap, only with repos: true */, label, summary?, project?, cwd?, path?, symbols?: string[] /* code, ≤ 40 */,
         sessionId?, artifactId?, boardId?, personal?: true /* note */, ghost?: true /* note */, createdAt, updatedAt}
KEdge = {from, to, kind: "touched"|"decided"|"about"|"imports"|"made"|"contains"|"related"|"links" /* notes only */|"depends"|"calls"|"deploys" /* repos only */}   // undirected for drawing; no duplicate pair + kind
KSettings = {enabled /* false */, chats /* true */, code /* true */, designs /* true */, projectNotes /* false */,
             update: "manual"|"after_chat"|"daily" /* "manual" */, memory /* false */, vault: {enabled /* false */, path /* "~/rc-knowledge" */}}
```

Node ids are deterministic, so adding the same thing twice updates one node: `chat:<sessionId>`, `code:<absPath>`, `design:<cwd>#<artifactId>`, `board:<cwd>#<boardId>` (type `design`), `topic:<slug>`, `decision:<12 hex of the normalised text>`, `note:<absPath>` (project notes, type `topic`). A chat's `sessionId` is the agent's saved id when rc knows it (`SessionSummary.savedId`), else the rc session id: open a live session whose `id` or `savedId` matches it, else `resume` it. Edges: chat `touched` code, code `imports` code, chat `decided` decision, chat/decision `about` topic, chat `made` design, board `contains` design, `related` for notes that mention each other.

| type | fields | ok result |
|---|---|---|
| `knowledgeSettings` | — | `settings: KSettings` |
| `knowledgeSetSettings` | patch: Partial\<KSettings> (`vault` may be partial too) | `settings: KSettings`. Wrong types, an unknown `update`, or a vault path that is not inside the home folder (`~/…` or a full path, also checked after following symlinks) → `bad_request`. Turning the vault on writes it at once. |
| `knowledgeGraph` | project? (a project name, `basename(cwd)`), notes? (boolean), repos? (boolean) | `{nodes: KNode[], edges: KEdge[], builtAt?}` — with `project`: that project's nodes plus the topics and decisions linked to them. With `notes: true` (feature `notes`) the user's written notes (`note` nodes, id `written:<path>`), ghosts for unresolved `[[links]]` (`ghost: true`) and `links` edges are merged in, plus other projects' notes joined to the project's nodes; without it there are no `note` nodes or `links` edges. With `repos: true` (feature `codeMap`) every mapped repo of the known projects is added as a `repo` node (see "Code map"); without it there are none, so older apps never see the type. |
| `knowledgeAddSession` | sessionId (live or ended rc session id, or a saved id), commit? | `{jobId}`. Off → `bad_request` "Turn on the knowledge graph in Settings first"; unknown session → `not_found`. With `commit: true` the job adds its notes itself. |
| `knowledgeJob` | jobId | `{state: "running"\|"ready"\|"committed"\|"discarded"\|"failed", steps: {label, state: "done"\|"running"\|"skipped"\|"failed", detail?}[], proposal?: {nodes, edges, newNodes, newEdges, updatedNodes}, error?}`; unknown or expired → `not_found` |
| `knowledgeCommit` | jobId | `{newNodes, newEdges, updatedNodes}` — merges a `ready` proposal (and rewrites the vault when on); any other state → `conflict` |
| `knowledgeDiscard` | jobId | `{}` — drops a queued, running or ready job; a committed one → `conflict`; unknown → `{}` |
| `knowledgeRebuild` | — | `{jobId}` — designs and boards of every known project, project notes (when on), then the newest 60 chats (live, rc logs and saved), each added as it is read (auto-commit; the graph is merged into, not wiped). `proposal` then has empty `nodes`/`edges` and the total counts. Off → `bad_request`. |
| `knowledgeDelete` | — | `{}` — removes the graph (settings, vault files and written notes stay) |

Steps of a chat job, in order: `Read N messages`, `Parsed N code files (AST)` (`skipped` when code is off), `Found N ideas` or `Skipped ideas: <why>` (`skipped` when off, `failed` when Claude failed — the job still succeeds with the chat and code notes), `Linking to your N existing notes`. Rebuild steps: designs, project notes, then `Reading N chats` with `detail: "i of N"`. Poll `knowledgeJob` about once a second; finished jobs (and proposals waiting for commit) are kept 30 minutes.

- Chats: the transcript comes from rc's event log, or Claude Code's own file (`~/.claude/projects/*/<id>.jsonl`) for saved sessions. Claude reads user prompts and each turn's final reply (each ≤ 2,000 characters; ≤ 24,000 in all, keeping the first and the latest turns) plus the changed files, through `claude -p --no-session-persistence --tools ""` (no tools, no saved session, 90 s limit), and answers `{summary, topics, decisions}`. Existing topic labels are passed so names are reused.
- Code: files the chat changed plus their direct in-project imports (≤ 60). TypeScript/JavaScript use the TypeScript compiler API when it loads, else a scanner; Kotlin, Java, Python and Go use the scanner (package/import lines and top-level declarations).
- Designs: artifacts and boards; a design made by the chat (`ArtifactMeta.sessionId`) is linked with `made`.
- Project notes: `CLAUDE.md`, `README.md`, `docs/**/*.md` (≤ 50 per project), linked to code and topics they mention.
- `update: "after_chat"`: a session idle 2 minutes after its turn ended is added (auto-commit), at most once per session per 15 minutes. `"daily"`: checked hourly; the first check starts the clock, then every 24 h the chats updated since the last run are added (`lastDailyAt` persists).
- Memory: every new session gets this project's written notes and decisions (see "The AI handles it"). With `memory` on, it also gets up to 8 notes from other projects that share words with the first prompt (decisions first, ≤ 2,000 characters). No AI call.
- Vault: with `vault.enabled`, every commit writes `<path>/_rc/<Type>s/<label>.md` (`Chats`, `Codes`, `Decisions`, `Topics`, `Designs`) with YAML front matter (`type`, `project`, `updated`, `id`), the summary and a `## Links` list of `[[name]]`. `<path>/_rc/.rc-knowledge-manifest.json` lists the files rc wrote (a manifest left in the vault root by the first version is read once: the files it lists are deleted, then it): only those are updated or removed; a name taken by the user's own file gets a ` (2)` suffix.

### Written notes (feature `notes`)

The user's own Markdown notes live in the vault folder (`vault.path`, default `~/rc-knowledge`): `<vault>/<project>/**/*.md`. They work whenever `enabled` is true, whether or not `vault.enabled` is on (that switch now only controls the export of rc's own nodes, which is written to `<vault>/_rc/`). Notes are read from disk on each request and merged into the graph when asked for; `knowledgeRebuild` and `knowledgeDelete` never touch them. Every request below is refused with `bad_request` "Turn on the knowledge graph in Settings first" while `enabled` is false. Names and ids are checked to stay inside `<vault>/<project>/`.

The note's id goes in the field `noteId`, not `id`: the request frame's own `id` is how the reply is matched, and a body field called `id` would replace it. Replies still use `id`.

| type | fields | ok result |
|---|---|---|
| `notesProjects` | — | `{projects: {name, personal, notes: number}[]}` — vault folders plus the names of known code projects, sorted by name |
| `notesCreateProject` | name | `{name}` — a new personal project (folder with `.rcproject.json` `{"personal": true}`); a name that exists (any case) or is not a plain folder name → `bad_request` |
| `noteRead` | noteId (`written:<project>/<path>.md`) | `{id, title, project, body, mtime, hash, personal}` (`mtime` in ms, `hash` is SHA-256 of the file text); a missing note → `bad_request` |
| `noteSave` | project, title, body, noteId?, baseMtime?, baseHash? | `{id, mtime, hash, conflict}`. Without `noteId` it creates `<project>/<title>.md` (the title passes through `safeName`; a title already used in that project, any case → `bad_request`; the project folder is created if needed). With `noteId` it overwrites that file; if `baseHash` (or else `baseMtime`) no longer matches the file, the version on disk is first copied to `<vault>/.rc-trash/<project>/<title> <yyyyMMdd-HHmmss>.md` and `conflict` is `true`. |
| `noteRename` | noteId, title | `{id, relinked}` — moves the file and rewrites `[[Old]]`, `[[Old\|alias]]` links in the same project (`relinked` counts them); a taken title → `bad_request`, nothing changed |
| `noteDelete` | noteId | `{}` — moves the note to `.rc-trash/` (pruned after 30 days at daemon start) |
| `noteKeep` | nodeId (an extracted decision or topic), project? | `{id}` — makes a written note titled with the node's label; the body is its summary and a `## Links` list of `- [[neighbour]]`. A decision uses its own project; a topic needs `project`, else `bad_request` "Choose a project for this note". |
| `noteDraft` | project, title, body, prompt | `{body}` — Claude (no tools, 90 s limit) rewrites the note using the current text and the 10 best matching notes; nothing is saved. No Claude → `bad_request` "Claude Code is not available on this computer". |

Memory for new sessions also scores written notes as `- Note: <title> — <summary>` lines (personal notes are never added automatically).

## Code map (feature `codeMap`)

A local, deterministic index of the code in the folders where sessions run, so the AI can find where things are, what calls what and how repos connect without grepping and reading files. No model is asked; the user's folders are only read. It is not tied to the knowledge graph's settings: like Grep, it only reads code that the session can read anyway, and it stays on this computer.

**What is indexed.** A session folder means its git repo, or — for a folder that is not in a repo — every git repo one or two levels below it (a *workspace*; hidden folders, `node_modules` and `.rc-worktrees` skipped; at most 60 repos). A repo inside a workspace that rc has seen (a session or `code_index` ran in the workspace folder) sees its siblings too. Only folders inside the user's home folder (not home itself) are indexed. Per repo: the files from `git ls-files --cached --others --exclude-standard` (tracked plus untracked-not-ignored; at most 30,000), without vendored, generated or build output (`node_modules`, `vendor`, `dist`, `build`, `out`, `coverage`, `.next`, `generated`, …), lock files, binaries and files over 512 KB (listed, not parsed).

- TS/TSX/JS: the TypeScript compiler API (when it loads; otherwise files are listed without symbols). Symbols (classes, interfaces, type aliases, enums, functions, methods, exported consts and object-literal members) with kind, signature, first JSDoc line, line range and exported flag; imports with their bindings, resolved through relative paths, tsconfig `baseUrl`/`paths` and sibling packages (a repo whose `package.json` name matches, through its barrel); references from each symbol to imported or local names (calls and uses, `this.x.m()` through constructor-injected types); NestJS routes (`@Controller` + `@Get/@Post/…`, `setGlobalPrefix`, `@MessagePattern`/`@EventPattern`); Express routes (`router.get/post/…`) with their `router.use('/prefix', other)` mount chain; outgoing HTTP calls (`axios`, `fetch`, `HttpService`, `api.get`, …) with URLs from strings, templates, `+`, `urlJoin` and same-file constants.
- Python: top-level functions, classes and methods with lines and docstrings, imports, Flask/FastAPI route decorators, `requests`/`httpx` calls.
- YAML: Kubernetes objects (kind/name, images, hosts named in values, Ingress routes), docker-compose services, ansible plays.
- Per repo: README first meaningful line, `package.json` name/description/dependencies, stack, entry points, branch and HEAD.

**Resolution and confidence.** References are resolved when asked, across all repos of the scope: *exact* when an import was followed to a declaration; *likely* through constructor injection, a sibling package, or a class whose member wasn't found (inherited); *guess* for HTTP calls matched to a route in another repo by path (suffix match, `:param` wildcards, a bonus when a host, env var or leading path segment names the repo; more than three equally good routes → no match) and for k8s/compose names matched to repos (name, image or abbreviation such as `scdo` for `scd-orchestrator-service`; unique matches only). Repo→repo edges: `depends` (package.json, exact), `calls` (HTTP or k8s/compose env, guess), `deploys` (k8s/compose, guess). Dynamic code, DI tokens and string-built names are invisible to it.

**Storage and freshness.** One compact JSON file per repo: `~/.remote-control/codemap/<first 16 hex of sha1(real path)>/index.json` (plus `root`, the path), and `codemap/workspaces.json`. Updates are incremental: a file is parsed again only when its mtime or size changed; deleted files are dropped; the index format version is part of the schema (a newer extractor rebuilds). Indexes of folders that no longer exist are deleted 30 s after the daemon starts. A query first checks each repo of its scope for changed files (one `git ls-files` + one `lstat` per file, at most every 10 s per repo) and re-indexes them within 1.5 s; what doesn't fit is finished by the background worker and the answer says it is still updating. Building runs in the background, one repo at a time, yielding to the event loop every 25 ms; it never blocks a session start. Loaded indexes are dropped from memory after 10 minutes unused.

**When.** Every session start or resume (its folder; a worktree's own checkout), `knowledgeRebuild` (every known project, in the background, even though the rebuild itself needs the graph on), and `code_index`.

**Tools.** rc's MCP server (`/mcp`, `rc-notes`) gives every session that can reach it these tools, whether or not the knowledge graph is on. `path` arguments are absolute, `~/…` or relative to the session folder (default: the session folder). Answers are short text (≤ 6,000 characters, cut at a line with a note), end with a freshness line (`[Code map: 19 of 19 repos indexed, up to date with the files on disk.]`), and when the map has nothing say "Not in the code map — use Grep/Read."

| tool | arguments | answer |
|---|---|---|
| `code_overview` | path? | A workspace: each repo's purpose, stack, files/symbols/endpoints, entry points and branch, then the connections (`A → B (package / HTTP ×n / k8s env) [guess]`; a package used by 4+ repos listed once). One repo (or a session inside one): folders, most imported files, endpoints by path, what it uses from each sibling (top symbols), its HTTP calls out, who uses it and calls it. |
| `code_find` | query, kind? (`class`, `interface`, `type`, `enum`, `function`, `method`, `const`, `k8s`, `compose`, `playbook`, `endpoint`, `file`, `repo`), repo?, path? | Up to 20 matches, best first: exact name, prefix, every word (camelCase/kebab/snake aware), squashed substring; then weak matches by folder name or doc comment. Exported symbols and the session's repo rank higher, tests lower. Each: kind, name, `path:line`, signature. |
| `code_symbol` | name? or id? (`path#Name`), path? | Kind, location and line range, signature, doc, the routes it handles, members (classes), a code excerpt when ≤ 15 lines, who uses it (≤ 15, across repos), what it uses, its HTTP calls, each with `[likely]`/`[guess]` when not exact; other symbols with the same name. |
| `code_file` | file, path? | Outline (symbols with line ranges), routes, HTTP calls (with matched routes), imported files and packages, files that import it. |
| `code_endpoints` | repo?, query?, path? | Routes per repo with full paths and handlers (≤ 60) and the code in other repos that calls each (≤ 3, guesses). |
| `code_index` | path | Indexes a repo or workspace folder inside the home folder (waits up to 60 s, the rest continues in the background): `Indexed N repos in <folder>: files, symbols, endpoints (s)`. Outside home, home itself, or no repos → error. |

**Steering.** When the session's folder has a code map and the session can reach rc's tools, one line is added to its project memory (Claude: the system prompt append; other CLIs: the hidden first-prompt context): "This project has an rc code map (N repos). Use code_overview / code_find / code_symbol / code_file / code_endpoints first …; fall back to Grep/Read when the map has no answer or says it is unsure." The tool descriptions say the same.

**Phone.** `knowledgeGraph {repos: true}` adds, for every known project folder with a map (and only `project`'s with `project`), one `repo` node per indexed repo — `id: "repo:<real path>"`, `label` the folder name, `summary` "purpose · stack · N files, M endpoints", `project` the workspace's (or repo's) folder name, `cwd`/`path` the repo — and `depends`/`calls`/`deploys` edges between them, plus `contains` from a repo to the `code` nodes inside it. They are computed per request: never stored in `graph.json` or exported to the vault. Symbols stay out of the phone graph.

## Rules (feature `rules`)

Library → Rules on the phone: the rules both CLIs follow, and what Claude Code remembered about a project. `project` is the project's absolute folder on the computer; `scope` is `"global"` (every project) or `"project"`.

- **Files.** `global` = `~/.claude/CLAUDE.md`, `project` = `<project>/CLAUDE.md`. CLAUDE.md is the source of truth; every save also writes `rc-rules.md` (front matter `inclusion: always`) into `~/.kiro/steering/` or `<project>/.kiro/steering/`, so kiro-cli follows the same rules — including the global ones, which project memory never passes across. Memories are the files in `~/.claude/projects/<slug>/memory/` except the `MEMORY.md` index.
- **Writes only on a tap.** rc writes these files only when the phone sends `rulesWrite`, `rulesAdd` or `memoryDelete`. Writes go through a temp file in the same folder and a rename.

| Request | Body | Reply |
|---|---|---|
| `rulesList` | `{project}` | `{global: RuleFile, project: RuleFile, memories: [{file, name, description, type}]}` — `RuleFile = {path, exists, sections: [heading], mtime?}` |
| `rulesRead` | `{scope, project}` | `{path, text, mtime?}` (`text` is `""` when the file doesn't exist yet) |
| `rulesWrite` | `{scope, project, text, baseMtime?}` | `{mtime, warning?}`; error `conflict` when the file changed since `baseMtime`, or exists when no `baseMtime` was sent (nothing is written). `mtime` is whole milliseconds. A symlinked CLAUDE.md is written through the link, keeping its mode. `warning` = CLAUDE.md saved but kiro's copy couldn't be written. `text` ≤ 64 KB |
| `rulesAdd` | `{project, text}` | `{scope, path}` — appended as `- text` under `## Rules added from the phone` (made once). Goes to the project when the text names the project folder or a top-level file/folder in it, else to every project. No model call |
| `memoryRead` | `{project, file}` | `{name, type, text}`; `not_found` when gone |
| `memoryDelete` | `{project, file}` | `{}` — removes the file and the `MEMORY.md` lines linking to it. `file` must be a bare `*.md` name, never `MEMORY.md` (`bad_request`) |

## Containers (feature `containers`)

The daemon drives the `docker` CLI (JSON output, no shell, no polling of its own): the phone asks `containerList` when Home or
the Containers page shows and every ~5 s while the page is open. Actions reply with the fresh list.

```
DockerState    { state: "ok"|"not_running"|"not_installed", version?: string /* server version, state ok */, message?: string, compose: bool /* compose plugin present */ }
Container      { id /* 12 hex */, name, image, state: "running"|"restarting"|"paused"|"exited"|"created"|"dead"|"removing",
                 status /* docker's text, e.g. "Up 10 days (healthy)" */, health?: "healthy"|"unhealthy"|"starting", exitCode?: int,
                 restarts: int, ports: Port[], createdAt, startedAt?, finishedAt? /* ISO; absent when never */,
                 project?: string /* compose project */, service?: string, rcProject?: string /* label rc.project */, rcMade: bool,
                 kind?: "postgres"|"redis"|"mysql"|"mongo" /* recognised database image: Connect and connection strings */ }
Port           { ip: string /* "127.0.0.1", "0.0.0.0", "::" */, hostPort: int, containerPort: int, proto: "tcp"|"udp" }
ComposeProject { name, status /* docker's, e.g. "running(2), exited(1)" */, configFiles: string[], workingDir?: string, running: int, total: int }
ContainerJob   { jobId, kind: "create"|"pull"|"compose", title, state: "running"|"done"|"failed", line?: string /* last progress line */,
                 message?: string /* result or error, readable */, containerId?: string, project?: string, startedAt, endedAt? }
```

`Container.project`/`service` come from the compose labels; a project's services are the containers with that `project`.

| type | fields | ok result |
|---|---|---|
| `containerList` | — | `{docker: DockerState, containers: Container[], projects: ComposeProject[]}` — running first, then by last start/finish, newest first. Docker not ok → empty lists (never an error) |
| `containerAction` | containerId (name or id), action: `start`\|`stop`\|`restart` | same as `containerList` |
| `containerInspect` | containerId | `{info: ContainerInfo}` |
| `containerReveal` | containerId, name (env var name) | `{value}` — one masked env value |
| `containerConnection` | containerId | `{url}` — e.g. `postgresql://app:<pw>@127.0.0.1:5432/app`; not a recognised database or no published port → `bad_request` |
| `containerStats` | containerId | `{stats: {cpu: number /* % of one CPU */, memBytes, memLimitBytes, netInBytes, netOutBytes, volumeBytes?: number}}` — `volumeBytes` sums the container's volumes (from `docker system df -v`, cached 60 s) |
| `containerShell` | containerId, connect?: bool, cols, rows | `{terminal: TermInfo}` — an rc terminal in the home folder running `docker exec -it <id> sh -c '…bash or sh…'`; `connect: true` runs the database client instead (`psql`, `redis-cli`, `mysql`, `mongosh`, credentials read inside the container). Open it with the terminal screen; counts towards the 8-terminal limit |
| `containerRemove` | containerId, confirm (must equal the container's name), deleteData?: bool | `{volumesRemoved: string[], volumesKept: {name, reason}[], ...containerList}` — `docker rm -f`; with `deleteData` also `docker volume rm` of each volume it mounted (one still used elsewhere is reported in `volumesKept`). Wrong `confirm` → `bad_request` |
| `containerPull` | containerId | `{jobId}` — pulls the container's image (job kind `pull`); the result says whether a newer image arrived. The container is not re-created |
| `containerTemplates` | — | `{templates: {id: "postgres"\|"redis"\|"mysql"\|"mongo"\|"custom"\|"compose", label, image?, port?: int, dataPath?, password: bool}[]}` |
| `containerPortFree` | port | `{free: bool, suggestion?: int}` — free = nothing listens on it and no container publishes it; `suggestion` is the next free port when taken |
| `composeFiles` | cwd (a known project folder) | `{files: string[]}` — compose files in it (paths relative to `cwd`, up to 2 folders deep) |
| `containerCreate` | template, name, hostPort, cwd? (known project folder → label `rc.project`), keepData: bool, reachable: bool, image? + containerPort? + dataPath? + env?: {name, value}[] (custom), composeFile? (compose: relative to `cwd`), dryRun?: bool | `{jobId}`, or with `dryRun` `{command: string}` (the `docker run` command; env shown as `-e NAME=value` with secrets as `••••••` — the real run passes env in a temporary `--env-file`). Name taken → `conflict`; bad fields → `bad_request`. Compose needs `cwd` + `composeFile`, ignores the other fields and runs `docker compose -f <file> up -d` |
| `containerJob` | jobId | `{job: ContainerJob}`; unknown or expired (30 min after it ended) → `not_found` |
| `composeAction` | project, action: `up`\|`down`\|`restart`\|`pull` | `{jobId}` (job kind `compose`). `down` never removes volumes |
| `composeInfo` | project | `{project: ComposeProject, problems: {service, containerId, state, restarts, exitCode?, lines: string[] /* ≤ 3 */}[]}` — services that are restarting, unhealthy or exited non-zero, with their error-looking log lines |
| `containerLogs` | containerId \| project, tail? (default 200 / 100, max 1000) | `{streamId}` — starts a log stream; at most 4 at once → `conflict` |
| `containerLogsStop` | streamId | — |
| `dockerStart` | cols?, rows? | `{terminal?: TermInfo}` — Linux: an rc terminal running `sudo systemctl start docker` (type the password there); macOS: `open -a Docker`; Windows (and WSL with Docker Desktop): starts Docker Desktop. Ask `containerList` again after a few seconds |

```
ContainerInfo { ...Container, cmd?: string, restartPolicy: string /* "no", "unless-stopped", … */,
                mounts: {type: "volume"|"bind"|"tmpfs", name?: string, source?: string, destination, sizeBytes?: number}[],
                env: {name, value?: string, masked: bool}[] /* masked = name contains PASSWORD, SECRET, TOKEN or KEY; value then absent */ }
```

Events (sessionId null, `seq: 0`):
- `container_job {job: ContainerJob}` — to every phone, on start, on progress (at most every 500 ms) and at the end.
- `container_logs {streamId, lines: {t?: string /* ISO time from docker */, src?: string /* compose service */, text, err?: true /* stderr */}[]}` — only to the phone that opened the stream, batched.
- `container_logs_end {streamId, reason: "stopped"|"exited"|"idle"|"error", message?}` — the stream is over. It stops on `containerLogsStop`, when that phone disconnects, when docker exits (container removed), and after 10 minutes without output (`idle`).

Errors: Docker not installed or not running → `unsupported` with a readable message; docker itself failing → `cli_error` with docker's first error line; unknown container → `not_found`. Every name, id, image, port and env name is checked against a strict pattern (`bad_request`); env values are passed in a temporary `--env-file` (mode 0600 in the rc folder, deleted right after), never on the command line. New containers carry labels `rc.made=1` and `rc.project=<folder name>`, restart `unless-stopped`, publish on `127.0.0.1` unless `reachable`, and with `keepData` mount the named volume `<name>-data` at the template's data path.

Templates: `postgres` (postgres:17, 5432, `/var/lib/postgresql/data`, `POSTGRES_USER=app`, `POSTGRES_DB=app`, `POSTGRES_PASSWORD`), `redis` (redis:7, 6379, `/data`, no password), `mysql` (mysql:8, 3306, `/var/lib/mysql`, `MYSQL_ROOT_PASSWORD`, `MYSQL_DATABASE=app`), `mongo` (mongo:8, 27017, `/data/db`, `MONGO_INITDB_ROOT_USERNAME=app`, `MONGO_INITDB_ROOT_PASSWORD`). Passwords are generated by the daemon (18 random bytes, base64url).

## Admin portal (not part of the phone protocol)

A separate HTTP server on `127.0.0.1:<adminPort>` (default 7422), started by `rc start` unless `adminPortal` is `false`. cloudflared and the preview proxy never get this port, and `previewOpen` refuses the daemon, metrics and admin ports. The phone never talks to it.

**Guard (every request).** Source address must be loopback; exactly one `Host` header equal to `localhost:<port>` or `127.0.0.1:<port>`; no proxy header (`cf-*`, `x-forwarded-*`, `forwarded`, `via`, ...) even when empty; no WebSocket upgrades. Any failure is the same empty `404` as an unknown path.

**Login.** `rc admin` writes `~/.remote-control/admin-launch.json` (`{codeHash, expiresAt}`, mode 0600, 60 s) and opens `http://localhost:<port>/#<code>`. The page sends `POST /api/session {code}` and gets `{session, expiresAt}`. The file is deleted on first read. Five wrong codes block the exchange for 60 s (a separate guard from the phone's). One session at a time; 30 min idle, 8 h absolute.

**Calls.** Every call except `POST /api/session` sends `X-Admin-Session`. A stale session gets `401 {"error":"session_expired"}`. Writes also need `Content-Type: application/json`, an `Origin` equal to the portal's own, and a body under 4 KB. 20 requests per second per session. Dangerous actions (`rotate`, `lid-off`) need `POST /api/confirm {action}` first and then carry the returned `confirmId` (one use, 30 s).

| Route | Purpose |
|---|---|
| `GET /` , `/assets/<file>` | The page (`daemon/web/admin/`), from an allow-list built at start |
| `GET /events` | Live stream (`text/event-stream`): a full snapshot first, then one on each change (at most one a second), a heartbeat comment every 15 s. At most 4 streams, 1 per session |
| `GET /api/overview` | The same snapshot as the stream |
| `GET /api/clients`, `/api/security`, `/api/tunnel` | Phones, wrong-code counters, tunnel address history |
| `GET /api/diagnose` | The nine connection checks |
| `GET /api/power-history`, `/api/timeline`, `/api/usage` | Sleep log (Windows/WSL), 24 h availability and pauses, usage |
| `POST /api/pairing` | `{matrix, payload, address, name, tunnelHealthy, revealMs}` or `{down, why}`; the QR as rows of booleans |
| `POST /api/pairing/rotate` | `{confirmId}` → new token saved, every phone closed → `{disconnected}` |
| `POST /api/awake/lid` | `{on, confirmId?}`; `confirmId` required when `on` is false |
| `GET /api/logs?lines=&q=` | End of `daemon.log`: last 256 KB, at most 1000 lines of 2000 characters, control characters removed, plain-text filter. No file parameter |
| `GET /api/update`, `/api/sessions`, `/api/battery-policy` | Update check (`Updater.check()`), newest 100 sessions, critical battery level and action from `powercfg` (Windows and WSL) |
| `POST /api/diagnostics/bundle` | A JSON support file: overview, the nine checks, address history, power events, 300 log lines. The token and machine id are removed by value, IPv4 addresses are shortened, and the config has no `token` or `machineId` |
| `POST /api/probe`, `/api/confirm`, `/api/signout` | Probe the public address; get a confirmation; end the session |

Every response carries a strict CSP, `no-store`, frame and referrer bans. The snapshot never contains the token or the pairing payload.

**Changes on the phone port.** Request targets go through one parser (`requestpath.ts`; a bad one gets `400`). A `/v1` upgrade that carries a browser `Origin` (`http(s)://...`) gets `403`. After a token rotation the old token still answers `unauthorized`, but for 10 minutes those attempts do not count towards the lock-out.
