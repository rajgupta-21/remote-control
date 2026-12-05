# Design studio + artifacts on the phone — Plan (draft, not started)

> Status: draft for later. Confirm the open questions at the bottom before building.

**Goal:** Design from the phone. Describe a screen or flow, and the agent on the computer (Claude Code / kiro) builds it as a live prototype. You see it instantly, mark it up, iterate by chat, and every version is saved on the phone as an **artifact** you can reopen offline, compare and share.

## How it works

```
Phone: "Design a checkout screen, minimal, dark"
  → daemon starts/uses a session with a design system prompt + the project's design tokens
  → agent writes  <project>/.rc/artifacts/<artifactId>/v<N>/index.html  (+ assets)
  → daemon emits artifact {id, version, title, files}
  → phone downloads the bundle (zip, ≤ 5 MB) → stores it locally → renders it offline in a WebView
  → you tap/annotate → feedback goes back as the next prompt → v<N+1>
```

- **Prototypes are self-contained HTML** (inline CSS/JS, optional Tailwind CDN), so they render offline on the phone without the computer.
- **Interactive prototypes:** multi-screen flows via simple hash routes; tapping through works in the viewer.
- **Live mode:** while connected, the viewer hot-reloads as the agent edits (reusing the preview proxy/tunnel from Phase 6).

## Features

### 1. Design studio (new bottom-nav tab "Design")
- **Prompt composer:** text + voice + reference images (photos, screenshots, a URL to "match this style").
- **Starting points:** Screen · Flow (several screens) · Component · Landing page · Icon/Logo (SVG) · Mock data table.
- **Options:** device frame (phone / tablet / desktop), theme (light/dark), and the design system (see 4).
- Several variations at once ("give me 3 options"), shown side by side; pick one to continue.

### 2. Iterate visually
- **Point and comment:** tap an element in the prototype → pin a note ("bigger", "use accent here"). Pins plus the element's selector go into the next prompt (reuses inspect from Preview).
- **Draw on top:** a freehand markup layer; it's sent as an image together with the notes.
- **Quick tweaks without the agent:** a slider panel for exposed CSS variables (colors, radius, spacing, font size), applied live; "Keep" bakes them into the next version.
- **Undo / redo** per version; a "branch from here" on any old version.

### 3. Artifact library on the phone (history)
- Stored in app storage (Room DB for metadata, files per version). Works offline, survives reinstall via export.
- List grouped by project, with title, thumbnail, version count and date. Search, tags, favourites/pins.
- **Version timeline** per artifact, with thumbnails; **compare** two versions side by side or with a swipe slider.
- **Share/export:**
  - a single HTML file
  - zip
  - PNG screenshots of each screen
  - share sheet
  - "Copy into project" (agent turns it into real components in the codebase)
- **Storage control:** size per artifact, auto-clean old versions (keep last 20), "keep forever" pin.

### 4. Design system awareness
- Detect tokens from the project (Tailwind config, CSS variables, theme files) or let the user save a **design system** (colors, type, radius, spacing, icon set) on the phone.
- Every design prompt includes it, so prototypes match the real app.
- A "Make it match my app" button extracts tokens from a running Preview page.

### 5. From prototype to code
- **"Build this"** sends the chosen version to a coding session with the target framework (React / Next / Compose …) and the files to touch. It then shows up in Changes for review as usual.
- **"Compare with the live app"** opens the prototype and the Preview side by side.

## Architecture

### Daemon
- **`artifacts.ts`:** watch `<project>/.rc/artifacts/`, index versions, and zip a version on request.
  - Requests: `artifactList{cwd}`, `artifactGet{id, version}` → base64 zip (chunked if > 1 MB), `artifactDelete`.
  - Event: `artifact {id, version, title, cwd}`.
- **Design prompt template:** system instructions for the agent (self-contained HTML, file layout, routes, token use, no external fetches except allowed CDNs).
- **Design sessions** are normal sessions with `kind: 'design'`, so chat, approvals, cancel and history all still work.

### Phone
- **`artifacts/` module:** Room entities `Artifact`, `ArtifactVersion` (id, artifactId, n, createdAt, sizeBytes, thumbPath, notes), file store, thumbnail capture from WebView.
- **`DesignTab`, `ArtifactLibrary`, `ArtifactViewer`** (WebView loading local files with JS on and the network off by default), `AnnotateLayer`, `TweakPanel`.
- **Sync:** on an `artifact` event, download in the background and notify "New design ready".

### Safety
- The viewer loads local files with no access to the app's data; network access off by default (a toggle per artifact).
- Size limits on artifacts; the agent can only write inside `.rc/artifacts/`. The prompt says so, and the daemon checks paths.

## Tasks (sketch — detailed plan when we start)

1. Daemon: artifact store, zip, requests/events, path checks + tests.
2. Daemon: design session kind + prompt template + token detection + tests.
3. Phone: Room store, file layout, thumbnail capture, cleanup + tests.
4. Phone: Artifact library (list, search, tags, timeline, compare, export) + tests.
5. Phone: Design tab (composer, starting points, variations) + tests.
6. Phone: Viewer with annotate pins, draw layer and tweak panel; feedback → prompt + tests.
7. "Build this" and "Compare with live app" + docs, build, device check.

## Open questions

1. **Where should designs be made:** always inside a project (so they can turn into code), or also free-standing designs not tied to a repo?
2. **Which agent:** Claude Code by default, or let you choose per design?
3. **Storage:** phone only, or also keep a copy on the computer (`.rc/artifacts`) committed to git?
4. **Sharing:** export files only, or also a share link (that would need hosting, so it's outward-facing)?
5. **Variations:** how many by default (1 or 3)? Each one costs agent time and tokens.
