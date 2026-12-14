# The AI handles it: memory, context and usage limits — design (as built)

Date: 2026-12-15 · Size: medium (daemon + Android) · Branch `feat/ai-handles-it`

## Intent

The user's direction: *"We are complicating things with too many pages… Keep and drop are only up to AI, not for user
intervention; our AI should handle and drop context as per requirement."* So rc does three things by itself, with no new
screens and no new settings, and the phone shows one line in the chat (or a small ring) for each:

1. **Memory** — every new session starts knowing the project, whichever CLI runs it.
2. **Context** — rc keeps Claude's context from filling up; Kiro's own summaries are reported the same way.
3. **Usage limits** — when a CLI runs out of usage, the task continues on the other CLI, or waits for the reset.

This replaces the UI/settings parts of the three drafts of 2026-12-15 (memory hub, context inspector, usage failover);
their research facts were re-checked against the code and logs (below).

## Facts checked before building

| Fact | How it was checked |
|---|---|
| Claude's adapter (`claude-agent-acp` 0.114.0) accepts `systemPrompt: {mode: "append", content: [text]}` on `session/new` and `session/load` | `dist/client-system-prompt.js`, `dist/v1/acp-agent.js` (`startSession`, `createSessionWhileReplaying`); the real adapter's `initialize` answers `sessionCapabilities.systemPrompt: {mode: {override: {}}}` (run once, no session) |
| On a usage limit Claude rejects `session/prompt` with JSON-RPC data `{errorKind: "rate_limit", rateLimit: {status, resetsAt (epoch s), …}}` and message `Internal error: <Claude's text>` | `result-end.js` `turnErrorData`, `session-failure-extension.js`, ACP SDK `RequestError.internalError`; the SDK client keeps `data` on the rejection |
| A plain `rate_limit` is throttling; a usage limit has `status: "rejected"` and/or a text from `USAGE_LIMIT_ERROR_PREFIXES` | SDK `sdk.d.ts` (`SDKRateLimitInfo`, the prefix list) |
| Claude reports `usage_update {used, size}`; it compacts by itself when idle (seen: 43% → 3%, a "Compact conversation" tool call) and offers `/compact` | the user's session logs in `~/.remote-control/sessions` (read only) |
| Kiro reports `session_info_update._meta.kiro.contextUsage.usagePercentage` (and `summarizationThreshold: 80`) | the user's session logs |
| Kiro's limit text is "The monthly usage limit has been reached"; throttling is "Too many requests have been sent recently…" | strings in the kiro-cli 3.10.2 binary. **How it reaches an ACP client was never seen** |
| Agents send `available_commands_update` right after `session/new`, before rc attached the session, so it was sometimes dropped | fake-agent test that failed until fixed |

## What was built

### Memory (`daemon/src/memory.ts`, `Knowledge.memoryItems`, `SessionManager.setMemory`)

- On every `create()` (any caller: the phone, schedules, board flows, failover) rc builds the project memory, without a
  model call and read-only:
  - rc's own: the project's written notes (never personal projects) and the graph's decisions for the project, best
    match for the first prompt first, then newest. With the knowledge graph's existing `memory` setting on, also matching
    notes from other projects (the old behaviour).
  - the **other** CLI's memory for this project: for Kiro, `<project>/CLAUDE.md`, `<project>/.claude/CLAUDE.md` and
    `~/.claude/projects/<slug>/memory/*.md` (not the `MEMORY.md` index); for Claude, `<project>/.kiro/steering/*.md`
    except `inclusion: manual` / `fileMatch`. A CLI never gets its own files back (it loads them itself).
  - Budget 4,000 characters: rc's notes may use the first 2,000, then the other CLI's memory, then the rest goes back to
    notes. Items that don't fit are dropped whole. Files over 64 KB are skipped; at most 50 files per folder.
  - Worktree sessions use the main repo (same rule as boards: `boardHome`).
- Delivery: Claude (any agent advertising `sessionCapabilities.systemPrompt`) gets it as a system-prompt append on
  `session/new`; everything else keeps the hidden first-prompt context (now kept until the first prompt even when a
  session starts without one, e.g. scheduled runs).
- A `memory` event (`count`, `items: {title, from}`) right after the session's first `state` event. The phone shows
  "Remembered N things about this project"; tapping opens the list in the standard bottom sheet.

### Context (`SessionManager.onContext / compactLater / compact`)

- `SessionSummary.context = {pct, used?, size?}` from Claude `usage_update` and Kiro `contextUsage`. It is updated
  silently (no extra `state` broadcast per update): the phone computes the same thing from the `acp` events it already
  gets; the summary copy covers `hello` and the sessions list.
- After a turn ends normally, if a non-Kiro session is ≥ 80% full, offers `compact`, and rc hasn't compacted since the
  last crossing, rc claims the turn (so new prompts queue), lets the caller see `done`, then sends
  `/compact Keep what the current task needs: the goal, decisions made, files being changed and open problems. Drop old
  tool output, finished work and anything no longer used.` Its `acp` output is not logged (no user bubble, no summary
  text); `usage_update`s still count. Then `context_tidied {by: "rc"}` and the queue drains. Armed again below 60%.
- A fall of ≥ 20 points from ≥ 30% outside rc's own compaction (Kiro at 80%, Claude's idle compaction) gives
  `context_tidied` with no `by`. The phone shows "Tidied up memory — kept what this task needs" for both.
- The phone: a 16 dp ring in the session top bar (long-press: "42% of the context used"). With the `contextMeter` flag
  the old ring in the composer's chip row is hidden, so there is one.

### Usage limits (`daemon/src/limits.ts`, `daemon/src/carryover.ts`, `SessionManager.onLimit`)

- `classifyLimit(cli, error)`: Claude — `errorKind: "rate_limit"` with `status: "rejected"`, or one of the SDK's limit
  texts (copied: the SDK isn't a direct dependency); `resetsAt` from the data. Kiro — the binary's texts
  (**unverified**), also from a `display_error` `session_info_update` during a turn. Throttling, login errors, crashes,
  network errors: never.
- On a limit: pending approvals/questions are cancelled; the CLI is marked out of usage until its reset (1 hour when
  unknown) so it is never picked as a target meanwhile (no ping-pong).
- **Failover** when another CLI is installed, logged in (the server's cached `detect()`), and not out of usage: a new
  session in the same folder (same worktree, ask-before, schedule tag; title + " · Kiro", replacing an earlier suffix),
  whose first visible message is the prompt that failed; hidden before it, the **carry-over brief** (built from the log,
  no model call: goal, the last five requests, files changed, the last reply trimmed to its start and end, the failed
  prompt, and "run git status / git diff first") plus that CLI's project memory. Queued prompts move over in order. Only
  then the old session gets `failover {from, to, sessionId, resetsAt?}` and ends. The phone shows "Claude reached its
  limit — continued with Kiro" (tap opens the new session) and, if the old session is on screen, opens the new one.
- **No other CLI**: `limit {cli, resetsAt, estimated?}`, state `needs_you`, `SessionSummary.limit`, queue kept; a timer
  re-sends the failed prompt one minute after the reset (re-armed for waits longer than setTimeout's ~24.8 days). Any new
  prompt, Stop or End cancels the wait. The phone shows "Usage limit — resets at 14:30" in local time.
- **Scheduled runs** keep the id of the session they started; `sessionHost` follows `sessions.current(id)`: the next
  step goes to the new session, the step that hit the limit reports how the new session's turn ended, cost adds up the
  chain, and the old session's `ended` is not reported to the run. A run waiting for a reset is `needs_you`, so the
  schedule's approval timeout still applies.

### Protocol and flags

Feature flags `memoryLine`, `contextMeter`, `failover`; events `memory`, `context_tidied`, `limit`, `failover`;
`SessionSummary.context` and `.limit`. See `docs/protocol.md` ("The AI handles it"). Old phones ignore the new events
and fields.

## Judgment calls

1. **Knowledge graph off → no rc notes or decisions in memory.** The notes folder is the graph's vault and is only
   "on" while the graph is (`notesVault()` returns null otherwise; the user turned it off on purpose). The other CLI's
   memory still flows: those are the CLIs' own local files and need no setup.
2. **The `memory` setting now means "also other projects".** Project memory is on by default; the existing switch keeps
   its old effect (prompt-matched notes from other projects) instead of being removed, so no setting disappears.
3. **Only project-level CLI files, not global ones** (`~/.claude/CLAUDE.md`, `~/.kiro/steering`). Global preferences are
   usually duplicated by hand in both CLIs already (seen on this computer) and are large; project files are what the
   other CLI is missing. Easy to add later.
4. **All sessions get memory**, including design and board sessions; it is small and "may be out of date" is said.
5. **Resumes**: Claude gets memory through `session/load` (cheap; takes effect at its next compaction per the adapter).
   Kiro resumes get nothing extra: the conversation already has it and re-sending would duplicate context. Idle
   re-loads (`revive`) never resend.
6. **Compaction only after a normal turn end** (never mid-turn, never after an error), only when `/compact` is offered,
   never for Kiro (it summarises itself at 80%). The hidden turn shows the session as `working`.
7. **Context drop line thresholds** (≥ 30% → at least 20 points lower) also catch Claude's own idle compaction; that is
   the same thing to the user.
8. **Failover keeps the failed prompt as the new session's first message**, with the brief hidden, so the new chat reads
   naturally and the brief costs nothing in the UI.
9. **The old session ends** after the new one started (one agent per working tree). Its worktree is left alone (the new
   session uses it).
10. **Unknown reset time → retry in an hour**, marked `estimated`.
11. **Re-sent prompt shows again** as a user message in the chat when the limit resets (it really is sent again).
12. **No early warnings** (Claude's `_claude/rateLimit` utilisation): it would be one more line with nothing for the user
    to do, since switching is automatic.
13. **Old phone + new daemon**: failover still happens (old phones just see a new session); a waiting session shows
    `needs_you` with no explanation line.

## Verification

- Daemon: `limits.test.ts`, `carryover.test.ts`, `memory.test.ts`, `sessions-ai.test.ts` (fake agent extended with
  system prompts, usage updates, `/compact`, Kiro context reports, Claude-shaped limit and throttling errors and a
  Kiro-shaped `display_error`), knowledge and server tests updated.
- Android: `AiHandlesItTest` (reducer for the new events, Kiro context, summary fallback, line texts, local reset time).
- **Only tested with the fake agent**: the whole compaction flow, failover, the wait-for-reset, and Claude's limit error
  (the shape comes from the adapter's source, not from a real limit). **Unverified**: anything about how Kiro reports
  a limit; whether Kiro ever offers `/compact` over ACP; Claude's `/compact` output shape over ACP with this client.
