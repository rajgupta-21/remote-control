# Code map

**Goal.** The AI on the user's computer should start from a cheap map of the code — where things are, what calls what, how repos connect — and only grep or read files when the map has no answer or is unsure. It must work for a repo the AI has never touched, and for a workspace folder of many repos (the user's `scd-complaince`: 19 child repos, not itself a repo, 22 GB mostly `node_modules`). Simple and automatic: no new screens or settings, no AI calls for indexing.

Protocol details: `docs/protocol.md`, "Code map (feature `codeMap`)".

## What was built

- `daemon/src/codemap/extract.ts` — per-file extraction, pure functions over text. TS/JS through the TypeScript compiler API (already loaded lazily by `knowledgecode.ts`); Python and YAML line scanners. Records symbols (kind, signature, JSDoc first line, line range, exported), imports with bindings, re-exports, references from each symbol to imported/local names, NestJS/Express/Flask routes, Express mounts, outgoing HTTP calls, k8s/compose/ansible objects.
- `daemon/src/codemap/repo.ts` — the file list (`git ls-files --cached --others --exclude-standard`, minus vendored/generated/build/lock/binary/large), repo facts (README line, package.json, stack, entry points, tsconfig paths, branch/HEAD), incremental update by mtime+size with a time budget, compact JSON storage.
- `daemon/src/codemap/model.ts` — the in-memory map of a scope: import resolution (relative, tsconfig paths/baseUrl, sibling packages through their barrels, Python dotted), symbol references (callers/callees) with confidence, full route paths (Nest global prefix + controller; Express mount chains), HTTP calls matched to routes in sibling repos, repo→repo edges.
- `daemon/src/codemap/index.ts` — the service: scope detection (repo / workspace / repo inside a known workspace), background queue (one repo at a time), query-time freshness, model cache, steering line, phone graph, pruning.
- `daemon/src/codemap/tools.ts` — `code_overview`, `code_find`, `code_symbol`, `code_file`, `code_endpoints`, `code_index` on rc's MCP server, with ranking and compact text answers.
- Wiring: session start/resume and `knowledgeRebuild` index in the background; the steering line joins project memory; `knowledgeGraph {repos: true}` adds repo nodes; feature `codeMap`.
- Android: with `codeMap`, the Knowledge tab asks for `repos`, draws repo nodes as bigger sky-blue ringed dots (theme token `Rc.sky`), adds a "Repos" chip and "Connected repos" on a repo's note.

## Judgment calls

- **Not gated by "knowledge enabled".** Indexing needs no model, only reads code the session can already read (like Grep), writes only under `~/.remote-control/codemap/`, and stays on this computer. Tying it to the knowledge graph switch would hide a token-saving tool behind an unrelated setting. The *phone* only shows repo nodes inside the Knowledge tab, which itself needs the graph on. The user's graph is on anyway.
- **Only inside the home folder, never home itself.** Auto-indexing and `code_index` refuse `/`, system folders and `~` (a session started in `~` would otherwise index every repo two levels down). Repos outside home (e.g. `/mnt/c/...` on WSL, `/opt/...`) are not mapped; widen `allowed()` if that matters.
- **Workspace detection.** A non-repo folder whose depth-1/2 children are repos is a workspace. A repo only sees its siblings once its parent folder is a *known* workspace (a session or `code_index` ran there): otherwise `~/projects/<any repo>` would treat all of `~/projects` as one workspace.
- **Tracked plus untracked-not-ignored files.** Strictly tracked files would miss a file the AI just created. `--exclude-standard` still honours `.gitignore`, and the skip list removes `node_modules`, `dist`, `build`, etc. even when not ignored. (Side effect: a manifests repo's `build/` folder is skipped too.)
- **Worktrees map their own checkout**, not the main repo: the AI edits the worktree's branch. Costs a full index per new worktree (seconds); the index is pruned once the worktree folder is gone.
- **Resolution at query time, not index time.** Files store raw specifiers and local names; cross-file links are resolved when the model is built. So an incremental re-index of one file never leaves stale links in other files, and sibling repos can be indexed in any order. Cost: ~0.7 s to rebuild the 19-repo model after any change.
- **Confidence levels** — exact / likely / guess — shown in every answer that isn't exact. HTTP matching and k8s naming are always `guess`; ambiguous matches (more than three equally good routes, or a k8s name matching two repos) are dropped rather than guessed.
- **URL constants.** The frontend builds URLs from module-level constants (`${BASE}/list`); same-file `const` strings and object-literal constants are resolved. Imported constants are not (would need cross-file evaluation).
- **Per-repo overview for a session inside a child repo.** `code_overview` without a path in a child repo shows that repo in depth plus a one-line list of siblings; with the workspace path it shows the whole map.
- **Old APK compatibility.** Node types are plain strings in the app (`KType` is a string, unknown types are filtered out by the chips' type filter, and `RcJson` ignores unknown keys), so a new type wouldn't crash an old app. Even so, repo nodes are only sent when the app asks with `repos: true`, which only a new app does when the daemon lists `codeMap`. Old apps see exactly what they saw before.
- **No new npm dependency.** TypeScript was already a (dev)dependency loaded lazily; YAML is scanned with regexes (good enough for names, images and URLs; not a full YAML parser).
- **Index format versioning.** `INDEX_SCHEMA` is bumped whenever extraction changes, so older indexes are rebuilt instead of silently missing new fields.

## Measurements (scd-complaince, read-only; index in a scratch folder, deleted after)

| | |
|---|---|
| Full index (19 repos) | 5.4–5.7 s wall, ~8 s CPU (git + parsing, main thread with 25 ms slices) |
| Index on disk | 12.1 MB (19 files) |
| Counts | 3,714 files (3,299 parsed), 19,123 symbols, 57,420 reference links, 614 endpoints, 434 HTTP calls matched to routes, 34 repo→repo edges |
| Re-check, nothing changed | ~110 ms with indexes in memory; ~260 ms in a fresh process (loads 19 indexes) |
| Model build (after any change) | ~0.7 s |
| Memory with the whole workspace loaded | ~90 MB heap (dropped after 10 min unused) |

Answers (tokens ≈ chars / 4) next to a rough grep-and-read path for the same question:

| Question | Code map | Grep / Read |
|---|---|---|
| Workspace overview | `code_overview` ≈ 1,260 | READMEs + package.jsons ≈ 23,000 (93 KB), before any structure |
| Where is the release radar releases API and who calls it | `code_endpoints {repo: releaseradar-service, query: releases}` ≈ 570 (10 routes, handlers with lines, 7 frontend callers) | 170 files mention release radar; route grep ≈ 2,600; reading entry, 3 route files, controller, frontend client ≈ 12,400 → ~15,000 |
| What core exports for auth | `code_find {query: auth, repo: core}` ≈ 430; `code_symbol AuthGuard` ≈ 650 (87 users in 13 repos) | `grep -i "export.*auth"` ≈ 220 — cheaper for names alone; finding the users would need a workspace grep |
| Which services scd-orchestrator calls | `code_overview {path: <repo>}` ≈ 510 (uses core: top symbols; no HTTP calls out; called by frontend; deployed by k8s manifests) | grep for clients ≈ 2,100, then reading its services (196 KB) ≈ 49,000 to be sure |
| Outline of the largest controller (4,995 lines) | `code_file` ≈ 1,250 (29 functions with line ranges and signatures, imports, importer) | reading it ≈ 34,000 (3 Read calls); `grep '^export'` ≈ 350 (names only) |

## Unverified / best effort

- HTTP matching and k8s naming are heuristics (marked `guess`). Calls whose URL comes from a variable, an imported constant or a config lookup are not seen; matched callers for `/api/...` paths shared by several services can be wrong.
- References: dynamic calls, DI tokens (`@Inject('X')`), string-built names, inheritance and `this.x` without a typed constructor parameter are invisible or fall back to the class (`likely`).
- Kiro gets the tools only if it reports HTTP MCP support in ACP (`mcpCapabilities.http`); otherwise it gets neither the tools nor the steering line. Not verified against a live Kiro.
- Whether the steering line and tool descriptions make Claude actually prefer the map over Grep was not measured in live sessions.

## Risks

- **CPU** while indexing runs in the daemon's main thread, in 25 ms slices; a first index of a large workspace takes ~8 s of CPU. A worker thread would isolate it further.
- **Memory**: ~90 MB heap for a 19-repo workspace while in use.
- **Disk**: ~12 MB per such workspace; per-worktree indexes until the worktree is removed.
- **Privacy**: everything stays local under `~/.remote-control/codemap/`; nothing is sent anywhere. The index holds names, signatures, doc lines and URLs from the user's code (no function bodies; `code_symbol` reads short excerpts from disk when asked).
