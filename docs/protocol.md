# Phone ↔ daemon protocol (v1)

One WebSocket per phone: `ws://<tailscale-ip>:<port>/v1`. Every frame is one UTF-8 JSON object. Both plans (daemon, Android) implement exactly this file; change it here first.

## Envelope

- Client → daemon request: `{"id": <int>, "type": "<name>", ...fields}`
- Daemon → client reply: `{"replyTo": <int>, "ok": true, ...result}` or `{"replyTo": <int>, "ok": false, "error": {"code": "<code>", "message": "<text>"}}`
- Daemon → client event: `{"type": "event", "sessionId": "<id>"|null, "seq": <int>, "event": {...}}` — `seq` increases by 1 per session, starting at 1. Machine-level events use `sessionId: null` and are not sequenced (`seq: 0`).

Error codes: `unauthorized`, `bad_request`, `not_found`, `conflict`, `unsupported`, `cli_error`, `internal`. Error objects may carry extra fields, e.g. `paths: string[]` on `discard` conflicts.

State notes: a turn that ends with ACP stopReason `end_turn` moves the session to `done`; other stop reasons (e.g. `cancelled`) move it to `idle`. Both accept new prompts. `turn_end` is always sent after that turn's `changes` event.

## Handshake

First frame must be `{"id":1,"type":"hello","token":"<hex>","protocol":1,"lastSeq":{"<sessionId>":<int>,...}}`.
Wrong token → reply `unauthorized` then close with code 4401. Reply `ok` carries `machine` (see below) and `sessions: SessionSummary[]`. The daemon then sends every event with `seq > lastSeq[sessionId]` for each live or ended session in its log (all events if the session is absent from `lastSeq`).

## Types

```
Machine        { id, name, clis: CliInfo[], awake: { holding: bool, lidSleepDisabled: bool } }
CliInfo        { id: "kiro" | "claude", name: "kiro-cli" | "Claude Code", installed: bool, version?: string, loggedIn?: bool }
SessionState   "starting" | "working" | "needs_you" | "idle" | "done" | "error" | "ended"
AskBefore      "everything" | "risky" | "nothing"
SessionSummary { id, title, cwd, project, branch?: string, cli, model?: string, agent?: string,
                 askBefore, state, createdAt, updatedAt, lastSeq, added: int, removed: int, filesChanged: int,
                 pendingPermission?: PermissionRequest }
PermissionRequest { requestId, toolCallId, title, kind: string, detail?: string,  // command or path
                    options: { optionId, name, kind: "allow_once"|"allow_always"|"reject_once"|"reject_always" }[] }
ChangeFile     { path, status: "M"|"A"|"D"|"R"|"?", added: int, removed: int, fromSession: bool, hadPriorChanges: bool }
SavedSession   { id, cwd, title, updatedAt }
UsageDay       { date: "YYYY-MM-DD", credits?: number, costUsd?: number, tokens?: int, prompts: int, toolCalls: int, filesChanged: int, activeMinutes: int }
```

## Requests

| type | fields | ok result |
|---|---|---|
| `hello` | token, protocol, lastSeq | machine, sessions |
| `listProjects` | — | `projects: {path, name, lastUsed?}[]` (recent cwd's + immediate subfolders of `~/` configured roots) |
| `listDirs` | path (absolute; empty = home) | `dirs: {name, path}[]` (folder browser for New session) |
| `listSessions` | — | `sessions: SessionSummary[]` |
| `listSaved` | — | `saved: SavedSession[]` (kiro history) |
| `newSession` | cwd, cli, model?, agent?, askBefore, prompt? | `session: SessionSummary` |
| `resume` | savedSessionId | `session` or error `unsupported` |
| `prompt` | sessionId, text | — (progress arrives as events) |
| `cancel` | sessionId | — |
| `endSession` | sessionId | — |
| `permission` | sessionId, requestId, optionId | — ; error `conflict` if already answered |
| `setModel` / `setAgent` | sessionId, value | — or `unsupported` |
| `agentInfo` | sessionId | `info: {modes?, configOptions?, models?} \| null` (what the CLI offers for the model/agent pickers) |
| `getChanges` | sessionId | `files: ChangeFile[], otherSessionInRepo: bool` |
| `getDiff` | sessionId, path | `diff: string` (unified, capped at 256 KB; `truncated: bool`) |
| `listFiles` | sessionId, path | `entries: {name, path, dir: bool, size?: int}[]` |
| `readFile` | sessionId, path | `text: string, truncated: bool` (capped 256 KB; binary → `binary: true`) |
| `commit` | sessionId, message | `commit: "<short sha>"` |
| `discard` | sessionId, paths, confirmPrior: bool | — ; error `conflict` listing paths with prior changes if `confirmPrior` is false and any has `hadPriorChanges` |
| `getUsage` | days (default 7) | `days: UsageDay[]` |

All `path` fields in file/diff requests are relative to the session cwd; anything resolving outside it (`..`, absolute, symlink escape) → `bad_request`.

## Events (`event.kind`)

| kind | payload |
|---|---|
| `state` | `state: SessionState, summary: SessionSummary` |
| `user` | `text` (echo of a prompt, so other views see it) |
| `acp` | `update`: the ACP `session/update` `update` object, verbatim (`agent_message_chunk`, `agent_thought_chunk`, `tool_call`, `tool_call_update`, `plan`, `available_commands_update`, `current_mode_update`, …) |
| `permission` | `request: PermissionRequest` |
| `permission_resolved` | `requestId, optionId, by: "phone"|"policy"|"cancel"` |
| `turn_end` | `stopReason` (ACP stop reason) |
| `changes` | `files: ChangeFile[]` (sent after any edit-kind tool call completes) |
| `error` | `message` |
| `machine` (sessionId null) | `machine: Machine` |
