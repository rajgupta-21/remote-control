# Knowledge graph — design

**Status:** approved by the user (mockups on the board "Knowledge graph – design", `.rc/boards/knowledge-graph-design-5d02b7`; "go ahead with the implementation").

## Why

The user works across many projects and sessions from their phone and keeps losing what was decided and where. They want three things from one feature:

1. **Find** — "what did we decide about X, and in which chat?"
2. **Overview** — see a project's ideas, code and designs before starting work.
3. **Memory** — new sessions start knowing the related past.

Look and feel: Obsidian's graph view (dots sized by links, thin lines, labels on zoom, tap to highlight neighbours). Built new, **not** on the chat graph component (`md/Graph.kt`).

## Goals / non-goals

- Goals: a setting to turn it on; a per-chat "Add to graph" button; a Knowledge tab with the graph; a Note screen; memory for new sessions; optional Obsidian vault export (Markdown with `[[links]]`).
- Non-goals: a full code-intelligence index (every function as a node), cloud storage, sharing the graph, editing notes by hand on the phone.
- Anti-goals: surprise cost (AI extraction must only run when the user enabled it, and the default update mode is "When I ask"); slowing the daemon (jobs run one at a time, off the request path); leaking the graph (it stays on the computer, like everything else in rc).

## Approach (chosen)

The daemon owns the graph; the phone only draws it.

- **Chats → ideas:** Claude, via the daemon's existing headless run machinery (see `boardai.ts` / `runs.ts`), reads a compact transcript and returns strict JSON: a summary, topics and decisions. Existing topic labels are passed in so names are reused instead of duplicated.
- **Code → structure (the "AST" part):** for files a session touched (plus their direct in-project imports), parse imports and top-level declarations. TypeScript/JavaScript use the TypeScript compiler API when it can be imported (it is a devDependency, so load it dynamically and fall back); other languages (Kotlin, Java, Python, Go, …) use a small tokenizer-based scanner for `package`/`import` lines and top-level `class`/`fun`/`function`/`def`. One node per file; its top-level symbols are a property, not separate nodes (keeps the graph readable).
- **Designs:** artifacts and boards from every known project (`knownProjects()` in `server.ts`) become design nodes, linked to the chat that made them (`ArtifactMeta.sessionId`). No AI needed.

Rejected: shelling out to graphify (Python, not installed, own output format, no incremental per-chat add); building the graph on the phone (transcripts and code live on the computer, and memory must work for sessions the phone never sees).

## Data model (daemon)

Stored globally (all projects) with `store.ts` (`{schema, data}` wrapper):

- `~/.remote-control/knowledge/graph.json` — `{ nodes: KNode[], edges: KEdge[], builtAt?: string }`
- `~/.remote-control/knowledge/settings.json`

```ts
type KType = 'chat' | 'code' | 'decision' | 'topic' | 'design';
type KNode = {
  id: string;            // deterministic: chat:<sessionId>, code:<absPath>, design:<cwd>#<artifactId>, board:<cwd>#<boardId>,
                         // topic:<slug>, decision:<short hash of normalised text>, note:<absPath>
  type: KType;           // board and project-note nodes use type 'design' / 'topic'
  label: string;         // short title
  summary?: string;      // 1-3 sentences; may contain [[Other label]] links
  project?: string;      // project name (basename of cwd), cwd?: string
  cwd?: string;
  path?: string;         // code / note files
  symbols?: string[];    // code: top-level declarations (max 40)
  sessionId?: string;    // chat nodes (live or saved id the app can open/resume)
  artifactId?: string; boardId?: string;
  createdAt: string; updatedAt: string;
};
type KEdge = { from: string; to: string; kind: 'touched' | 'decided' | 'about' | 'imports' | 'made' | 'contains' | 'related' };
```

Edges are undirected for drawing; `kind` is for grouping on the Note screen. No duplicate edges (same pair + kind).

## Settings

```ts
type KSettings = {
  enabled: boolean;              // default false — nothing runs until on
  chats: boolean; code: boolean; designs: boolean; projectNotes: boolean;   // defaults true, true, true, false
  update: 'manual' | 'after_chat' | 'daily';                               // default 'manual'
  memory: boolean;               // default false
  vault: { enabled: boolean; path: string };   // default false, '~/rc-knowledge'; path must resolve inside $HOME
};
```

- `after_chat`: when a session's turn ends and it has then been idle 2 minutes, queue an auto-committing job for it, at most once per session per 15 minutes.
- `daily`: once per 24 h (timer from daemon start, persisted `lastDailyAt`), process sessions updated since the last run.
- `projectNotes`: `CLAUDE.md`, `README.md`, `docs/**/*.md` (max 50 per project) become `note:` nodes of type `topic`, linked to code/topic nodes whose label they mention.

## Protocol (WebSocket requests, gated by feature flag `knowledge`)

All follow the existing request style in `server.ts` and are documented in `docs/protocol.md`.

| Request | Params | Reply |
|---|---|---|
| `knowledgeSettings` | — | `settings: KSettings` |
| `knowledgeSetSettings` | `patch: Partial<KSettings>` | `settings: KSettings` |
| `knowledgeGraph` | `project?: string` | `{ nodes: KNode[], edges: KEdge[], builtAt?: string }` (project filters to that project's nodes plus topics/decisions linked to them) |
| `knowledgeAddSession` | `sessionId`, `commit?: boolean` | `{ jobId }` — starts extraction; works for live and saved sessions |
| `knowledgeJob` | `jobId` | `{ state: 'running'\|'ready'\|'committed'\|'discarded'\|'failed', steps: {label, state: 'done'\|'running'\|'skipped'\|'failed', detail?}[], proposal?: {nodes: KNode[], edges: KEdge[], newNodes: number, newEdges: number, updatedNodes: number}, error?: string }` |
| `knowledgeCommit` | `jobId` | `{ newNodes, newEdges, updatedNodes }` — merges the proposal into the graph (and the vault, if on) |
| `knowledgeDiscard` | `jobId` | `{}` |
| `knowledgeRebuild` | — | `{ jobId }` — designs + project notes + every saved/live session (newest first, max 60), auto-commits |
| `knowledgeDelete` | — | `{}` — removes the graph (not the vault files) |

- `knowledgeAddSession` when `enabled` is false → `BadRequest('Turn on the knowledge graph in Settings first')`.
- Jobs: one runs at a time (FIFO queue); finished jobs are kept in memory for 30 minutes. The phone polls `knowledgeJob` about once a second.
- Steps shown to the user, in order: "Read N messages", "Parsed N code files (AST)", "Found N ideas" (or "Skipped ideas: …" when AI is off/fails — the job still succeeds with chat + code nodes), "Linking to your N existing notes".
- AI extraction timeout 90 s; transcript sent is capped (~24k chars: user prompts and the final assistant reply of each turn, plus touched file paths).

## Memory for new sessions

When `memory` is on and a new session starts with a first prompt, the daemon picks up to 8 notes relevant to the prompt (word overlap with label/summary, boosted for the same project, decisions first) and adds a short block (≤ 2,000 chars) before the prompt:

```
Notes from earlier work (from the user's knowledge graph; may be out of date):
- Decision: Stop by sending count 0 — LiveService always calls startForeground first. (chat "Fix LiveService crash")
- …
```

Only on the first prompt of a new session, never on resumes or later turns.

## Obsidian vault

When `vault.enabled`, after every commit write `<path>/<Type>s/<safe label>.md` with YAML front matter (`type`, `project`, `updated`, `id`), the summary, and a `## Links` list of `[[label]]`. A manifest file in the vault lists files rc wrote; only those are updated or removed.

## Phone (Android)

All gated on `Feature.KNOWLEDGE` (`Machine.features`), so a new APK still works with an old daemon.

1. **Knowledge tab** in `BottomNav` between Design and Settings. If the graph is off: an empty state with "Turn on" (opens the settings screen).
2. **Graph screen** (mockup screen 3): a new Compose `Canvas` force-directed graph — repulsion + springs + centering, cooling so it settles and stops; pan, pinch/scroll zoom, drag a dot; dot radius grows with link count; labels when zoomed in, for well-linked dots, and around the selection; tapping a dot dims everything not linked to it and shows a peek card ("Open note"); tapping empty space clears. Type filter chips, project scope chip ("All projects" + projects present in the graph), "Everything / Around a note" switch, zoom in/out/recenter, search (type to find a note and select it). Colours: chat = accent, code = mint, decision = amber, topic = violet (`#B39CF0`), design = coral. Must stay smooth with ~500 nodes (cap work per frame; stop the simulation when settled).
3. **Note screen** (mockup screen 4): the graph around the note (two links out) on top; below, type + date, label, summary with tappable `[[links]]`, connections grouped (Decisions, Code, Chats, Topics, Designs, Linked from), and actions: **Open chat** (open live session or resume a saved one), **Open file** (Files tab of a session in that cwd if one exists), **Open design**, and **Ask about this** (new session in the note's cwd whose prompt names the note and its neighbours).
4. **Add to graph** (mockup screen 2): a graph button in the session top bar (only when the feature is present and `enabled`). Opens a sheet that starts `knowledgeAddSession`, polls the job, shows the steps live, then a small preview graph with the new notes lit up, chips for the new notes, counts, and **Add to graph** (commit) / **Review first** (expands the full list of proposed notes and links). Closing the sheet before adding discards.
5. **Settings → Knowledge graph** (mockup screen 1): master switch, What goes in, When to update, Give new sessions memory, Keep an Obsidian vault (with path), counts, Rebuild now, Delete graph (with a named confirmation).

## Left to the builders

Exact layout constants, physics tuning, file splits, how the transcript is read from the event log (reuse `searchsessions.ts` / `recap.ts` parsing), and the headless-run plumbing for extraction.
