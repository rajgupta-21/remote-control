# Session auto-title — design

Date: 2026-12-14 · Size: small change (daemon only)

## Intent

When you look at the session list on your phone, you should be able to tell what each session is about without opening it.
Today, an unnamed session's title is the first 60 characters of the first prompt, cut off mid-word
(`daemon/src/sessions.ts`, `create()`). It reads like the start of the chat ("one thing about session is that the…"),
not like a name.

## Goals

- A session without a typed name gets a short title (3–6 words) that Claude writes from the **first prompt**,
  like "Fix note editor regex crash".
- The title is set **once** and never changes on its own after that. Drift is accepted.
- No Android change: the title reaches the app through the existing state update that `rename()` already sends.

## Non-goals

- Re-titling as the conversation moves on, and a "Suggest new title" button. Both were considered and dropped.
- A rule-based fallback that tidies the prompt text (approach B). It wasn't chosen. When generation fails, the session
  keeps today's title.
- Any new UI or setting.

## Anti-goals

- Overwriting a name you chose. A name typed at creation, or a rename done before the generated title arrives, always wins.
- The title request showing up as a session of its own, in your chat, or in the knowledge graph.
- Making session start slower. Generation runs in the background.

## Approaches considered

| | Approach | Trade-off | Outcome |
|---|---|---|---|
| A | Background one-shot `claude -p` call with the first prompt, then apply the result through the rename path | Best titles; costs one small model call per session; needs the `claude` CLI | **Chosen** |
| B | Plain text rules: strip filler words, take the first sentence, cut at a word boundary | Instant and free, but can't summarise, so titles stay clumsy | Not chosen |
| — | Ask the session's own agent to name itself | Adds a message to the chat and uses its context | Ruled out |
| — | Make the title on the phone | The phone has no model | Ruled out |

## Design

**When it runs**
- When a session is created with a prompt and **without** a typed title, generation starts right after creation.
- When a session is created with no prompt (its title is the folder name), generation starts with the first
  `prompt()` sent to it, as long as it is still unnamed.
- It never runs for sessions that already have a title from somewhere else: a typed name, scheduled runs
  (`schedulehost.ts` passes the schedule's title), Board AI jobs ("Board AI: …"), or resumed saved sessions.
- It runs at most once per session. A failure is not retried.

**How it runs**
- It reuses the existing `oneShot(CLAUDE_BIN, ['-p', '--output-format', 'text', '--no-session-persistence', '--tools', ''], tmpdir(), …)`
  pattern from `server.ts`. That call runs no tools, saves no session, and runs in the temp folder (not the project folder).
- It is only available when the `claude` adapter is installed. Otherwise nothing happens and today's title stays.
- The prompt asks for one line, 3–6 words, sentence case, no quotes, no trailing period. The prompt text sent in is
  capped (around 2,000 characters) so a huge pasted prompt stays cheap.
- It has a short timeout (around 30 s), well under the knowledge AI's 90 s, because a late title is not useful.

**Applying the result**
- The output is cleaned: first non-empty line, surrounding quotes and trailing punctuation removed, whitespace collapsed,
  capped at `TITLE_MAX_CHARS` (60).
- It is applied only if the session still exists and its title is **still the automatic one** set at creation. If you
  renamed it in the meantime, the result is thrown away.
- It is applied through `rename()`, so the new title is logged (history and search see it) and sent to the app.
- An empty result, a timeout, or a CLI error leaves the title unchanged. The failure is logged, not shown to you.

## Constraints

- The running daemon must not be restarted by Claude (the user drives sessions from the phone). The user restarts it
  when convenient.
- The prompt goes to Claude even for sessions running another CLI (Codex, Gemini…). It's the same provider the knowledge
  features already use.

## Left to the builder

- Where the generator lives (a small `sessiontitle.ts` with the prompt and cleaner, plus a hook injected into `Sessions`
  like the other `deps`), and how tests replace the model call with a fake.
- The exact wording of the title prompt.
