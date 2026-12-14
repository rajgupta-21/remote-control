# Knowledge graph — written notes (user-defined graph)

**Status:** approved by the user ("go ahead with the implementation", 2026-12-12). Extends `2026-12-11-knowledge-graph-design.md`.

## Why

The knowledge graph today is built only by rc: chats, code, designs, decisions and topics are extracted automatically. The user wants it to be **theirs too**: write notes Obsidian-style, link them with `[[links]]`, and see them as dots in the same graph. They want a place to keep important things and learnings, and they want Claude sessions to use the graph as well, reading it for context and writing learnings back.

The user also wants a **personal notes project**: a space with no code behind it, just for their own understanding. In that space **the AI can only read** what's there.

This reverses one non-goal of the original design ("editing notes by hand on the phone").

A separate To-dos page was discussed in the same conversation. It is **not** part of this design and will get its own.

## Goals / non-goals / anti-goals

- **Goals**
  - Create, edit, rename and delete written notes from the phone, with `[[links]]` that become graph edges.
  - Notes are real Markdown files that open and edit in Obsidian on the computer, and rc picks up those edits.
  - Notes belong to a project: either a code project (an rc project folder) or a personal notes project (no code folder).
  - Claude sessions started by rc can search and read every note, and can create or edit notes in code projects.
  - Help from the AI when writing a note on the phone ("Draft with AI").
- **Non-goals**
  - Real-time co-editing or merging. If a note is changed in two places, the last save wins and a backup is kept.
  - Images and attachments inside notes, tags, Obsidian plugins or canvas files.
  - Changing how chat, code and design extraction works.
- **Anti-goals**
  - The AI changing the user's personal notes through rc's note tools, or through file edits it asks permission for (see the known limits below for routes rc can't see).
  - Rebuild or Delete removing anything the user wrote.
  - A new APK breaking against the old daemon that's already running, or an old APK breaking against the new daemon.

## Approaches

1. **Two kinds of nodes, one graph (chosen by the user).** Written notes are `.md` files in the vault, and those files are the source of truth. Extracted nodes stay in `graph.json` as today. The daemon merges both when answering `knowledgeGraph`. Nothing in the extraction pipeline is rewritten, and Rebuild cannot touch the user's files because it never writes them.
2. **Everything is a file.** The vault becomes the whole graph and `graph.json` a cache. This was rejected: it needs a rewrite of merge/commit/rebuild in `knowledge.ts`, Rebuild would have to merge into files the user edited, and code nodes as files would add hundreds of noisy files per project.
3. **Notes inside `graph.json`, synced out to the vault.** This was dropped because it makes Obsidian a second-class editor.

## Decided

### Storage (the vault)

The notes folder is the existing vault path setting (`vault.path`, default `~/rc-knowledge`; must resolve inside `$HOME`, as today).

```
~/rc-knowledge/
  remote-control/            ← code project (folder name = project name = basename of its cwd)
    Session reconnect.md
    LiveService rules.md
  My learning/               ← personal notes project
    .rcproject.json          ← { "personal": true }
    Kotlin coroutines.md
    sub/folders/allowed.md
  _rc/                       ← generated export of extracted nodes (what the vault export writes today)
    Chats/ Decisions/ ...
  .rc-trash/                 ← backups and deleted notes
```

- **A written note** is any `*.md` file under `<vault>/<project>/`, at any depth, except inside `_rc/` and `.rc-trash/` and hidden folders. The file name without `.md` is the note's title. The body is Markdown. Optional YAML front matter is kept exactly as found (rc may add `created`/`updated`, but never strips other keys).
- **Personal project:** a project folder containing `.rcproject.json` with `"personal": true`. Code projects have no marker file, or `"personal": false`.
- **Creating a code project's notes folder** happens on the first note saved for that project, named `basename(cwd)` as everywhere else in the knowledge graph.
- **Existing vault export:** it moves from `<vault>/Chats/...` to `<vault>/_rc/Chats/...` (the feature is unreleased, so no migration is needed beyond deleting files the old manifest lists). Its manifest logic stays. Export of extracted nodes still follows `vault.enabled`, but **written notes work whether or not `vault.enabled` is on**. The folder exists as soon as the knowledge graph is enabled and a note is created.
- **Settings screen:** the "Keep an Obsidian vault" row becomes "Notes folder" (path, always used) plus a switch, "Also export rc's notes to the vault".

### Notes in the graph

- New node type **`note`**. Id `written:<path relative to vault>`, label = title, `project` = top folder name, `path` = absolute file path, `summary` = the first ~200 characters of the body (front matter and Markdown syntax stripped), `createdAt`/`updatedAt` from front matter or file times. Extra field `personal: true` on notes in personal projects.
- **Links:** every `[[Target]]` or `[[Target|alias]]` in the body becomes an edge of new kind **`links`**. The target is resolved in this order:
  1. a written note with that title in the same project;
  2. a written note with that title in any project;
  3. an extracted node with that label (same project first).
- **Unresolved links** become **ghost nodes** (type `note`, `ghost: true`, no path), drawn faded the way Obsidian does. Tapping one on the phone offers "Create this note".
- **Override (decisions):** if a written note has the same title as an extracted decision in the same project, the written note replaces it in the graph. The decision is hidden and its edges move to the written note. This survives Rebuild, because it's applied when the graph is read, not stored.
- **Topics are global** (they have no project in `knowledge.ts`), so they are never hidden. A written note with the same title as a topic gets a `links` edge to it instead. *(Designer's call.)*
- **"Keep as my note"** on an extracted decision creates a written note in the decision's project. On a topic, it uses the project in the scope chip; when the chip says "All projects", the phone asks which project. The title is the label, and the body is the summary plus a `## Links` list of its neighbours. *(Designer's call.)*
- **Reading the files:** on each `knowledgeGraph` or notes request, the daemon rescans the vault, using a cache keyed by path + mtime + size so unchanged files aren't re-parsed. There's no file watcher, which keeps it simple and reliable on WSL. Caps: 5,000 notes, and a file over 256 KB is shown as a note but its links aren't parsed.
- **`knowledgeGraph` with `project`** includes that project's written notes and ghosts, plus written notes from other projects that its nodes link to or are linked from.
- **Memory for new sessions** (`memoryBlock`) also scores written notes, labelled `Note:`. Written notes from the session's own project are boosted the same way as other same-project nodes. Personal notes are **not** put into memory automatically; the AI reaches them via the search tool.
- **Rebuild** never reads or writes written notes. **Delete graph** removes `graph.json` only. Deleting notes is per note, from the phone or the file system.

### Saving, conflicts, backups

- Every save from the phone sends the file's `mtime` (and a content hash) from when it was loaded. If the file on disk changed since then, the daemon still saves (last save wins), but first copies the version on disk to `.rc-trash/<project>/<title> <timestamp>.md`. The reply sets `conflict: true` so the phone can say "This note was also changed on the computer. The other version is in the trash folder."
- AI edits through the tools follow the same rule.
- **Deleting a note moves it to `.rc-trash/`.** Nothing is permanently deleted by rc. Trash older than 30 days is pruned at daemon start.
- **Rename** moves the file and rewrites `[[Old title]]` and `[[Old title|…]]` in every written note **in the same project** to the new title, as Obsidian does. Other projects' links to it become ghosts. Renaming is refused if the target title exists.
- **Titles** go through the existing `safeName()` from `knowledgevault.ts`. A title that changes when made safe is shown to the user before saving.

### AI access: tools for Claude sessions

The daemon gives every session it starts a small tool server using **MCP** (Model Context Protocol, the standard way to give an agent extra tools), passed in the `mcpServers` list of ACP `session/new` and `session/load` (today `[]`, in `daemon/src/acp.ts`). The tools:

| Tool | What it does | Rules |
|---|---|---|
| `notes_search(query, project?)` | Title + body search over written notes (and extracted node labels/summaries), up to 20 results with title, project, snippet | All projects, personal included |
| `note_read(title, project?)` | Full Markdown of one note, plus its links and backlinks | All projects, personal included |
| `note_create(title, body, project?)` | Creates a note; `project` defaults to the session's project | Refused for personal projects and for projects other than the session's own |
| `note_update(title, body, project?)` | Replaces the body (backup rule above) | Same as create |
| `note_append(title, text, project?)` | Adds text to the end (creates the note if missing) | Same as create |

- **"The session's project"** is `basename(session cwd)`, except for rc worktrees (`../.rc-worktrees/<repo>-<slug>`, see `worktrees.ts`). Those map back to the main repo's name, found via `git rev-parse --git-common-dir`, so an AI in a worktree writes to the real project's notes. *(Designer's call.)* The AI can read everywhere but writes only to the project it's working in, and never to a personal project.
- Error text for refused writes: `"<project>" is the user's personal notes project; you can read it but not change it.`
- The tools exist only when the knowledge graph is enabled. The guidance on when to use them lives in the **tool descriptions themselves** ("use when the user asks to note/remember something, or when you learn something worth keeping for future sessions"), so it works whether or not "Give new sessions memory" is on. No prompt text is injected. *(Designer's call.)*

### AI access: blocking file-tool writes to personal notes

The AI also has normal file tools, so the MCP rules alone aren't enough. In the permission path (`sessions.ts`, where `req.toolCall.rawInput` and `locations` are read), **before** `policy.decide()` and regardless of the "ask before" setting (including `nothing`):

- If a tool call is an edit/write/delete kind and any of its paths resolves inside a personal project folder, it is **rejected automatically**, without asking the phone. The session sees the rejection, and the chat shows a small line: "Blocked: personal notes are read-only for the AI".
- **Known limits (accepted by the user; no agent-side enforcement):**
  - Shell commands (`Bash`) can't be reliably checked for paths. A Bash command whose text contains the personal folder's path **and** a write-looking command (`>`, `rm`, `mv`, `cp`, `sed -i`, `tee`, …) is rejected. Anything else isn't caught.
  - The block runs only when the agent asks for permission. In agent modes that skip asking ("Accept edits", "Bypass permissions"), or when Claude Code's own settings already allow edits, writes don't reach rc and aren't blocked. Passing deny rules to the agent was considered and declined by the user.
  - The Settings screen copy for personal projects says so: "The AI can read these notes. rc blocks its note tools from changing them, and blocks file edits it asks permission for. In 'Accept edits' or 'Bypass permissions' mode, file edits are not blocked."

### Phone (Android)

Everything is gated on a new feature flag **`notes`** in `Machine.features` (added to `FEATURES` in the daemon), on top of `knowledge`.

- **Compatibility:** the daemon sends `note` nodes and `links` edges in `knowledgeGraph` **only when the request has `notes: true`**, so the current APK (which doesn't know these types) keeps working against the new daemon.

1. **Knowledge tab:**
   - A **New note** button (top bar, `+` icon).
   - The project scope chip lists code projects, personal projects (marked with a small person icon), and **"New personal project…"**.
   - A new type filter chip, "My notes", for `note` nodes, coloured light blue `#7CC4F5` (the builder may adjust it to fit the palette). Ghost nodes are drawn at 40% opacity with a dashed outline.
2. **Note editor** (new screen): title field, then a plain monospace Markdown text field (no rich-text editor). Typing `[[` opens a suggestion list of note titles and graph labels, filtered as you type, with the current project first. Then Save / Cancel. A "Draft with AI" button opens a one-line prompt ("What should this note say?"). The daemon drafts the text with a headless one-shot run (same plumbing as `boardai.ts`), giving it the current text, the project, and the 10 most related notes. The draft goes **into the editor**, not to disk; the user saves it. This works in personal projects too, because the user is the one saving.

   ```
   ┌───────────────────────────────┐
   │ ← New note        Draft  Save │
   │ Project: My learning ▾        │
   │ Title ________________________│
   │ ┌───────────────────────────┐ │
   │ │ Coroutines run on [[Disp… │ │
   │ │  ┌ Dispatchers            │ │
   │ │  │ Dispatcher rules (rc)  │ │
   │ └───────────────────────────┘ │
   └───────────────────────────────┘
   ```
3. **Note screen** (existing `NoteScreen.kt`):
   - For `note` nodes: the body is rendered as Markdown with tappable `[[links]]`, plus **Edit**, **Rename**, **Delete** (with a confirmation that names the note) and a "Backlinks" connection group.
   - For extracted decisions/topics: a **Keep as my note** action.
   - For ghosts: **Create this note**.
4. **New personal project:** asks for a name only. It creates the folder with `.rcproject.json`.

### Protocol additions (WebSocket requests, gated by `notes`)

| Request | Params | Reply |
|---|---|---|
| `notesProjects` | — | `{ projects: {name, personal, notes: number}[] }` (code projects = `knownProjects()` names plus vault folders) |
| `notesCreateProject` | `name` | `{ name }`; always personal; refused if the folder exists |
| `noteRead` | `noteId` (`written:…`) | `{ id, title, project, body, mtime, hash, personal }` |
| `noteSave` | `project`, `title`, `body`, `noteId?`, `baseMtime?`, `baseHash?` | `{ id, mtime, hash, conflict: boolean }`; creates when `noteId` is absent; refused if the title is taken by another note |
| `noteRename` | `noteId`, `title` | `{ id, relinked: number }` |
| `noteDelete` | `noteId` | `{}` (moves to trash) |
| `noteKeep` | `nodeId` (extracted decision/topic) | `{ id }` |
| `noteDraft` | `project`, `title`, `body`, `prompt` | `{ body }` (90 s timeout, like extraction) |
| `knowledgeGraph` | existing + `notes?: boolean` | includes `note` nodes / `links` edges when `notes` is true |

Requests use `noteId` because every request frame already has its own `id`; replies return the note's `id`.

All are documented in `docs/protocol.md`. Every request that takes a path or name validates that the result stays inside the vault.

### Order of work

Android first, daemon last (the user drives rc from the phone; never restart rc during the work). The new APK must work against the old daemon (flag absent → no notes UI) and the old APK against the new daemon (`notes: true` absent → no new node types).

## Left to the builder

- MCP transport. Prefer an HTTP MCP endpoint on the daemon's existing local server with a per-session secret, if the agent advertises `mcpCapabilities.http`. Otherwise use a stdio server via a new `rc mcp --session <id>` subcommand that calls back into the daemon. Also decide whether the Kiro adapter gets the same tools if its agent supports MCP.
- How the session's project and identity are tied to MCP calls (the per-session secret).
- Markdown rendering on the phone (reuse the chat's Markdown renderer if it fits), the exact layout constants, the colour, and file splits.
- Search ranking for `notes_search` (reusing the word-overlap scoring in `memoryBlock` is fine).
- The exact list of write-like tool kinds and Bash patterns for the personal-folder block.
