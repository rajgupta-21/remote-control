# Admin portal: layout, density and component review

Date: 2026-12-27 · Scope: points 4 (empty space, use space well) and 5 (better components) of the user's feedback.
Inputs read: the 8 design screens in `.rc/artifacts/`, `Tokens.kt`, `Type.kt`, the Android components (`Basics.kt`, `Controls.kt`, `Tabs.kt`, `Sheet.kt`, `ErrorState.kt`), and the admin portal spec (v2). Nothing outside this file was changed.

How the numbers were made. I opened each design file in a headless Chromium at 1280x800 (and 1280x1600 to find the real page height), saved screenshots to `/tmp` only, and counted pixels by colour. Contrast ratios are WCAG 2.x, computed from the token hex values, with the translucent washes composited over the surface they sit on. Sizes marked "from CSS" are read from the stylesheet, not measured.

Contents: 0 Summary · 1 Critique with numbers · 2 Information architecture and page skeleton · 3 Component library spec · 4 Wireframes · 5 Visual problems in the current HTML · 6 Open choices

---

## 0. Summary

- The designs use the pixels poorly. Text, pills, charts and the QR (everything that is not a surface colour or a divider) cover **3 to 7 percent** of the frame on six of the eight screens, 17 percent on Pair and Diagnose. Between 31 and 62 percent of each frame is bare page background.
- Every screen is a top tab bar plus a stack of one to four large cards with one or two lines each. Nothing is always visible: to see tunnel state you must be on Overview, and the Pair and Connection screens do not show battery, tunnel or phone count at all.
- Proposal: a **left rail (56 px, expandable to 216 px)**, a **48 px top bar holding a persistent health strip**, a **12-column content grid**, a **right inspector (320 to 360 px)** for the selected item, and a **28 px status footer**. Default density is *compact* on desktop (row 32 px, body 13 px). The Android tokens are reused unchanged. Section 5 shows that the Paper theme needs a few extra "ink" tokens because status colours on washes fail contrast there.
- 34 components are specified in section 3. Every one obeys the CSP: classes only, no inline style attribute, no inline script, no `innerHTML`. Dynamic values go through CSSOM (`el.style.setProperty('--v', ...)`, `setAttribute` on SVG attributes), which the spec already allows.
- The mock-ups themselves contain things that cannot ship: inline `style=""` attributes, inline `onclick`, an inline `<script>` that builds the QR with `innerHTML`, `div` elements acting as tabs and as a toggle, no focus styles, and a fixed `width:1280px` on every `body`.

---

## 1. Layout critique with numbers

### 1.1 Measured share of the 1280x800 frame

Pixel classes: **page** = bare background (`--base`), **card fill** = `--raised`, **bar** = `--sunken`, **ink** = everything else (text, pills, washes, QR, icons). "Void below" is the part of the 800 px frame under the last element. For screen A the sidebar is excluded (main area only, x >= 240).

| Screen | Page height used | Void below content | Page bg | Card fill | Top bar / sidebar | Ink (information) |
|---|---|---|---|---|---|---|
| A Overview, sidebar and cards | 462 of 800 | 338 px (42 %) | 60 % | 34 % | n/a | 4 % |
| B Overview, status first (recommended) | 606 | 194 px (24 %) | 37 % | 48 % | 7 % | 7 % |
| C Overview, console | 406 | 394 px (49 %) | 62 % | 31 % | 0 % | 3 % |
| Pair a phone | 746 | 54 px (7 %) | 34 % | 41 % | 7 % | 17 % (includes the white QR, 5 %) |
| Connection (v2) | 629 | 171 px (21 %) | 42 % | 45 % | 7 % | 5 % |
| Power | 696 | 104 px (13 %) | 41 % | 44 % | 8 % | 5 % |
| Diagnose | 997 (scrolls) | none, but 300 px of its width is empty | 43 % | 31 % | 8 % | 17 % (amber wash and 9 rows) |
| Sign-in | 674 | 126 px (16 %) | 74 % | 20 % | 2 % | 4 % |

Reading the table: "card fill" is mostly the empty interior of cards, so it is wasted space that looks like content. Adding "page bg" and "card fill" gives 75 to 95 percent of each frame that carries no information. The honest measure is the ink column.

### 1.2 Wasted areas, screen by screen

**A. Overview, sidebar and cards (`a-overview-sidebar-cards`)**
- Sidebar 236 px wide (18 % of the width) holds 8 labels and a 4-line footer; from y=540 to y=690 it is empty (about 150 px x 236 px). Three of its items (Sessions, Usage, Logs, Settings) are "LATER" and not usable, so 4 of 9 rows are dead.
- Four equal stat cards, each 233 x 141 px, hold one number and one or two lines. Roughly 60 % of each card is blank. The Keep-awake card prints a sentence as its "value" ("Lid close does nothing") at 26 px.
- Void below the two lower cards: 338 px, a 1008 x 338 block (33 % of the main area).
- Header row: title and a theme button, 70 px tall, with 700 px between them.
- Fill with: a persistent health strip (moves the four cards into the top bar), a sparkline row (CPU, memory, battery over time), the phone table with IP, since, last seen and per-row actions, the event feed at full height, and the sign-in guard summary.

**B. Overview, status first (`b-overview-status-first`, the recommended one)**
- Hero is 1200 x 114 px (13 % of the frame) and contains one sentence and two buttons. The text uses about 55 % of its width. It repeats information the four cards below it show again.
- Four cards 289 x 130 px, each with a dot, a label, one value and a 2 to 3 line sentence. About 40 % of each is padding and the ragged bottom.
- Bottom row: two cards, "Phones connected" (one phone plus one line "Failed sign-in attempts: 0") and "What happened lately" (3 events). Each is 592 x 150 px, 65 % blank.
- Void: 194 px at the bottom, 1280 px wide (24 %).
- Outer padding 32 px top and 40 px left and right (about 6 % of the width lost) and 14 to 16 px between every card.
- Fill with: collapse the hero into a 40 px verdict line inside the health strip, put four stat tiles with sparklines in one row 76 px high, then a 2/3 + 1/3 split of phones table and event feed with the inspector docked.

**C. Overview, console (`c-overview-console`)**
- The whole design ends at y=406. Half the frame (49 %) is empty. The mono 13 px / line-height 1.7 style is dense in intent, but the panes stop after 7 lines.
- The `❯ diagnose` prompt is a fake terminal prompt, not interactive. It occupies a 40 px strip.
- Tabs are lower case and un-labelled ("pair", "diagnose"), which hurts the "better English" point.
- Fill with: this is the closest to the target density. Keep its key-value rows and mono logs, but move them into real components (key-value list, event feed) and add the charts and the inspector.

**Pair a phone**
- QR card is 420 px wide but the QR is 300 px; the card is 566 px tall and the lower 140 px (24 %) is empty under the two buttons.
- The right column holds three steps (each 63 px for one line plus one hint) in a 760 x 270 px card, a 3-row key-value card, and a danger row. Together 40 % blank.
- The QR itself is a 31 x 31 mock. The real payload is about 250 bytes, which is about 60 x 60 modules (spec). At 300 px that is 5 px per module, which is at the edge of what a laptop screen and a phone camera read reliably. The QR needs 360 px or more, and an integer module size so edges stay sharp.
- Fill with: QR panel with countdown ring (360 px), the three steps as a compact stepper beside it, live "waiting for phone" status with a connection feed, address history chips, and the rotate-token danger zone in the inspector.

**Connection (v2)**
- Two columns 1.3fr / 1fr. The "Phones connected now" table has one row, the "Tunnel addresses" table 3 rows, "Sign-in attempts" shows a 26 px "0" and two key-value rows, and a fourth card shows **example** rows ("If someone were guessing") that are fake data and take 130 px. Void 171 px.
- Table headers are 12 px `--faint` (contrast 2.9:1 in Graphite, 2.7:1 in Paper, fail).
- Fill with: a single master-detail table (phones, with sortable columns and row actions) and the inspector showing the selected phone; tunnel address history as a timeline strip; guard stats as a stat tile with a 60-minute bar chart (failed tries per 5 minutes). Remove the fake example card; use a real empty state.

**Power**
- Left column 400 px: a card with a toggle and two key-value rows, a battery card with "10%" at 26 px and one command box. Right column: the sleep and wake list with 5 rows. 696 px page height, void 104 px, but the right list is 5 rows only, with each row 52 px for 2 lines.
- The wide timeline is the one place where a graph would pay off, and it is a plain list. Use a 7-day strip chart (sleep spans as bars, coloured by reason) above the table.
- Fill with: battery gauge with 24 h trend, 7-day sleep band chart, events table (filter by reason), inspector with the selected sleep's detail and the copy-paste command.

**Diagnose**
- `.wrap` is fixed at `width:900px` plus 80 px padding, so the right 300 px of the 1280 frame (23 %) is empty on every row.
- Nine rows each 44 to 78 px; the nine checks are 9 x about 50 px. The result banner is 90 px. 997 px total, so it scrolls and the result and the fix are far apart.
- Fill with: two columns. Left (7 of 12 columns) the checklist in a compact stepper (row 36 px); right (5 columns) a sticky "Result and fix" card with the cause, the fix command, a re-run button and the "cannot see sleep now" note. Whole wizard fits in 600 px.

**Sign-in**
- A 480 px card in the centre. 74 % bare background. This is acceptable for a sign-in page (it is a single task), but the card is 338 px of text for "run `rc admin`". Fine as is for a first page. Improvements are in 4.6: put the command in a command-snippet component, show the countdown, and show what the page is (version, host).

### 1.3 What the pattern costs the user

1. No always-visible status. Moving between tabs hides everything the user came for. The four facts that explain "can my phone reach me" (daemon, tunnel, keep-awake, battery) plus phone count and alarm must be one glance away from every screen.
2. Equal-weight cards. Daemon uptime and tunnel health are presented at the same size. Priority is not shown by size or position.
3. Large paddings and radii copied from a phone (16 px card radius, 20 to 22 px card padding, 32 to 40 px page padding, 14 to 16 px gaps). On a phone these are touch affordances; on a 1280 px desktop they cost about 30 % of the usable area.
4. Text-as-value ("Lid close does nothing" at 26 px). Values should be short; the sentence belongs in a tooltip or in the inspector.
5. No time dimension. Everything is a snapshot. A 60-minute sparkline for each stat answers "has it been like this for a while?" in 80 x 24 px.

---

## 2. Information architecture and page skeleton

### 2.1 Navigation (what lives where)

Rail items (icon + label, 40 px high rows, keyboard order top to bottom):

| Group | Item | Route | Tier | Badge |
|---|---|---|---|---|
| Monitor | Overview | `#/overview` | 1 | none |
| Monitor | Connection | `#/connection` | 1 | count of failed tries only when > 0 (coral). Do **not** show connected-phone count in amber; connected is good news. |
| Monitor | Power | `#/power` | 1 | amber dot if battery is low and not charging |
| Fix | Pair a phone | `#/pair` | 1 | amber dot when "address changed" and a phone has the old one |
| Fix | Why can't my phone connect? | `#/diagnose` | 1 | none |
| Later (disabled, with "Soon" chip, not links) | Logs, Sessions, Usage, Settings | | 2, 3 | none |

Footer of the rail: theme switch (Graphite / Paper / System), density switch (Comfortable / Compact), collapse button.

Hash routing (`#/overview`) keeps the static-file allow-list short (only `/`, `/app.js`, `/app.css`) and needs no server routes.

### 2.2 Page skeleton

```
+------+----------------------------------------------------------------------+
| RAIL | TOP BAR 48: [rc Admin]  page title        search/Ctrl+K   theme  ?     |
| 56/  +----------------------------------------------------------------------+
| 216  | HEALTH STRIP 40: [daemon ok 2h14m][tunnel ok solid-carry-aids][awake ok] |
|      |  [battery 10% low][phones 1][guard quiet]      live * 14:22:07  stale? |
|      +-----------------------------------------------------+----------------+
|      | PAGE HEADER 48 (sticky): title · filter bar · actions| INSPECTOR      |
|      +-----------------------------------------------------+ 320-360        |
|      |  12-column grid, gap 12 (compact) / 16 (comfortable) | selected item  |
|      |  cards, tables, charts                              | details,       |
|      |                                                     | actions, help  |
+------+-----------------------------------------------------+----------------+
| FOOTER 28: rc 0.1.0 · up 2h14m · session ends 29:41 · stream: live · localhost only |
+---------------------------------------------------------------------------------+
```

Sticky pieces: top bar (48) and health strip (40) are one sticky block, 88 px tall. The page header (48) is sticky under it. Table headers are sticky under that (offset 136 px). Footer is fixed to the bottom. Only the content column scrolls. This gives a body viewport of 800 - 88 - 28 = 684 px on the 1280x800 frame, of which 636 px after the page header.

Rail design: icons are 16 px with 1.6 px stroke (`Rc.icon`, `Rc.iconStroke`), items 40 px high, radius 8, selected item uses `--aw` wash with `--accentHi` text (same as the current tab), and a 2 px `--accent` bar on the left edge for non-colour cue.

### 2.3 Grid, widths and breakpoints

12 columns, gutter 12 px compact or 16 px comfortable, page padding 16 px (compact) or 24 px (comfortable). Content max width 1680 px, centred; above that the extra width is left as margin, not stretched.

| Viewport | Rail | Main | Inspector | Grid notes |
|---|---|---|---|---|
| **1920** | 216 (expanded) | fluid, max 1680 | 360 docked | 12 columns of about 100 px. Overview: four stat tiles 3 cols each; phones table 8 cols; event feed 4 cols. A fourth column of "recent" widgets may be added (right 4 of 12 as a stacked feed) so the screen never ends with a void. |
| **1536** | 216 | 1536-216-340 = 980 | 340 docked | 12 columns about 66 px. Same layout as 1920 with tiles 3 cols each. |
| **1280** (the design frame) | 56 (collapsed, icon only) | 1280-56-320 = **904** | 320 docked | 12 columns about 60 px. Stat tiles 3 cols (212 px) still fit one value + sparkline. Tables show 5 columns; low-priority columns hidden by a `data-prio="3"` rule. |
| **1100 to 1279** | 56 | fluid | inspector becomes a **right drawer** (overlay 360, opens on row select, Esc closes, focus returns to the row) | tiles 6 cols (2 x 2). |
| **900 to 1099** | 56 | fluid (844 at 900) | drawer | 12 -> 6 columns; split views stack; tables hide `prio 3` columns and show them in the drawer instead. Health strip chips shrink to dot + label, hide detail text (full text in tooltip). |
| **< 900** | not a supported target. Show the same layout single column, top bar gets a menu button that opens the rail as a drawer. Tested only to the extent that nothing is clipped. |

Collapsing rule: the rail is 216 px if the viewport is 1536 px or wider, otherwise 56 px, and the user's choice is stored in `sessionStorage` (the spec already uses it for the session; no cookie).

### 2.4 Scales (all derived from the app's 4/8 grid, `Space.xs..xl`)

| Token | Values |
|---|---|
| Spacing | `--s-1:4 --s-2:8 --s-3:12 --s-4:16 --s-5:24 --s-6:32` (the Android `Space`: 4, 8, 12, 16, 24; 32 added for page-level gaps only) |
| Radius | `--r-chip:6` (pills, chips, keys) · `--r-ctl:8` (buttons, inputs, tabs, rows) · `--r-card:12` (cards, tables, panels) · `--r-sheet:16` (dialogs, command palette) · `--r-full:999` (dots, rings, switches). Android uses 12 for controls and 16 for groups; the portal steps both down by 4 because controls are 28 to 36 px high and cards sit 12 px apart. |
| Type | Instrument Sans and JetBrains Mono, same files as the app. Sizes: `--t-micro:11` (axis labels, only in charts) · `--t-small:12` (chips, table head, captions) · `--t-body:13` (compact body, table cells, key-value) · `--t-body-l:15` (comfortable body; this is the app's body size) · `--t-head:15/600` (card titles) · `--t-title:17/600` (panel and dialog titles, same as `sheet16`) · `--t-page:24/600` (page title, same as `title22`) · `--t-stat:26/600` (stat numbers, same as `stat26`). Mono is body size minus 1 (12 in compact, 14 in comfortable). Line heights: 1.45 body, 1.25 stat. Tabular numbers on all numeric cells: `font-variant-numeric: tabular-nums`. |
| Weight | 400 body, 500 labels and buttons, 600 titles and stats |
| Elevation | None. Depth comes from the surfaces: `--base` page, `--raised` cards, `--raised2` hover and inputs, `--sunken` bars and code. Overlays use `--scrim` plus a 1 px `--hair` border. |
| Motion | 120 ms ease-out for hover, 180 ms for panels, 1.6 s for the live pulse. All wrapped in `@media (prefers-reduced-motion: no-preference)`. |

### 2.5 Density modes

Set with `document.documentElement.dataset.density = 'compact' | 'comfortable'` (a DOM property, CSP safe). Default: compact. Every component reads only the variables below.

| Variable | Comfortable | Compact |
|---|---|---|
| `--row-h` (table row) | 44 | **32** |
| `--list-row-h` (list item with two lines) | 56 | 44 |
| `--ctl-h` (button, input, select) | 36 | 28 |
| `--chip-h` | 24 | 20 |
| `--pad-card` | 16 | 12 |
| `--gap` | 16 | 12 |
| `--pad-page` | 24 | 16 |
| `--t-body-active` | 15 | 13 |
| `--rail-item-h` | 44 | 36 |
| Minimum click area | 36 | 28, extended to 32 with a `::after` hit-area on icon buttons |

Both modes meet the WCAG 2.2 minimum target size of 24 x 24 px. The design brief is desktop, so the Android 48 dp touch target is not needed here, but icon buttons keep a 32 x 32 hit area.

### 2.6 Page layouts at 1280 (summary)

| Screen | Main grid (904 px wide) | Inspector shows |
|---|---|---|
| Overview | row 1: 4 stat tiles (3 cols each, 76 px high). row 2: phones table (8 cols) + event feed (4 cols). row 3: guard card (4), tunnel address history (4), power summary (4). | The selected phone, or "Nothing selected" with the verdict and next step. |
| Pair | QR panel (5 cols) + stepper and address card (7 cols). Bottom: address history strip (12 cols). | Rotate token (danger zone), what is in the code, clipboard warning. |
| Connection | master table of phones (8 cols) + guard stat tile and 60 min chart (4 cols); under it blocked addresses table (6) + address history (6). | The selected phone or blocked address with actions. |
| Power | keep-awake card + battery gauge (4 + 4), 7-day sleep band (4 cols); events table (12 cols). | Selected sleep event, copy-paste commands. |
| Diagnose | checklist stepper (7 cols), sticky result and fix (5 cols). | Not used (drawer disabled, columns take the space). |
| Sign-in | single centred panel, 2-column inside: command and steps (left), what this page is (right). | n/a |

---

## 3. Component library spec

### 3.0 Shared tokens (CSS variables, one file `tokens.css`)

Taken from `Tokens.kt` (Graphite, Paper). The mock-ups already use these names; the **bold** names are new.

```
:root,[data-theme="graphite"]{
  --base:#0E0F12; --raised:#17191E; --raised2:#1F2228; --sunken:#0A0B0D; --hair:#25282F;
  --text:#ECEDF0; --soft:#9A9DA8; --faint:#5E626D;      /* faint = decoration only, see 5.2 */
  --accent:#5B8CFF; --accentHi:#8FB0FF; --aw:rgba(91,140,255,.14); --on-accent:#fff;
  --amber:#F2B45A; --amw:rgba(242,180,90,.13);
  --mint:#4FD08F;  --mw:rgba(79,208,143,.12);
  --coral:#F07272; --cw:rgba(240,114,114,.12);
  --sky:#6FC3E8;   --violet:#B39CF0;  --scrim:rgba(5,6,8,.6);
  /* new, needed for WCAG (values and ratios in 5.2) */
  --mute:#868A95;          /* readable "faint" for 12px text, 5.1:1 on raised */
  --btn:#3D6BEA;           /* fill for primary buttons so white text reaches 4.68:1 */
  --edge:#6A6E7A;          /* borders of inputs, switches, checkboxes (3.45:1 on raised) */
  --amber-ink:var(--amber); --mint-ink:var(--mint); --coral-ink:var(--coral); --sky-ink:var(--sky); --accent-ink:var(--accentHi);
  --focus:#8FB0FF;
}
[data-theme="paper"]{
  --base:#F7F6F3; --raised:#fff; --raised2:#F0EFEB; --sunken:#EFEEEA; --hair:#E6E4DE;
  --text:#1A1B1E; --soft:#5F6168; --faint:#9A9CA3;
  --accent:#2F62F5; --accentHi:#2F62F5; --aw:rgba(47,98,245,.10); --on-accent:#fff;
  --amber:#C27C12; --amw:rgba(194,124,18,.12);
  --mint:#1E9E62;  --mw:rgba(30,158,98,.10);
  --coral:#D64545; --cw:rgba(214,69,69,.10);
  --sky:#2B8FC2;   --violet:#7C5CD6;  --scrim:rgba(16,17,20,.4);
  --mute:#666973; --btn:#2F62F5; --edge:#8C8E96;
  --amber-ink:#8A5400; --mint-ink:#0F6B43; --coral-ink:#B02A2A; --sky-ink:#1D6F9C; --accent-ink:#2A57DB;
  --focus:#2F62F5;
}
```

Rule: **status text and icons on a wash use the `-ink` variant**, status dots, bars and wash fills use the base colour. In Graphite the two are the same value. Choosing a status colour for text then costs nothing in the dark theme and fixes the light theme.

Further shared rules (referenced below as "common"):

- **Focus:** `:focus-visible { outline: 2px solid var(--focus); outline-offset: 2px; }`. Never `outline:none` without a replacement. Focus ring contrast: 8.2:1 (Graphite on raised), 4.6:1 (Paper on base).
- **Disabled:** `opacity:.45` is not enough for text on its own (contrast drops below 4.5 but disabled controls are exempt from WCAG). Also set `aria-disabled="true"` or the `disabled` attribute and `cursor:not-allowed`, and never hide the reason: pair it with a tooltip that says why.
- **Loading:** `aria-busy="true"` on the region, content replaced by skeleton.
- **Error:** inline message with an icon and the word "failed" (never colour alone), a **Retry** button, and `role="alert"` only for new errors.
- **Live regions:** one polite `role="status"` region at the app level for "Copied", "Updated", "Reconnected".
- **Text is always set with `textContent`** (spec AC-0.8). No component takes HTML.
- **Hit area:** at least `--ctl-h`, never below 24 x 24.

Components are written in this order: shell (3.1 to 3.4), status (3.5 to 3.9), data display (3.10 to 3.18), input and action (3.19 to 3.26), feedback and overlays (3.27 to 3.34). Each uses the same fields: purpose, anatomy, states, variants, tokens, accessibility.

---

### 3.1 App shell

- **Purpose.** Frame for every page: rail, top bar, health strip, content, inspector, footer.
- **Anatomy.** `<body class="shell">` grid with areas `rail top strip main insp foot`. Columns `var(--rail-w) 1fr var(--insp-w)`; rows `48px 40px 1fr 28px`. Landmarks: `<nav aria-label="Main">`, `<header>`, `<main id="main">`, `<aside aria-label="Details">`, `<footer>`. First element is a "Skip to content" link.
- **States.** Default; rail collapsed or expanded (`data-rail="min|full"`); inspector open or closed (`data-insp="open|closed"`); `data-conn="live|stale|down"` drives the disconnected overlay (3.33).
- **Variants.** `data-density`, `data-theme`.
- **Tokens.** `--base` page, `--sunken` rail and top bar, `--hair` 1 px separators, `--rail-w` 56 or 216, `--insp-w` 0 or 320 or 360.
- **Accessibility.** Skip link; roving focus is not used in the rail, each item is a real `<a href="#/...">` with `aria-current="page"`; the page `<h1>` is the page header title; route change moves focus to the `<h1>` (`tabindex="-1"`) and announces the title in the live region.

### 3.2 Rail item

- **Purpose.** One navigation target. **Anatomy.** icon 16, label (hidden visually when collapsed but kept in the DOM), optional badge, 2 px left marker when active.
- **States.** default (`--soft`) · hover (`--raised2` background, `--text`) · focus (focus ring) · active/current (`--aw` background, `--accent-ink` text, 2 px `--accent` marker) · disabled "Soon" (`--mute`, not a link, `aria-disabled`).
- **Variants.** with badge (count, dot), collapsed.
- **Tokens.** `--rail-item-h`, `--r-ctl`, `--aw`, `--accent-ink`.
- **A11y.** Collapsed state shows a tooltip (3.21) with the label on hover and focus; `aria-label` is not needed because the text stays in the DOM. Badge text is part of the accessible name ("Connection, 2 failed tries").

### 3.3 Top bar

- **Purpose.** Brand, page context, global search and utilities. **Anatomy.** mark (rc, 28 px, 8 radius, the same mark as the app) + "Admin" + computer name (single line, ellipsis, tooltip shows full name) · spacer · search field that opens the command palette (3.34) with a `Ctrl K` key hint · theme menu · density menu · help `?`.
- **States.** default; search focused. **Tokens.** `--sunken`, `--hair`, `--ctl-h`. **A11y.** The search field is a button with `aria-keyshortcuts="Control+K"`.
- Fixes a mock-up fault: the long name `ACCTHNLTW0603-Raj-Gupta` wrapped into two lines and broke at the hyphen in the sidebar of screen A (visible in the screenshot).

### 3.4 Health strip

- **Purpose.** Always-visible answer to "can my phone reach this computer, and what is wrong?". Replaces the Overview hero and cards as the first thing seen.
- **Anatomy.** 40 px bar under the top bar. Left: verdict chip ("Phones can connect", mint; or "Needs attention: 2", amber; or "Cannot connect: tunnel down", coral). Then 5 status chips (3.5): Daemon (running, uptime), Tunnel (healthy, short name), Keep awake (protected / off / refused), Battery (percent, charging), Phones (count), Guard (quiet / blocked). Right: live indicator (3.6) and "as of 14:22:07" (stale badge 3.31 when older than 2 refresh periods).
- **States.** all ok · warn (amber chip first, strip gets a 2 px amber bottom edge) · fail (coral) · unknown (chips grey with `?`) · loading (skeleton chips) · stale · disconnected (chips greyed, "Last known" label).
- **Behaviour.** Each chip is a link to the relevant page (Tunnel -> Connection, Battery -> Power). Chips are ordered by severity when a problem exists (worst first), otherwise fixed order.
- **Tokens.** `--sunken` bg, `--hair` bottom border, chip tokens.
- **A11y.** `role="status"` on the verdict only, so a change is announced once ("Tunnel down"). Chips are plain links with an accessible name like "Tunnel, healthy, solid-carry-aids".
- **Narrow.** Below 1100 px chips lose their detail text and show dot + label; below 900 px the strip scrolls horizontally with `overflow-x:auto` and keeps the verdict pinned left.

### 3.5 Status chip / pill

- **Purpose.** Compact state label. **Anatomy.** optional dot or icon (12 px) + text (12/500), height `--chip-h`, radius `--r-chip`, horizontal padding 8 (6 with icon).
- **Variants.** `ok` (mint), `warn` (amber), `bad` (coral), `info` (accent), `neutral` (soft on `--raised2`), `outline`. Sizes: sm 18, md 20/24.
- **States.** static (default); interactive chip (link or button): hover brightens the wash by 4 % alpha, focus ring, active `translateY(0)`; disabled; loading (animated shimmer, no text).
- **Tokens.** text `--mint-ink` on `--mw`, `--amber-ink` on `--amw`, `--coral-ink` on `--cw`, `--accent-ink` on `--aw`, `--soft` on `--raised2`.
- **A11y.** Colour is never the only signal: each variant has a leading glyph (check, triangle, cross, dot) and the text states the state in words ("Low", "Blocked 54 min"). In Paper the pill text must use the `-ink` colours (see 5.2: the mock-up values fail at 2.8 to 3.8:1).

### 3.6 Status dot with pulse

- **Purpose.** Tiny state marker (from `StatusDot` in `Basics.kt`: 12 px box, 6 px dot, optional halo that pulses).
- **Anatomy.** `<span class="dot dot--ok" aria-hidden="true">` followed by text, or `role="img" aria-label="Live"` when standalone. 12 px box, 6 px core, 1.6 s halo.
- **States.** `ok` mint, `warn` amber, `bad` coral, `live` accent (pulses), `idle` faint (no pulse), `unknown` hollow ring. Pulse is off under `prefers-reduced-motion`.
- **Tokens.** `--mint --amber --coral --accent --faint`, halo uses the wash colour.

```html
<span class="dot dot--live" role="img" aria-label="Live"></span>
```
```css
.dot{position:relative;display:inline-block;width:12px;height:12px;flex:none}
.dot::before{content:"";position:absolute;inset:3px;border-radius:50%;background:var(--dot,var(--faint))}
.dot--ok{--dot:var(--mint)} .dot--warn{--dot:var(--amber)} .dot--bad{--dot:var(--coral)} .dot--live{--dot:var(--accent)}
.dot--live::after{content:"";position:absolute;inset:0;border-radius:50%;background:var(--aw)}
@media (prefers-reduced-motion:no-preference){
  .dot--live::after{animation:pulse 1.6s ease-out infinite}
  @keyframes pulse{0%{transform:scale(.5);opacity:1}100%{transform:scale(1.25);opacity:0}}
}
```

### 3.7 Stat tile with sparkline

- **Purpose.** One number, its meaning and its recent history, in 212 x 76 px (compact).
- **Anatomy.** Row 1: label (12/500 `--soft`) + chip (3.5) or info icon (3.21). Row 2: value (26/600, tabular) + unit (13 `--soft`) + delta (3.8). Row 3: sparkline (3.15), 100% x 24 px, with a caption "last 60 min" in `--mute` 11.
- **States.** default; hover (border `--edge`, shows value at cursor in a small readout); focus (the tile is a link when it has a destination); loading (value skeleton, flat grey line); empty ("-", caption "No data yet"); error ("Could not read", Retry); stale (value `--mute`, stale badge); unknown (e.g. no battery: "No battery information", never 0%).
- **Variants.** `tile--ok|warn|bad` (3 px top edge in the status colour, not a full wash), `tile--wide` (6 cols, with 60 min bar chart), `tile--mono` (value in mono for addresses, ellipsis in the middle with full text in tooltip).
- **Tokens.** `--raised`, `--hair`, `--r-card`, `--pad-card`, `--t-stat`.
- **A11y.** The tile's text gives the value and state ("Battery 10 percent, charging, low"). The sparkline is `role="img"` with `aria-label="Battery last 60 minutes: from 14 to 10 percent"` and a visually hidden data table is not needed for 60 points; the label states min, max, last.

### 3.8 Metric with delta

- **Purpose.** A number with change since a reference. **Anatomy.** value + arrow glyph + delta text ("+3 in 1 h"). Colour is semantic, not direction: for failed tries, up is `--coral-ink`; for battery, down is `--amber-ink`; neutral changes are `--soft`.
- **States.** up, down, flat, unknown (en dash). **Tokens.** `--mint-ink --coral-ink --amber-ink --soft`. **A11y.** The arrow is `aria-hidden`; the text says "up 3 in the last hour". Mirrors the app's `DeltaText` (`+n -n`) in `Basics.kt`.

### 3.9 Key-value list

- **Purpose.** Facts about one object (computer, address, token state). **Anatomy.** `<dl class="kv">` of `<div class="kv__row"><dt><dd>` rows; `dt` fixed width 120 to 160 (`--kv-w`), `dd` fills; hairline between rows; row height `--list-row-h` / 28 for one-liners.
- **Variants.** inline (dt above dd, narrow inspector), mono values (`dd.mono`), copyable value (embeds 3.19), with info icon, grouped (section subtitle).
- **States.** default; hover (row highlights only when interactive); loading (dd skeleton); unknown ("Not available" in `--mute`, never blank); long value (ellipsis with `title`-free tooltip of full text, and a copy button).
- **Tokens.** `--soft` dt, `--text` dd, `--hair` rows, `--t-body`.
- **A11y.** Real `dl/dt/dd` semantics (the mock-ups use `span`s, which have none).

### 3.10 Data table (sortable, dense, sticky head, row actions, expandable row)

- **Purpose.** Phones, address history, blocked addresses, sleep events. Master table for the inspector.
- **Anatomy.** Toolbar (search/filter, column menu, row count) · `<table class="tbl">` · `<thead>` sticky (top = strip + page header height) · `<tbody>` rows of `--row-h` · optional footer with count and "Show 25 more".
  Columns: leading status dot (16), data columns (sortable header buttons), trailing row actions (icon buttons, shown on hover and when the row has focus within, always visible on touch and when the row is selected).
- **States.** row: default · hover `--raised2` · focus-visible (outline on the row, inset) · selected (`--aw` background + 2 px `--accent` left edge, `aria-selected="true"`) · disabled · expanded. Table: loading (5 skeleton rows) · empty (3.28) · error (inline row with Retry, columns keep their headers) · stale (head shows stale badge) · filtered-empty ("No rows match 'x'. Clear filter").
- **Sort.** Header is a `<button>` inside `<th aria-sort="ascending|descending|none">`; click cycles; arrow glyph; sort is local and stable. Default sort named in the caption.
- **Expandable row.** The first cell has a disclosure `<button aria-expanded aria-controls>`; the detail is a second `<tr class="tbl__detail" hidden>` containing a key-value list.
- **Responsiveness.** `data-prio="1|2|3"` on `th`/`td`; below 1100 px prio 3 columns are hidden by CSS and appear in the inspector and expanded row.
- **Tokens.** `--row-h`, `--hair`, `--raised`, `--raised2`, `--aw`, `--soft` head text (12/600, not `--faint`), `--t-body`, tabular numerals; head letter-spacing .04em and *sentence case* (the mock-ups' ALL CAPS reads as shouting and the app uses sentence case).
- **A11y.** `<caption class="sr-only">`; keyboard: Tab enters the table, Up/Down move the *selected* row when focus is on a row (rows have `tabindex="-1"` and the table body one `tabindex="0"` with `aria-activedescendant`), Enter opens the inspector, Space toggles expand, `Esc` closes inspector. Header sort buttons are in the normal Tab order. Use `role="grid"` only if cells are editable; here a plain table with `aria-selected` rows is enough and simpler.

```html
<div class="tbl-wrap">
  <table class="tbl">
    <caption class="sr-only">Connected phones, sorted by last seen</caption>
    <thead><tr>
      <th class="tbl__dot"><span class="sr-only">State</span></th>
      <th aria-sort="none" data-prio="1"><button class="tbl__sort" type="button">Phone</button></th>
      <th aria-sort="none" data-prio="2"><button class="tbl__sort" type="button">Address</button></th>
      <th aria-sort="descending" data-prio="1"><button class="tbl__sort" type="button">Last seen</button></th>
      <th class="tbl__act"><span class="sr-only">Actions</span></th>
    </tr></thead>
    <tbody>
      <tr class="tbl__row" aria-selected="true">
        <td><span class="dot dot--live" role="img" aria-label="Connected"></span></td>
        <td>Phone</td><td class="mono">49.36.x.x</td><td>just now</td>
        <td class="tbl__act"><button class="ibtn" type="button" aria-label="Disconnect this phone">...</button></td>
      </tr>
    </tbody>
  </table>
</div>
```
```css
.tbl{width:100%;border-collapse:separate;border-spacing:0;font-size:var(--t-body-active);font-variant-numeric:tabular-nums}
.tbl thead th{position:sticky;top:var(--sticky-top,136px);background:var(--raised);z-index:2;
  height:28px;padding:0 var(--s-3);text-align:left;font-size:12px;font-weight:600;color:var(--soft);
  border-bottom:1px solid var(--hair)}
.tbl td{height:var(--row-h);padding:0 var(--s-3);border-bottom:1px solid var(--hair);white-space:nowrap;
  overflow:hidden;text-overflow:ellipsis;max-width:0}   /* max-width:0 + width on col makes ellipsis work */
.tbl__row:hover{background:var(--raised2)}
.tbl__row[aria-selected="true"]{background:var(--aw);box-shadow:inset 2px 0 0 var(--accent)}
.tbl__act .ibtn{opacity:0}
.tbl__row:hover .ibtn,.tbl__row:focus-within .ibtn,.tbl__row[aria-selected="true"] .ibtn{opacity:1}
@media (max-width:1099px){[data-prio="3"]{display:none}}
```

### 3.11 Master-detail layout and inspector

- **Purpose.** Select a row, see details and actions without leaving the page. This is how the right-hand panel fills the space on every page.
- **Anatomy.** Inspector `<aside>` 320 to 360 px: header (title, close), body (key-value list, chips, mini-chart), action row (buttons), footer help text. Resizable within the split pane (3.14).
- **States.** nothing selected (shows page-level help: the "next step" sentence and top 3 facts), selected, loading, error, row removed while open ("This phone disconnected at 14:31", with last known data greyed), closed (below 1280 it is a drawer, `role="complementary"`, focus moves to its heading and returns on close).
- **Tokens.** `--raised`, left border `--hair`, `--insp-w`.
- **A11y.** `aria-live="polite"` is **not** used on the whole panel; selection change moves focus only on Enter, otherwise the panel updates and announces its heading via the status region.

### 3.12 Card / panel

- **Purpose.** Group of related content. **Anatomy.** header (title 15/600, info icon, optional right slot with chip, link or button) 36 px · body · optional footer. Radius `--r-card` (12), padding `--pad-card`, border 1 px `--hair`, bg `--raised`.
- **Variants.** `card--flush` (table inside, no body padding), `card--tinted-warn|bad` (wash bg for banners only), `card--danger-zone` (coral border at 40 % alpha, used once on Pair).
- **States.** default; loading (skeleton body, `aria-busy`); error (message + Retry replaces body, other cards unaffected, AC-1.6); stale; collapsed (`<details>`).
- **A11y.** `<section aria-labelledby>`. Header link names include the target ("Open Connection").

### 3.13 Page header

- **Purpose.** Title, one-line help and page-level actions in 48 px (sticky). **Anatomy.** h1 (24/600 in comfortable, 20/600 in compact), subtitle (13 `--soft`, one line, ellipsis), action buttons at the right, optional tabs (3.22) under it in a second 36 px row.
- **States.** scrolled (adds `--hair` bottom border). **A11y.** The only `<h1>` on the page.

### 3.14 Split pane

- **Purpose.** Two panes with an adjustable divider (table + inspector, checklist + result).
- **Anatomy.** grid with `grid-template-columns: var(--left, 1fr) 6px var(--right, 340px)`; divider is `role="separator" aria-orientation="vertical" tabindex="0" aria-valuenow aria-valuemin aria-valuemax`.
- **States.** default; hover/drag (divider 2 px `--accent`); focus (ring); collapsed (right pane 0, button to reopen); narrow (stacked).
- **Behaviour.** Pointer drag and arrow keys (step 16 px, Home/End jump to min/max). JS sets `el.style.setProperty('--right', n+'px')`. Width stored in `sessionStorage`.
- **Tokens.** `--hair`, `--accent`, min 280, max 480.

```html
<div class="split" id="split">
  <section class="split__a">...</section>
  <div class="split__bar" role="separator" aria-orientation="vertical" tabindex="0"
       aria-label="Resize details panel" aria-valuemin="280" aria-valuemax="480" aria-valuenow="340"></div>
  <aside class="split__b">...</aside>
</div>
```
```css
.split{display:grid;grid-template-columns:minmax(0,1fr) 6px var(--right,340px);min-height:0}
.split__bar{cursor:col-resize;background:linear-gradient(var(--hair),var(--hair)) center/1px 100% no-repeat}
.split__bar:hover,.split__bar:focus-visible,.split__bar[data-drag]{background:linear-gradient(var(--accent),var(--accent)) center/2px 100% no-repeat}
@media (max-width:1099px){.split{grid-template-columns:1fr}.split__bar{display:none}}
```
```js
// split.js (ES module, no inline code)
export function initSplit(root){
  const bar=root.querySelector('.split__bar');
  const set=n=>{n=Math.max(280,Math.min(480,n));root.style.setProperty('--right',n+'px');bar.setAttribute('aria-valuenow',String(n));};
  bar.addEventListener('keydown',e=>{const n=+bar.getAttribute('aria-valuenow');
    if(e.key==='ArrowLeft')set(n+16);else if(e.key==='ArrowRight')set(n-16);else if(e.key==='Home')set(480);else if(e.key==='End')set(280);});
  bar.addEventListener('pointerdown',e=>{bar.setPointerCapture(e.pointerId);bar.dataset.drag='';
    const move=ev=>set(root.getBoundingClientRect().right-ev.clientX);
    bar.addEventListener('pointermove',move);
    bar.addEventListener('pointerup',()=>{delete bar.dataset.drag;bar.removeEventListener('pointermove',move);},{once:true});});
}
```
`style.setProperty` is CSSOM and is allowed by `style-src 'self'`; the spec already states this.

### 3.15 Charts (SVG and CSS only)

All charts are drawn by `createElementNS` and `setAttribute`. No library. Common rules: `viewBox` fixed (for example `0 0 120 24`), `preserveAspectRatio="none"` for sparklines, `vector-effect="non-scaling-stroke"` so lines stay 1.5 px, colours through `currentColor` or CSS classes, a text alternative on the `<svg role="img" aria-label>`, and a hover/keyboard readout only on the larger charts.

**a) Sparkline (line).** 100 % x 24 px. Polyline stroke 1.5 `--accent`, area fill `--aw` (polygon), last-point dot r=2. Status variant changes the stroke class (`spark--warn`). Empty: dashed baseline and "No data yet". Missing samples create gaps (separate polylines), never zeros (a missing battery is not 0 %).

```html
<svg class="spark spark--warn" viewBox="0 0 120 24" preserveAspectRatio="none" role="img"
     aria-label="Battery, last 60 minutes: fell from 14 to 10 percent">
  <polygon class="spark__area" points="0,24 0,6 20,8 40,10 60,12 80,15 100,18 120,20 120,24"/>
  <polyline class="spark__line" points="0,6 20,8 40,10 60,12 80,15 100,18 120,20"/>
</svg>
```
```css
.spark{display:block;width:100%;height:24px;overflow:visible;color:var(--accent)}
.spark--warn{color:var(--amber)} .spark--bad{color:var(--coral)} .spark--ok{color:var(--mint)}
.spark__line{fill:none;stroke:currentColor;stroke-width:1.5;vector-effect:non-scaling-stroke;stroke-linejoin:round}
.spark__area{fill:currentColor;opacity:.14}
```

**b) Bar chart** (failed tries per 5 min, last 60 min; 12 bars). `<rect>` per bar, 2 px gap, height from data, `--coral` for tries and `--hair` baseline. Bars min height 1 px when value is 0 is wrong; zero shows no bar and a baseline tick.

**c) Sleep band chart** (Power, 7 days). 7 rows (days) x 24 hours, 12 px per row. Awake = `--mw`-tinted track, asleep = filled bar coloured by reason (battery coral, idle amber, lid soft, app violet), pause (rc not running) hatched with a `<pattern>`. Hover and keyboard focus on a bar show the event in the inspector.

**d) Gauge (battery, or ring).** Arc 270 degrees or a plain ring using `stroke-dasharray`. 56 x 56 px.

```html
<svg class="ring" viewBox="0 0 36 36" role="img" aria-label="Battery 10 percent, charging">
  <circle class="ring__track" cx="18" cy="18" r="15.915" pathLength="100"/>
  <circle class="ring__val ring__val--warn" cx="18" cy="18" r="15.915" pathLength="100" stroke-dasharray="10 90"/>
  <text class="ring__txt" x="18" y="21" text-anchor="middle">10%</text>
</svg>
```
```css
.ring{width:56px;height:56px;transform:rotate(-90deg)}
.ring__track{fill:none;stroke:var(--hair);stroke-width:3}
.ring__val{fill:none;stroke:var(--accent);stroke-width:3;stroke-linecap:round;transition:stroke-dasharray .3s}
.ring__val--warn{stroke:var(--amber)} .ring__val--bad{stroke:var(--coral)} .ring__val--ok{stroke:var(--mint)}
.ring__txt{transform:rotate(90deg);transform-origin:18px 18px;fill:var(--text);font:600 9px 'Instrument Sans',sans-serif}
```
`stroke-dasharray` is set with `setAttribute`, which is an attribute, not an inline style, so the CSP is satisfied. (`pathLength="100"` makes the dash lengths percentages.)

**e) Segmented usage bar** (like `RatioBar` in `Basics.kt`): flex row 3 to 6 px high of `<i>` children whose widths are set by `style.setProperty('--w', '40%')` on each and `flex:0 0 var(--w)`.

- **States (all charts).** loading (skeleton block), empty (baseline + text), error (text + Retry), stale (greyed with badge), tooltip readout on hover/focus.
- **A11y.** `role="img"` plus a label that states trend and last value; the same data is available in the inspector or a table for keyboard users. Do not rely on colour alone: bars in the sleep band have a different pattern per reason. Colours: use the status colours for lines and fills (graphics need 3:1: Graphite passes everywhere, Paper `--amber` 3.39 and `--mint` 3.43 on raised pass).

### 3.16 Timeline / event feed

- **Purpose.** What happened lately (phone connected, tunnel changed, rc paused, sleep). **Anatomy.** `<ol class="feed">`, item = time (mono 12, fixed 56 px, `--mute`) · marker (dot 8 px on a 2 px rail, colour by kind) · title (500) · detail (`--soft`) · optional chip · optional "Open" action.
- **States.** item: default · hover · focus · selected (opens inspector); feed: loading (5 skeleton items), empty ("Nothing has happened since the daemon started 2 h 14 m ago"), error, "new items" pill ("2 new", click to jump), stale.
- **Variants.** compact (one line, 24 px), detailed (two lines, 44 px), grouped by day with sticky day headings.
- **Tokens.** `--hair` rail, status colours for markers, `--t-body`.
- **A11y.** `<ol>` with `<time datetime>`; new items are added at the top and announced through the polite status region as a count only, not each item. Newest first, stated in the heading.
- Filters: kind chips (phones, tunnel, power, security) as toggle buttons with `aria-pressed`.

### 3.17 Stepper / checklist (diagnostic wizard)

- **Purpose.** The nine ordered checks. **Anatomy.** `<ol class="steps">`; item = index (11 mono) · state icon (24 px circle: check, triangle, cross, question, spinner) · title (500) · one-line explanation (`--soft`) · optional fix block (command snippet 3.20) · duration ("0.4 s").
- **States.** `pending` (grey ring, "Waiting"), `running` (spinner, `aria-busy`), `ok` (mint), `warn` (amber, row wash `--amw`), `fail` (coral, row wash `--cw`), `unknown` (question, "Could not tell"), `skipped` (after a first real failure, dimmed with the reason "Not run because step 5 failed"), `disabled`.
- **Variants.** compact (36 px rows, explanation shown on expand or on hover tooltip) and comfortable (56 px).
- **Behaviour.** Re-run button re-checks all or one step. The first non-ok step is auto-expanded and scrolled into view. Expanding is a `<button aria-expanded>` on the title.
- **Tokens.** `--mw --amw --cw --raised2`, `-ink` colours for icons and text, `--hair` connectors (a 1 px vertical line between circles).
- **A11y.** Each state icon has text, not just a glyph (`<span class="sr-only">Warning:</span>`); result summary is in a `role="status"` region ("Found the likely cause: step 5"). Icons are SVG from a `<symbol>` sprite, not the "✓ ! ?" characters of the mock-up (they render inconsistently and `▯` shows as a missing-glyph box in the Overview phone rows).

### 3.18 Copyable field (with copied feedback and masked reveal)

- **Purpose.** Show a value the user may need to paste (address, pairing code, command). **Anatomy.** label · read-only value (mono, `--sunken` bg, 1 px `--edge`, radius 8, 28/36 px) · trailing icon buttons: reveal (eye), copy. Hint line below when needed ("Copies the raw code, not a link").
- **States.** default · hover (border `--soft`) · focus (ring on the focused button) · masked (value `••••••••`, `aria-label` says hidden) · revealed (auto re-masks after 10 s with a countdown label) · copied (button label becomes "Copied" with a check for 1.6 s, `--mint-ink`, announced in the status region) · copy refused (button text "Select and press Ctrl C", value text is selected via `Selection`) · disabled (tunnel down: "No address yet") · loading (skeleton) · error.
- **Variants.** inline (inside a key-value row), block (full width), token (always masked unless the user explicitly reveals; **the real token is never rendered in the DOM until reveal** and is removed on re-mask or navigation).
- **Behaviour.** `navigator.clipboard.writeText` in a click handler; after 60 s of a sensitive copy the page overwrites the clipboard with an empty string (best effort, spec AC-2.5) and says so in the hint.
- **Tokens.** `--sunken --edge --mint-ink --t-body --r-ctl`.
- **A11y.** Value is `<output>` or `<code>` with `tabindex="0"` so keyboard users can select it; buttons have names ("Copy address", "Show token"); reveal is `aria-pressed`; masked state uses `aria-label="Token hidden"` and never puts the real value into `aria-label`.

```html
<div class="cf">
  <label class="cf__label" id="cf1-l">Address</label>
  <div class="cf__box">
    <code class="cf__val mono" tabindex="0" aria-labelledby="cf1-l">wss://solid-carry-aids.trycloudflare.com/v1</code>
    <button class="ibtn" type="button" data-copy="cf1" aria-label="Copy address">
      <svg class="i" aria-hidden="true"><use href="#i-copy"/></svg>
    </button>
  </div>
  <p class="cf__hint" id="cf1-h"></p>
</div>
```
```css
.cf__box{display:flex;align-items:center;gap:4px;height:var(--ctl-h);padding:0 4px 0 var(--s-3);
  background:var(--sunken);border:1px solid var(--edge);border-radius:var(--r-ctl)}
.cf__val{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.cf__box:has(.ibtn[data-copied]){border-color:var(--mint)}
.ibtn[data-copied]{color:var(--mint-ink)}
```
```js
// copy.js
export async function copy(btn,text,live){
  try{await navigator.clipboard.writeText(text);btn.dataset.copied='';live.textContent='Copied';
      setTimeout(()=>{delete btn.dataset.copied;live.textContent='';},1600);}
  catch{live.textContent='Copy was blocked. Select the text and press Ctrl C.';}
}
```

### 3.19 QR reveal panel with countdown ring

- **Purpose.** Show the pairing QR for 60 s, then hide (spec AC-2.1, 2.4).
- **Anatomy.** 360 x 360 panel. Hidden state: blurred placeholder pattern is **not** used (it would still be a QR); show an empty `--sunken` square with a lock icon, the text "Hidden. The code contains your access token", and the primary button "Show for 60 seconds". Shown state: QR canvas (white quiet zone 4 modules, black modules `#12151F`, always light background in both themes so scanners work), countdown ring (40 px, around the "Hide now" button or in the corner) with remaining seconds, address chip, "Hide now", "Copy code".
- **States.** hidden · revealing (spinner while `POST /api/pairing`) · shown (ring runs 60 -> 0) · expiring (last 10 s: ring turns amber, label says "Hides in 8 s") · expired/hidden by blur (tab loses focus, route change) with "Hidden because you left this tab" · stale (address changed: QR replaced by amber panel "Address changed, scan again" and a new code is requested) · may be out of date (stream disconnected: small amber chip over the corner) · tunnel down (no QR, text says why and what to run: `rc status`) · error.
- **Tokens.** `--sunken`, `--raised`, `--accent` ring, `--amber` last 10 s, QR colours fixed `#12151F`/`#FFFFFF`.
- **Behaviour.** The QR is drawn from the JSON matrix on a `<canvas>` with integer module size (floor(360 / (n + 8))), `image-rendering: pixelated`. Ring uses SVG `stroke-dashoffset` driven by `requestAnimationFrame` or a CSS animation of 60 s with `animation-duration` from a CSS variable. On hide, the canvas is cleared (`clearRect`) and the matrix variable is dropped.
- **A11y.** The QR itself cannot be read by a screen reader; the panel offers "Copy code" and "Enter code instead" as the alternative (matches the app's Enter code path). Countdown is not announced every second: announce "Code visible for 60 seconds" on show and "Code hidden" on hide, and "10 seconds left" once. Button toggles `aria-pressed`. Honour `prefers-reduced-motion` by stepping the ring once per second without easing.

```html
<section class="qr" aria-labelledby="qr-h" data-state="shown">
  <h2 id="qr-h" class="sr-only">Pairing code</h2>
  <canvas class="qr__cv" width="360" height="360" role="img"
          aria-label="Pairing QR code. Use Copy code if you cannot scan."></canvas>
  <div class="qr__bar">
    <svg class="cd" viewBox="0 0 36 36" aria-hidden="true">
      <circle class="cd__track" cx="18" cy="18" r="15.915" pathLength="100"/>
      <circle class="cd__val"   cx="18" cy="18" r="15.915" pathLength="100" stroke-dasharray="70 100"/>
    </svg>
    <span class="qr__t">Hides in <b>0:42</b></span>
    <button class="btn" type="button">Hide now</button>
    <button class="btn" type="button">Copy code</button>
  </div>
</section>
```
```css
.cd{width:36px;height:36px;transform:rotate(-90deg)}
.cd__track{fill:none;stroke:var(--hair);stroke-width:3}
.cd__val{fill:none;stroke:var(--accent);stroke-width:3;stroke-linecap:round}
.qr[data-warn] .cd__val{stroke:var(--amber)}
.qr__cv{display:block;width:360px;height:360px;image-rendering:pixelated;background:#fff;border-radius:var(--r-ctl);padding:0}
.qr[data-state="hidden"] .qr__cv,.qr[data-state="hidden"] .qr__bar{display:none}
```
JS updates `circle.setAttribute('stroke-dasharray', pct + ' 100')` once per second. No inline style needed.

### 3.20 Command snippet with copy

- **Purpose.** "You run this yourself" commands (`rc admin`, `powercfg /query ...`). **Anatomy.** optional caption ("You run this. The portal never runs it.") · `<pre><code>` block in `--sunken`, mono 12/13, prompt glyph `❯` (not selectable, `aria-hidden`), horizontal scroll (never wrap mid-token), copy button (3.18 behaviour), optional "Windows PowerShell" or "WSL" label chip.
- **States.** default · hover (copy button appears at full opacity) · focus · copied · multi-line (each line has its own copy) · disabled (not applicable here, e.g. "Needs a Windows machine") · long (scroll with fade at the right edge).
- **Variants.** inline (`<kbd>`-style, in sentences), block, dangerous (coral caption "This can lose unsaved work", no auto-focus on copy).
- **Tokens.** `--sunken --hair --accentHi` for the prompt, `--mono`.
- **A11y.** `<pre tabindex="0">` so a keyboard user can scroll long lines; copy button name includes the command's purpose.

### 3.21 Tooltip and info icon (accessible, no libraries)

- **Purpose.** Short explanations of complicated terms (tunnel, rotate token, keep awake, "blocked after 5 tries"). Requirement 2 of the user's feedback.
- **Anatomy.** Trigger = real focusable element: either the term itself with a dotted underline, or an info button `<button class="info" aria-describedby="tip-x">` (16 px glyph in a 24 x 24 hit area). Tooltip = `<span role="tooltip" id="tip-x" class="tip">` sibling, `position:absolute`, max width 280, padding 8 x 12, radius 8, `--raised2` bg, 1 px `--edge`, text 13, arrow optional.
- **Behaviour (WCAG 1.4.13).** Shows on `:hover` and `:focus-visible` of the trigger with a 300 ms delay on hover and none on focus; **hoverable** (pointer can move onto the tooltip without it closing: tooltip is a child of the wrapper and the wrapper has `:hover`); **dismissable** with Esc without moving focus (JS sets `data-dismissed`); **persistent** until the pointer or focus leaves. Pure CSS handles show/hide; 15 lines of JS handle Esc and edge flipping.
- **Rich content.** For more than two sentences or a link ("Learn more"), use the **popover** (3.22) opened by click, not a tooltip.
- **States.** hidden · visible · dismissed · flipped (top, bottom, left) · disabled-control tooltip (explains why the control is off: the trigger is a wrapper `<span tabindex="0">` because disabled buttons receive no focus).
- **Tokens.** `--raised2 --edge --text --t-body --r-ctl --s-2 --s-3`.
- **A11y.** `aria-describedby` points to the tooltip (description, not name). Info icon button has `aria-label="What is a tunnel?"`. Tooltip text is also available in the glossary page/drawer, so it is not the only place information lives. Never put essential instructions only in a tooltip. Touch: tap on the info button opens it as a popover.

```html
<span class="tipwrap">
  <button class="info" type="button" aria-label="What is a tunnel?" aria-describedby="tip-tunnel">
    <svg class="i" aria-hidden="true"><use href="#i-info"/></svg>
  </button>
  <span class="tip" id="tip-tunnel" role="tooltip">
    The tunnel is the public address your phone uses to reach this computer. It changes when Cloudflare drops it or the computer restarts.
  </span>
</span>
```
```css
.tipwrap{position:relative;display:inline-flex}
.info{width:24px;height:24px;display:grid;place-items:center;border:0;border-radius:50%;background:none;color:var(--soft);cursor:help}
.info:hover{color:var(--text);background:var(--raised2)}
.tip{position:absolute;z-index:50;left:50%;bottom:calc(100% + 6px);transform:translateX(-50%);width:max-content;max-width:280px;
  padding:8px 12px;border:1px solid var(--edge);border-radius:var(--r-ctl);background:var(--raised2);color:var(--text);
  font-size:13px;line-height:1.45;opacity:0;visibility:hidden;pointer-events:none;transition:opacity .12s .3s,visibility 0s .42s}
.tipwrap:hover .tip,.tipwrap:focus-within .tip{opacity:1;visibility:visible;pointer-events:auto;transition-delay:.3s,.3s}
.tipwrap:focus-within .tip{transition-delay:0s}
.tipwrap[data-dismissed] .tip{opacity:0;visibility:hidden}
.tipwrap[data-pos="bottom"] .tip{bottom:auto;top:calc(100% + 6px)}
.tipwrap[data-pos="left"]  .tip{left:auto;right:0;transform:none}
```
```js
// tooltips.js: Esc dismiss, reset on leave, flip if clipped
export function initTips(root=document){
  root.addEventListener('keydown',e=>{if(e.key==='Escape'){const w=document.activeElement?.closest('.tipwrap');if(w)w.dataset.dismissed='';}});
  root.addEventListener('pointerout',e=>{const w=e.target.closest?.('.tipwrap');if(w&&!w.contains(e.relatedTarget))delete w.dataset.dismissed;});
  root.addEventListener('focusout',e=>{delete e.target.closest?.('.tipwrap')?.dataset.dismissed;});
  root.addEventListener('pointerover',e=>{const w=e.target.closest?.('.tipwrap');if(!w)return;
    const r=w.querySelector('.tip').getBoundingClientRect();
    w.dataset.pos=r.top<8?'bottom':r.left<8||r.right>innerWidth-8?'left':'';});
}
```
Writing guideline for tooltips: one sentence, plain words, define the term and say the consequence. Examples are listed in the glossary table in 3.21a.

**3.21a Terms that need a tooltip (starter list).** Tunnel, tunnel address changed, keep awake / lid-close protection, powercfg, critical battery, rotate token (and what is not reset), blocked address (5 tries, 1 hour), alarm (50 tries in an hour), session (30 min idle), launch code (60 s, once), stale data, "paused" (rc was not running), loopback / "only this computer".

### 3.22 Popover

- **Purpose.** Click-opened rich content: glossary entry with a link, column chooser, theme and density menu, filter. Can contain interactive elements.
- **Anatomy.** Trigger button (`aria-expanded`, `aria-controls`) + panel `--raised` 1 px `--edge`, radius 12, padding 12, shadow none (use border), max width 360. Use the platform `popover` attribute (`<div popover id="p1">` and `<button popovertarget="p1">`): it gives light dismiss, Esc, top-layer and focus return with no JS in Chrome 114+, Firefox 125+, Safari 17+. Fallback for older browsers: the same markup with a 20-line module that toggles `hidden`.
- **States.** closed · open · loading content · error. **A11y.** Esc and outside click close; focus returns to the trigger; panel gets `role="dialog"` only if it traps focus (it should not; use `role="group"` with `aria-labelledby`); menus inside use `role="menu"` only when arrow-key behaviour is implemented, otherwise plain buttons.
- **Tokens.** `--raised --edge --r-card --pad-card`.

### 3.23 Confirm dialog with typed confirmation

- **Purpose.** Dangerous actions: Rotate token (disconnects every phone), turn lid protection off, later restart daemon. The spec requires a server `confirmId` as well (`POST /api/confirm`); the dialog gets it only after the user confirms.
- **Anatomy.** native `<dialog>` opened with `showModal()` (gives focus trap, `Esc`, inert background, top layer). Title (17/600) · consequence list ("All 1 connected phone will disconnect", "You scan a new code on each phone", "Not reset: tunnel address, your session") · typed confirmation field ("Type **rotate** to continue", compare lower-case, trimmed) · buttons: Cancel (default focus) and the danger button (disabled until text matches). 480 px wide, radius 16, `--scrim` backdrop.
- **States.** open · typed-mismatch (danger button disabled, hint "Type the word rotate exactly") · typed-match (enabled) · submitting (button spinner, dialog cannot close by Esc) · error (inline `role="alert"`, buttons re-enabled; old token still valid, says so) · success (closes, toast 3.27, focus returns to the trigger).
- **Variants.** simple (no typing, for reversible things like "Hide"), typed (irreversible), with checkbox "I understand".
- **Tokens.** `--raised --edge --scrim --cw --coral-ink --r-sheet`.
- **A11y.** `aria-labelledby` and `aria-describedby` on the dialog; initial focus on Cancel (the safe choice); typed input has a visible label and `autocomplete="off"`; do not use `aria-live` on the input. Danger button text names the action ("Rotate token and disconnect 1 phone"), never just "OK".

```html
<dialog class="dlg" id="rot" aria-labelledby="rot-h" aria-describedby="rot-d">
  <form method="dialog" class="dlg__in">
    <h2 id="rot-h">Rotate the token?</h2>
    <p id="rot-d">Every connected phone disconnects. You pair each phone again afterwards.</p>
    <ul class="dlg__list"><li>1 phone will disconnect now.</li><li>The tunnel address stays the same.</li></ul>
    <label class="fld"><span>Type <b class="mono">rotate</b> to continue</span>
      <input class="inp" id="rot-i" autocomplete="off" spellcheck="false"></label>
    <div class="dlg__act">
      <button class="btn" value="cancel" autofocus>Cancel</button>
      <button class="btn btn--danger" id="rot-go" value="go" disabled>Rotate token and disconnect 1 phone</button>
    </div>
  </form>
</dialog>
```
```css
.dlg{width:480px;max-width:calc(100vw - 32px);padding:0;border:1px solid var(--edge);border-radius:var(--r-sheet);background:var(--raised);color:var(--text)}
.dlg::backdrop{background:var(--scrim)}
.dlg__in{padding:var(--s-5);display:grid;gap:var(--s-3)}
.dlg__act{display:flex;gap:var(--s-2);justify-content:flex-end}
.btn--danger{background:var(--cw);color:var(--coral-ink);border-color:var(--coral)}
.btn--danger:disabled{opacity:.45;cursor:not-allowed}
```
```js
const i=document.getElementById('rot-i'), go=document.getElementById('rot-go');
i.addEventListener('input',()=>{go.disabled=i.value.trim().toLowerCase()!=='rotate';});
```

### 3.24 Toast

- **Purpose.** Short confirmation or non-blocking error ("Copied", "Token rotated, 1 phone disconnected", "Could not save"). **Anatomy.** 360 px max, bottom-left above the footer (so it does not cover the inspector), icon + one line + optional action ("Undo", "Retry") + close. Auto-dismiss 4 s for success, 8 s for info, **errors stay** until dismissed. Pausing on hover and focus.
- **States.** entering · visible · paused · leaving; queue shows at most 3, older ones collapse into "+2 more".
- **Variants.** success (mint), info (accent), warn (amber), error (coral).
- **Tokens.** `--raised2 --edge --*-ink --r-ctl`.
- **A11y.** Container `role="region" aria-label="Notifications"`; success/info use `role="status"`, errors use `role="alert"`. Close button 28 px. Never the only place where an error is shown: the failing component also shows its own inline error.

### 3.25 Banner / alert (info, warn, danger)

- **Purpose.** Page- or card-level message that stays. Examples: "The address changed. A phone paired before 11:05 uses the old one." (warn), "Alarm raised: 50 wrong tries in the last hour" (danger), "This page opens only from this computer" (info).
- **Anatomy.** 40 px min height, icon 16, title (500) + text (`--soft` on wash passes: 5.0 to 6.4:1), actions at the right (button, link), close (optional, not for danger).
- **States.** static · with action · collapsed to one line · dismissed (stored only for the session) · loading action.
- **Variants.** `info` (`--aw`), `warn` (`--amw`), `danger` (`--cw`), `success` (`--mw`); `banner--sticky` for the disconnected state (3.33).
- **Tokens.** wash bg; title and icon in `-ink` colours; body text `--text` or `--soft`; border 1 px of the status colour at 30 % alpha for Paper (washes at 10 to 12 % are almost invisible on white).
- **A11y.** `role="alert"` only for new danger; `role="status"` for warn and info; icon has text label ("Warning").

### 3.26 Tabs and segmented control

- **Tabs.** In-page sub navigation (Phones / Addresses / Blocked; Events / Timeline). Anatomy: `role="tablist"`, tabs `role="tab"`, 36 px high, 2 px underline in `--accent` (not a filled pill, so it differs from the rail), panel `role="tabpanel"`. States: default (`--soft`), hover (`--text`), focus-visible (ring), selected (`--text` + underline, `aria-selected`), disabled. Keyboard: Left/Right (roving tabindex), Home/End, Tab goes into the panel. Based on `ScrollTabs` in the app (`Tabs.kt`).
- **Segmented control.** 2 to 4 mutually exclusive options that change a view (Graphite / Paper / System, Comfortable / Compact, 1 h / 24 h / 7 d). Anatomy: group `role="radiogroup"` with real `<input type="radio">` visually hidden and `<label>` as the segment; track `--raised2`, selected segment `--raised` with a 1 px `--edge` and `--text`; height `--ctl-h`; radius `--r-ctl`; mirrors `Segmented` in `Controls.kt`. States: default, hover, focus-visible (ring on the label via `:has(:focus-visible)` or sibling selector), selected, disabled.
- **Tokens.** `--raised2 --raised --edge --accent --soft --text`.
- **A11y.** Radio semantics give arrow keys free. Theme and density choices apply immediately and are announced by the status region.

### 3.27 Toggle switch

- **Purpose.** On/off setting that takes effect now (Close-lid protection). **Anatomy.** `<button role="switch" aria-checked>` or `<input type="checkbox" role="switch">`; track 40 x 24 (compact) / 46 x 28 (comfortable, same as the app's `RcSwitch`), thumb 18 / 22; label to the left, description under it.
- **States.** off (track `--edge`... actually `--raised2` with `--edge` border) · on (`--accent` track, white thumb) · hover · focus-visible · disabled (with tooltip why, for example "Keep awake is not supported here") · **pending** (spinner thumb, `aria-busy`, switch keeps old value until the daemon confirms) · error (reverts, inline message) · **needs confirm** (turning lid protection **off** opens the confirm dialog 3.23 first).
- **Tokens.** `--accent --raised2 --edge --on-accent`. The mock-up toggle is a `div` with only the "on" look; the off state, label link and keyboard support are missing.
- **A11y.** Name and description via `aria-labelledby`/`aria-describedby`; the state is also written in words next to it ("On: closing the lid does nothing"), because a switch alone is ambiguous. Thumb-to-track contrast: white on `--accent` 3.2:1 (passes the 3:1 for UI parts in Graphite; 5.0:1 in Paper).

### 3.28 Empty state

- **Purpose.** Say why there is nothing and what to do. **Anatomy.** icon (24, `--mute`), title (15/600), one-sentence reason (`--soft`), optional action. Sits inside the component's own box (a table body, a feed, a chart) at its normal height so layout does not jump.
- **Variants.** *first-run* ("No phone has connected since the daemon started. Pair a phone."), *filtered* ("No rows match 'wlan'. Clear filter."), *good-news* ("No failed sign-ins in the last hour", mint check; this is a result, not an absence), *unavailable* ("Power log is not available here: PowerShell was not found. See the fix").
- **States.** same as a normal content area. **Tokens.** `--mute --soft --text`. Mirrors `EmptyState` in `Basics.kt`.
- **A11y.** Not in a live region on first render; when a filter makes a table empty, announce "0 results" in the status region.

### 3.29 Skeleton loader

- **Purpose.** Show layout while data loads (spec: never show "0%" while loading). **Anatomy.** blocks with the final component's size: text line 12 px high, value 26 px, chip 20 x 56, sparkline 24, table rows `--row-h`. Colour `--raised2`, shimmer gradient over it.
- **States.** loading · loaded (swap with real content, no layout shift) · timed out after 10 s (turns into the error state, not a spinner forever).
- **A11y.** Container `aria-busy="true"`; skeleton elements `aria-hidden`; an `sr-only` "Loading phones" text in the region. Shimmer disabled under `prefers-reduced-motion`.

```css
.sk{display:block;height:12px;border-radius:6px;background:var(--raised2)}
@media (prefers-reduced-motion:no-preference){
  .sk{background:linear-gradient(90deg,var(--raised2) 0,var(--hair) 50%,var(--raised2) 100%) 0/200% 100%;animation:sk 1.4s linear infinite}
  @keyframes sk{to{background-position:-200% 0}}}
.sk--stat{height:26px;width:72px} .sk--chip{height:20px;width:56px;border-radius:6px} .sk--spark{height:24px;width:100%}
```

### 3.30 Search and filter bar

- **Purpose.** Filter tables and feeds. **Anatomy.** search input (28/36 px, magnifier, clear button, `Ctrl F` hint is not used so the browser find stays; use `/` to focus) · filter chips as toggle buttons (`aria-pressed`) e.g. "Reason: battery, idle" · "Clear all" link · result count.
- **States.** empty · typing (150 ms debounce) · active (chips filled `--aw`) · no results (empty state) · error.
- **A11y.** `role="search"`, visible label or `aria-label`, result count in the status region ("5 of 23 events"). Filter state kept in the URL hash (`#/power?reason=battery`), which never contains secrets.
- **Tokens.** `--sunken --edge --aw --accent-ink`.

### 3.31 Stale-data badge

- **Purpose.** Show that what you see is old (spec AC-0.6, "as of hh:mm:ss"). **Anatomy.** chip with a clock icon: "As of 14:22:07" (neutral) -> "Stale, 2 min old" (amber) -> "Not updating" (coral) as age passes 1x, 2x, 5x the refresh period. Values underneath go `--mute` and keep their numbers.
- **Placement.** Health strip right end (global) and on each card header whose source failed. Battery says "Read 4 min ago" when older than 60 s (AC-1.7).
- **States.** fresh (hidden, only the live dot shows) · stale · very stale · refreshing (spinner) · error.
- **A11y.** Text, not colour. Time is a `<time datetime>`; changes between levels announce once.
- **Tokens.** `--raised2 --soft --amber-ink --coral-ink --amw --cw`.

### 3.32 Live indicator and connection state

- **Purpose.** Tells if the SSE stream is alive. **Anatomy.** dot (3.6) + text: "Live" (accent pulse) · "Reconnecting" (amber, 3 dots) · "Offline" (coral). Click opens a popover with last event time, reconnect attempts, and a "Reconnect now" button.
- **A11y.** `role="status"`; text changes announced once. Watchdog (35 s) drives it (spec).

### 3.33 Disconnected overlay and banner

- **Purpose.** When the daemon is not reachable or the session ended (spec AC-0.7).
- **Anatomy.** Two levels. (1) **Banner** (3.25 sticky, under the health strip) "Disconnected from the daemon. Showing data from 14:22:07. Retrying in 8 s" + "Retry now"; the page stays usable but all values are `--mute`, write buttons are disabled with tooltip "Needs a connection". (2) **Overlay** only when the session is gone: full-content-area scrim, centred panel "Session ended. Run `rc admin` on this computer" with a command snippet (3.20) and the launch-code steps, same content as the Sign-in screen. The page behind is `inert`.
- **States.** reconnecting (spinner, countdown) · reconnected (banner turns mint for 3 s, then disappears, toast "Reconnected") · session ended · daemon stopped ("Is rc running? Try `rc status`, then `rc supervise`").
- **Tokens.** `--cw --coral-ink --scrim --raised`.
- **A11y.** Banner `role="alert"` on first appearance; overlay is a modal `<dialog>`; focus goes to the command copy button; Esc does nothing (it is not dismissible, it is a state).

### 3.34 Command palette (Ctrl+K)

- **Purpose.** Jump to a page or run a safe action without the mouse: go to Overview / Pair / Connection / Power / Diagnose, "Copy tunnel address", "Show pairing code", "Run diagnosis", "Switch theme", "Compact density", "Open glossary". Read-only or navigational only; dangerous actions open their confirm dialog, they never run directly.
- **Anatomy.** `<dialog>` 560 px wide, top-aligned 15 % from the top, radius 16. Input (40 px, autofocus) · results list `role="listbox"` with groups (Go to, Actions, Help) · each option 36 px: icon, label (match highlighted with `<mark>` created by `createElement`), hint (shortcut `G O`), · footer hints "Up Down to move, Enter to run, Esc to close".
- **States.** empty query (recent and suggested) · results · no results ("Nothing matches 'xyz'") · disabled action (greyed with reason) · running action (spinner then toast).
- **Behaviour.** `Ctrl K` and `Cmd K` open; `/` opens it focused on search; fuzzy match is a plain subsequence score in 25 lines of JS; commands are a static array in a module (no `eval`).
- **Tokens.** `--raised --edge --scrim --aw` (active option) `--soft`.
- **A11y.** Combobox pattern: input `role="combobox" aria-expanded aria-controls aria-activedescendant`, list `role="listbox"`, options `role="option" aria-selected`. Arrow keys move, Enter runs, Esc closes and returns focus to the previous element. The count of results is announced.

```html
<dialog class="pal" id="pal" aria-label="Command palette">
  <div class="pal__in">
    <input class="pal__q" role="combobox" aria-expanded="true" aria-controls="pal-l" aria-activedescendant="pal-o1"
           placeholder="Type a command or page" autocomplete="off" spellcheck="false">
    <ul class="pal__l" id="pal-l" role="listbox">
      <li id="pal-o1" role="option" aria-selected="true" class="pal__o">Go to Overview <kbd>G O</kbd></li>
    </ul>
    <p class="pal__f">Up and Down to move, Enter to run, Esc to close</p>
  </div>
</dialog>
```
```css
.pal{width:560px;max-width:calc(100vw - 32px);margin:15vh auto 0;padding:0;border:1px solid var(--edge);border-radius:var(--r-sheet);background:var(--raised);color:var(--text)}
.pal::backdrop{background:var(--scrim)}
.pal__q{width:100%;height:44px;padding:0 var(--s-4);border:0;border-bottom:1px solid var(--hair);background:none;color:var(--text);font:inherit;outline:none}
.pal__q:focus-visible{box-shadow:inset 0 -2px 0 var(--focus)}
.pal__o{display:flex;justify-content:space-between;align-items:center;height:36px;padding:0 var(--s-4)}
.pal__o[aria-selected="true"]{background:var(--aw);color:var(--accent-ink)}
```

### 3.35 Supporting primitives (short)

| Primitive | Spec |
|---|---|
| **Button** | heights `--ctl-h`, radius 8, 13/500. `primary` (`--btn` fill, `--on-accent` text), `secondary` (`--raised2`, `--edge` border), `ghost` (transparent), `danger` (`--cw`, `--coral-ink`, `--coral` border), `link`. States: hover (+4 % luminance), active (pressed 1 px), focus-visible ring, disabled, loading (spinner replaces label width-stable, `aria-busy`, still focusable). |
| **Icon button** | 28 or 32 square hit area, 16 px icon, `aria-label` required, tooltip. |
| **Key hint `<kbd>`** | 11/500 mono, `--raised2`, 1 px `--edge`, radius 6, padding 0 6. |
| **Input / select** | `--sunken` bg, 1 px `--edge`, radius 8, focus ring, error border `--coral` + message. |
| **Icon sprite** | one `<svg hidden>` with `<symbol>` set inside `index.html`, used with `<use href="#i-x">`; no external image, no icon font (CSP `img-src` allows data/blob only; same-document `use` is fine). |
| **`.sr-only`** | `position:absolute;width:1px;height:1px;overflow:hidden;clip:rect(0 0 0 0);white-space:nowrap` |

### 3.36 Component tokens at a glance

| Component | Surface | Text | Border | Accent / status | Size |
|---|---|---|---|---|---|
| Shell, rail, top bar | `--sunken` | `--soft` / `--text` | `--hair` | `--aw` + `--accent-ink` (active) | 48 / 40 / 28 / rail 56-216 |
| Card | `--raised` | `--text`, `--soft` | `--hair` | status edge only | radius 12, pad 12/16 |
| Table | `--raised` | `--text`, head `--soft` | `--hair` | selected `--aw` | row 32/44 |
| Chip | `*w` wash | `*-ink` | none | by variant | 18-24 |
| Input, copyable | `--sunken` | `--text` | `--edge` | focus `--focus` | 28/36 |
| Dialog, palette | `--raised` | `--text` | `--edge` | danger `--cw` | radius 16 |
| Tooltip, toast | `--raised2` | `--text` | `--edge` | none | max 280 / 360 |
| Charts | transparent | `--mute` axis | `--hair` | status stroke | spark 24, ring 56 |

---

## 4. Wireframes (1280 x 800, compact density)

Legend: `[chip]` status chip · `(i)` info tooltip · `*` live dot · `[ Button ]` · `|` panel edge. Rail is collapsed (icons) at 1280. Content width 904 + inspector 320.

### 4.1 Overview

```
+--+---------------------------------------------------------------------------+
|rc| Admin · ACCTHNLTW0603-Raj-Gupta…           [ Search or Ctrl K ]  [Theme] [?]|
|  +---------------------------------------------------------------------------+
|[]| [* Phones can connect] [Daemon ok 2h14m] [Tunnel ok solid-carry-aids]       |
|[]| [Awake: protected] [Battery 10% low] [Phones 1] [Guard quiet]   Live 14:22:07|
|[]+--------------------------------------------------------+------------------+
|[]| Overview   Verdict: all good except battery  [Why can't my phone connect?]   |
|[]|                                                        | INSPECTOR        |
|[]| +---------+ +---------+ +---------+ +---------+        | Phone · 49.36.x.x |
|  | |Daemon   | |Tunnel(i)| |Keep     | |Battery  |        | * Connected      |
|  | |2h 14m   | |solid-   | |awake(i) | |10%  low |        | Since 14:10       |
|  | |v0.1.0   | |carry…   | |Protected| |charging |        | Last seen now     |
|  | |~~spark~~| |~~~~~~~~~| |lid: none| |~~spark~~|        | Address 49.36.x.x |
|  | +---------+ +---------+ +---------+ +---------+        | Connected 12 min  |
|  |                                                        | ---------------- |
|  | Phones (1)                      Search      | Recent   | [ Disconnect ]    |
|  | * | Phone | Address    | Since | Last seen  | * 14:10  | [ Copy address ]  |
|  | * | Phone | 49.36.x.x  | 14:10 | just now ▸ |   Phone connected          |
|  | (empty row: "Pair another phone")  [ Pair ]   | 11:05  Tunnel changed 3 h ago|
|  |                                              | 10:58  rc paused 53 min      |
|  | Guard (i) last hour | Address history (i)    |   (computer asleep)          |
|  | 0 failed  ▁▁▁▁▁▁▁▁▁▁▁▁| ● solid-carry-aids now| 10:58  Sleep: critical battery|
|  | blocked: none quiet | ○ workflow-sleeping…   | 10:02  Daemon started        |
|  |                     | ○ preservation-holiday |                               |
+--+--------------------------------------------------------+------------------+
| rc 0.1.0 · up 2 h 14 m · session ends 29:41 · stream live · localhost only    |
+-------------------------------------------------------------------------------+
```
Nothing selected: the inspector shows "Next step" (amber "Keep the charger plugged in"), the three most important facts, and a link to the glossary. The two bottom cards (Guard, Address history) fill the space that was a 194 px void.

### 4.2 Pair a phone

```
+--+------------------------------------------------------------------------------+
|  | health strip (same on every page)                                             |
|  +--------------------------------------------------------+---------------------+
|  | Pair a phone     Scan with the Remote Control app.  [Rotate token…]            |
|  | [! The address changed. A phone paired before 11:05 uses the old one. Scan]    |
|  | +--------------------------+  +---------------------------------------+ | RIGHT |
|  | |  QR 360 x 360            |  | On your phone                          | |Danger |
|  | |  (or hidden panel:       |  | (1) Open Remote Control                | |zone   |
|  | |   lock, "Show for 60 s") |  |     Install the app first.             | |Rotate |
|  | |                          |  | (2) Settings > Scan a new pairing code | |token  |
|  | |                          |  |     or Enter code, paste Copy code     | |(i)    |
|  | | (ring 0:42) [Hide now]   |  | (3) Point the camera at this screen    | |What is|
|  | | [Copy code]              |  |     Phone appears under Connection     | |in the |
|  | +--------------------------+  +---------------------------------------+ |code   |
|  |  Computer  ACCTHNLTW0603-Raj-Gupta   [copy]                                |       |
|  |  Address   wss://solid-carry-aids.trycloudflare.com/v1   [copy]            | Clip- |
|  |  Token     hidden (only inside the code)  [Reveal]                         | board |
|  |  Waiting for a phone…  * (live)   Last phone seen 14:10 at 49.36.x.x       | note  |
|  |  Address history:  ● solid-carry-aids (now)   ○ workflow-sleeping-ending   |       |
+--+--------------------------------------------------------+---------------------+
```

### 4.3 Connection

```
|  | Connection    [Phones][Addresses][Blocked]       Filter: [____]  [Pair a phone]|
|  | +---------------------------------------------------+ +--------------------+  |
|  | | Phones connected now (1)  updates live            | | Guard (i)           |  |
|  | | ● Phone  | Address   | Connected    | Last seen   | | Failed tries 0      |  |
|  | | * Phone  | 49.36.x.x | 14:10 (12 m) | just now  ▸ | | ▁▁▁▁▁▁▁▁▁▁▁▁ 60 min |  |
|  | |   expanded: first seen 11:20 · client app version…| | Blocked: none       |  |
|  | +---------------------------------------------------+ | Alarm: [quiet]      |  |
|  | Tunnel addresses (newest first)                       | 5 tries = 1 h block |  |
|  | [current] solid-carry-aids        today 11:05         | 50 in 1 h = alarm   |  |
|  | [replaced] workflow-sleeping-ending  yesterday 19:40  +--------------------+  |
|  | [replaced] preservation-holiday-subs 26 Dec 07:12     | Blocked addresses   |  |
|  | The address changes when Cloudflare drops the tunnel…  | none (empty good)   |  |
|  +---------------------------------------------------+----------------------------+
|  | INSPECTOR (selected phone): details, [Disconnect], last address vs current       |
```
The fake "If someone were guessing" example card is removed; its job is done by the empty state with the rule text.

### 4.4 Power

```
|  | Power   Keep awake and sleep history                         [Copy diagnosis]  |
|  | +----------------+ +----------------+ +---------------------------------------+|
|  | | Keep awake [ok]| | Battery  [low] | | Sleep and wake, last 7 days (i)       ||
|  | | Close-lid prot.| |  (ring 10%)    | | Mon ▇▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁▁           ||
|  | | [●  on ] (i)   | | charging       | | Sun ▁▁▁▁▇▇▁▁ ...  (bars coloured by  ||
|  | | Method powercfg| | ▂▃▃▂▂▂▁ 24 h   | |  reason: battery, idle, app)         ||
|  | | Lid close:     | | Read just now  | | 3 of last 5 sleeps were not the lid.  ||
|  | |  does nothing  | | You run this:  | +---------------------------------------+|
|  | |                | | [❯ powercfg /query SCHEME_CURRENT SUB_BATTERY [Copy]]    |
|  | +----------------+ +----------------+                                         |
|  | Events   Reason: [All][battery][idle][application]   [____ filter]              |
|  | When         | Event        | Reason            | Length | rc paused            |
|  | Today 21:23  | Woke up      | wake              | 55 min | yes ▸                |
|  | Today 20:28  | Went to sleep| [battery]         |        |                      |
|  | 27 Dec 01:32 | Went to sleep| [application]     |        |                      |
|  | 26 Dec 02:00 | Went to sleep| [battery]         |        |                      |
|  | 25 Dec 17:30 | Went to sleep| [idle]            |        |                      |
|  +----------------------------------------------------+---------------------------+
|  | INSPECTOR: selected sleep: reason in words, copy-paste commands, "Lid protection cannot stop this" |
```

### 4.5 Diagnose

```
|  | Why can't my phone connect?  [Run again]  last run 14:22:07 (took 1.9 s)       |
|  | +------------------------------------------------+ +--------------------------+|
|  | | Checks (stop at first real problem)            | | RESULT (sticky)          ||
|  | | 1 ✓ Daemon is running           v0.1.0, 2h14m  | | [!] Likely cause         ||
|  | | 2 ✓ A tunnel exists             solid-carry…   | | The tunnel address       ||
|  | | 3 ✓ Tunnel answers              reachable      | | changed since your phone ||
|  | | 4 ✓ Address resolves            public DNS     | | last connected.          ||
|  | | 5 ! Address changed since a phone connected    | | Phone last used          ||
|  | |     last used workflow-sleeping-ending         | | workflow-sleeping-ending ||
|  | |     now solid-carry-aids                       | | Now: solid-carry-aids    ||
|  | |     Fix: Open Pair a phone, scan new code      | | [ Scan again on Pair ]   ||
|  | | 6 ✓ No token problems           0 tries/1 h    | | ------------------------ ||
|  | | 7 ✓ Keep-awake is on            lid: nothing   | | Also found:              ||
|  | | 8 ! Battery is low              10%, charging  | |  Battery is low (8)      ||
|  | | 9 ? Recent sleep   20:28 to 21:23 asleep       | |  Recent sleep (9)        ||
|  | +------------------------------------------------+ | ------------------------ ||
|  |  This runs on the computer. It cannot see that the | Cannot detect: computer   ||
|  |  computer is asleep right now. (i)                 | asleep now (i)            ||
```
All nine rows at 36 px plus one expanded fix fit in 400 px; the result card is sticky so it stays visible while the user reads step 8 and 9. The checklist is 7 of 12 columns; no fixed 900 px column.

### 4.6 Sign-in

```
+------------------------------------------------------------------------------+
|                                                              [Graphite|Paper|System] |
|        +--------------------------------------------------------------+      |
|        | [rc]  Session ended                         This page (i)    |      |
|        | For safety this page signs out after 30 min   Opens only from |      |
|        | without use.                                  this computer   |      |
|        | +-------------------------------+            Not reachable    |      |
|        | | ❯ rc admin             [Copy] |            through the tunnel |      |
|        | +-------------------------------+            or from a phone  |      |
|        | [i] Sign-in code works once, expires in 60 s                   |      |
|        | 1 Open a terminal on this computer.                            |      |
|        | 2 Run the command. It opens this page and signs you in.        |      |
|        | 3 Browser did not open? Copy the link it prints.   [link field]|      |
|        | rc 0.1.0 · Status: daemon reachable (yes)                      |      |
|        +--------------------------------------------------------------+      |
+------------------------------------------------------------------------------+
```
The sign-in screen has no rail, no health strip (not signed in), width 720 px. If the daemon is not reachable it shows the offline help text from the spec (`rc status`, `rc supervise`).

---

## 5. Visual problems in the current HTML

### 5.1 Structure, alignment, targets, focus, truncation, responsiveness

| # | Where | Problem | Evidence | Fix |
|---|---|---|---|---|
| 1 | All 8 files | `body{width:1280px}`. Page does not respond; at 1536 or 1920 the content hugs the left; at < 1280 it scrolls sideways. | CSS | `min-width:900px`, grid shell, max content 1680. |
| 2 | Diagnose | `.wrap{width:900px}` plus padding makes a 980 px column: 300 px (23 %) empty on the right at 1280. | CSS, screenshot | Two-column layout, section 4.5. |
| 3 | Pair, Power | Fixed left column `420px` / `400px`. At 1100 the right column shrinks to 600 / 560 px; at 900 it collapses to about 380 px. | CSS `grid-template-columns` | `minmax()` with 12 columns and stacking below 1100. |
| 4 | A | Sidebar fixed 236 px, no collapse. | CSS | 56/216 rail. |
| 5 | A | Computer name wraps inside the logo block and breaks after "Raj-" ("ACCTHNLTW0603-Raj-" / "Gupta"). | screenshot | Single line, ellipsis, full text in tooltip. |
| 6 | A | Tunnel host breaks mid-word ("tryclo" / "udflare.com") because of `word-break:break-all`. | screenshot | Break only at dots: put `<wbr>` after "." with `createElement('wbr')`, or show the short name and `.trycloudflare.com` suffix in `--mute`. Tooltip has the full address. |
| 7 | A | The phone avatar `▯` (U+25AF) renders as an empty box glyph in the font stack; it looks like a missing glyph. | screenshot | SVG icon from the sprite. |
| 8 | A | Nav badge `Connection 1` is amber, which the app uses for "needs you". One connected phone is not a warning. | CSS `.nav em` | Badge only for problems; show phone count in the health strip. |
| 9 | A, B | The theme toggle is a button labelled "Graphite / Paper" that cycles two states. The app has three (graphite, paper, system). | Tokens `ThemePref` | Segmented control with System. |
| 10 | All | Navigation tabs and the sidebar items are `<div class="tab">`, not links. They cannot be focused or opened with the keyboard and have no `aria-current`. | HTML | `<a href="#/x" aria-current>`. |
| 11 | Power | Toggle is a `div.tgl` with only the "on" look, 46 x 28 px, no label association, no off state, no keyboard. | HTML | 3.27. |
| 12 | All | No `:focus-visible` rules anywhere. Buttons rely on the browser default ring on a dark background with `border:0` (the primary buttons), which is inconsistent. | CSS (no match) | Global ring (section 3.0). |
| 13 | A, B | "Connection →" and "Power →" links are 13 px text with no padding: about 19 px high. WCAG 2.2 target size is 24 px. | CSS `h3 a` | `padding:4px 6px; min-height:24px`. |
| 14 | Power, Sign-in | Copy button `padding:5px 11px; font 13px` is about 30 px high, 52 px wide. Passes 24 px but not the 32 px proposed hit area. | CSS | `--ctl-h` 28 with 32 hit area. |
| 15 | All | Theme button `padding:6px 12px` about 31 px: fine, but the label is 13 px in `--soft` on `--raised`. | CSS | OK once contrast tokens are applied. |
| 16 | Connection, Power, Diagnose, Overview | Many inline `style="..."` attributes (`margin-top:20px`, `font-size:13px;line-height:1.5`, `background:var(--amw)`, `padding:16px 22px`, `font-size:14px;color:var(--soft)`). CSP `style-src 'self'` blocks inline style attributes, so these would silently disappear. | HTML | Move to classes (`.card--spaced`, `.row--warn`). |
| 17 | All | Inline `onclick="var r=document.documentElement;..."` on the theme button and a `<style>` block in the page. Inline handlers and inline `<style>` violate the CSP (`script-src 'self'`, `style-src 'self'`). | HTML | `addEventListener` in `app.js`, one `app.css`. |
| 18 | Pair | The QR is built by an inline `<script>` that assigns `q.innerHTML`. Both rules are forbidden by the spec (no inline script, no `innerHTML`, test greps the folder). The mock is fine as a picture only. | HTML | `<canvas>` or `createElementNS` rects from the JSON matrix. |
| 19 | Pair | Mock QR 31 x 31 modules (about 9.7 px per module) is not the real density (about 60 x 60); the visual makes scanning look easier than it will be. | spec "about 60x60 modules" | Design for 360 px, integer module size. |
| 20 | Pair | The warning note uses a `⚠` text glyph and amber text on a wash; same for `✓ ! ?` in Diagnose. These depend on the system font. | HTML | Sprite icons. |
| 21 | Connection | Table headers in ALL CAPS, 12 px, `--faint`, letter-spaced. Contrast fails (5.2). | CSS | Sentence case, 12/600, `--soft`. |
| 22 | Connection, Overview | A table with one row, then an "example" table of fake data ("If someone were guessing"). Fake data on an admin page can be mistaken for a real alert. | HTML | Real empty state, no fake rows. |
| 23 | Power | `.tl .t` time column is fixed 92 px for text like "27 Dec 01:32" and "Today 20:28". Order is wrong in the mock: "Today 20:28" then "Today 21:23" then "27 Dec" (not newest first, and "27 Dec" is today). | HTML | Sort newest first, use real dates, group by day. |
| 24 | Diagnose | The row numbers `.num` (12 px, `--faint`) and the "foot" text (13 px `--faint`) fail contrast; the results banner has amber "!" icon at 2.8:1 in Paper. | CSS | `--mute`, `--amber-ink`. |
| 25 | Diagnose | Result banner and the failing row are 400 px apart (row 5 of 9). The result is above the list but the fix text is inside row 5. | screenshot | Sticky result card. |
| 26 | All | `h3` is used for card titles but there is no h2 level; each page has `h1` only on some (C has none, Sign-in has `h1`). | HTML | Heading outline: h1 page, h2 card. |
| 27 | All | No `lang`, no `<meta name="viewport">`, no `<main>`/`<nav>` landmarks, no `<th scope>`; tables use `tr` without `thead`. | HTML | Shell markup (3.1), `<thead>`. |
| 28 | C | Whole screen is `13px/1.7` mono, tabs are lower case, text is not wrapped for narrow widths; half the frame is empty (49 %). | CSS, 1.1 | Use as a style hint only (dense, key-value); not as the layout. |
| 29 | B | The hero repeats what the cards say ("tunnel is up, keep-awake is on, 1 phone connected") and has two buttons that are also navigation. | HTML | Verdict chip in the health strip. |
| 30 | A, B | `.live` dot (8 px with 4 px halo as `box-shadow`) is static; the app pulses. `box-shadow` halo is 16 px but the box is 8 px so it overlaps neighbours. | CSS | Dot component 3.6. |
| 31 | All | `.pill` has `padding:2px 8px`, 12 px text: 21 px high. Small, but it is decoration, not interactive. If it becomes a link it must reach 24 px. | CSS | `--chip-h`. |
| 32 | Pair | `.btn` row uses 40 px high buttons beside 30 px "Copy" elsewhere; three button heights (30, 36, 40) exist across the mock-ups. | CSS | `--ctl-h` 28 / 36. |
| 33 | All | Paddings: page 32/40, card 16/20/22, gap 14/16/20. Seven different values for the same role. | CSS | Scale 4/8/12/16/24/32. |
| 34 | All | Fonts: `'Instrument Sans'` and `'JetBrains Mono'` are named but not shipped, so the browser falls back to system fonts (the screenshots are in Liberation or DejaVu style). Spec says no external fonts. | CSS | Serve both as `font-face` from `/assets/` (woff2 are already in the Android `res/font`; check the licence allows reuse). |
| 35 | Overview B | "Keep awake" card text is a full sentence at 13 px with the method in brackets "(powercfg)". Jargon, no tooltip. | HTML | Tooltip 3.21. |

### 5.2 Contrast, computed (WCAG 2.x)

Method: relative luminance from sRGB hex; wash colours composited at their alpha (Graphite aw .14, amw .13, mw .12, cw .12; Paper aw .10, amw .12, mw .10, cw .10) over the surface the element sits on. Targets: 4.5:1 for text under 24 px (or under 18.66 px bold), 3:1 for large text and UI parts and graphics.

**Plain text on surfaces**

| Pair | Graphite | Paper | Verdict |
|---|---|---|---|
| `--text` on `--base` | 16.37 | 15.93 | pass |
| `--text` on `--raised` | 15.02 | 17.22 | pass |
| `--soft` on `--base` | 7.08 | 5.72 | pass |
| `--soft` on `--raised` | 6.50 | 6.18 | pass |
| `--soft` on `--raised2` | 5.89 | 5.37 | pass |
| `--soft` on `--sunken` | 7.28 | 5.33 | pass |
| **`--faint` on `--base`** | **3.14** | **2.54** | **fail** |
| **`--faint` on `--raised`** | **2.88** | **2.74** | **fail** |
| **`--faint` on `--raised2`** | **2.61** | **2.38** | **fail** |
| **`--faint` on `--sunken`** | **3.23** | **2.36** | **fail** |
| `--accentHi` on `--base` | 8.96 | 4.64 | pass |
| `--accentHi` on `--raised` | 8.22 | 5.02 | pass |
| **`--accentHi` on `--sunken` (top bar, sidebar)** | 9.21 | **4.32** | Paper fail |
| white on `--accent` (primary button, 14 px/500) | **3.16** | 5.02 | **Graphite fail** |

`--faint` is used in the mock-ups for 12 and 13 px text: table headers, section labels ("LATER", "PHONE"), step numbers, footnotes (`.foot`, `.lab`, `.safe`), and the sidebar footer. It is a decoration colour. Everything that is read needs `--mute`.

**Status colours as text or icon on their own wash** (pills, banners, row washes)

| Pair | Over `--raised` | Over `--base` | Over `--sunken` | Verdict |
|---|---|---|---|---|
| Graphite `--accentHi` on `--aw` | 6.77 | 7.58 | 7.87 | pass |
| Graphite `--amber` on `--amw` | 7.42 | 8.33 | 8.67 | pass |
| Graphite `--mint` on `--mw` | 7.18 | 8.06 | 8.37 | pass |
| Graphite `--coral` on `--cw` | 5.20 | 5.79 | 6.03 | pass |
| Paper `--accentHi` on `--aw` | **4.37** | **4.06** | **3.80** | **fail** (active tab on the top bar, step numbers) |
| Paper `--amber` on `--amw` | **2.98** | **2.77** | **2.60** | **fail** |
| Paper `--mint` on `--mw` | **3.06** | **2.85** | **2.67** | **fail** |
| Paper `--coral` on `--cw` | **3.82** | **3.55** | **3.32** | **fail** |
| `--soft` on any wash (both themes) | 5.0 to 6.4 | | | pass |

Status colours as plain text on the surface (the "console" screen C and some labels):

| Pair | Graphite | Paper |
|---|---|---|
| `--mint` on `--raised` | 9.00 | **3.43** fail |
| `--amber` on `--raised` | 9.59 | **3.39** fail |
| `--coral` on `--raised` | 6.16 | **4.38** fail (just) |
| `--sky` on `--raised` | 8.92 | **3.61** fail |
| `--violet` on `--raised` | 7.48 | 4.82 pass |

**Result.** Graphite fails in only two places: `--faint` text and white-on-accent buttons. Paper fails in six: `--faint`, all three status colours as text, `--sky` as text, and the active-tab link on the top bar. This matters because the user switches themes with one click and the light theme is what many people read in daylight.

**Candidate replacements (all computed)**

| New token | Graphite | Paper | Ratios achieved |
|---|---|---|---|
| `--mute` (readable faint) | `#868A95` | `#666973` | G: 5.09 raised, 5.55 base, 4.62 raised2. P: 5.48 raised, 5.07 base, 4.72 sunken, 4.76 raised2 |
| `--btn` (primary fill, white text) | `#3D6BEA` | `#2F62F5` (same as `--accent`) | G white text 4.68; P 5.02. Button vs raised surface 3.76 (G, passes 3:1 for UI part) |
| `--amber-ink` | same as `--amber` | `#8A5400` | P over washes: 5.51 raised, 5.12 base, 4.80 sunken |
| `--mint-ink` | same | `#0F6B43` | P: 5.85, 5.44, 5.10 |
| `--coral-ink` | same | `#B02A2A` | P: 5.70, 5.31, 4.96 |
| `--accent-ink` | same | `#2A57DB` | P on `--aw`: 5.24 raised, 4.88 base, 4.56 sunken |
| `--sky-ink` | same | `#1D6F9C` | P: 5.52 raised, 5.11 base |
| `--edge` (input, switch borders) | `#6A6E7A` | `#8C8E96` | G 3.45 raised, 3.76 base. P 3.27 raised, 3.02 base. Needed because `--hair` is 1.19:1 (G) and 1.27:1 (P), fine for dividers but invisible as a control boundary (WCAG 1.4.11 wants 3:1). |

These do not change the Android palette; they are web-only additions for the light theme, and the dark theme keeps the approved colours except `--faint` text, which becomes `--mute`. If the team prefers to alter the Android `Paper` palette instead (status colours are about 3.4:1 on white there as well), the same hex values can be used.

**Graphics and focus**

| Item | Ratio | Verdict |
|---|---|---|
| Focus ring Graphite `#8FB0FF` on `--raised` | 8.22 | pass |
| Focus ring Paper `#2F62F5` on `--base` | 4.64 | pass |
| `--accent` line on `--raised` (sparkline, ring) | G 5.56, P 5.02 | pass |
| `--hair` divider on `--raised` | G 1.19, P 1.27 | decoration only, OK for dividers; not allowed for control borders |
| Toggle off track at `--faint` on `--raised` | 2.88 (G) | fail, use `--edge` |
| Paper amber "!" icon on `--amw` (Diagnose `.i.w`, 24 px) | 2.77 | fail (3:1 for graphics) |

**Where each failure appears in the current mock-ups**

- Paper pills in Overview A and B (`Running`, `Reachable`, `Protected`, `Low`): 2.6 to 3.1:1.
- Paper "address changed" note on Pair (`.note`, amber on wash, 13 px): 2.77:1.
- Paper "Session ended" message on Sign-in (`.msg`): 2.98:1.
- Paper "Rotate token…" danger button (coral on `--cw`, 14 px): 3.82:1 on raised.
- Paper top-bar active tab (`--accentHi` on `--aw` over `--sunken`): 3.80:1.
- Graphite and Paper `--faint` for table heads, labels, footers, sidebar footer, step numbers.
- Graphite primary buttons ("Pair a phone", "Hide now" is secondary, "Scan again on Pair"): 3.16:1.

---

## 6. Open choices for the user

1. **Rail or top tabs.** Recommendation: left rail (collapsed 56 px at 1280). The alternative is to keep the top tabs and add the health strip under them; that saves 56 px of width but leaves no room for Tier 2 items (Logs, Sessions, Usage, Settings).
2. **Default density.** Recommendation: compact. Comfortable is available in the density control.
3. **Paper theme colours.** Add web-only `-ink` tokens (recommended), or darken the Android Paper status colours so both platforms match.
4. **Fonts.** Ship Instrument Sans and JetBrains Mono as local files from `/assets/` (needs licence check and the static allow-list to include `.woff2`, which the spec's list of `.html`, `.js`, `.css` does not today), or accept system fonts. This affects the spec, not only the design.
5. **Charts need history.** Sparklines and the 60-minute bar chart need the daemon to keep a short ring buffer of samples (battery, failed tries, phone count) in memory. That is new state, so it is a spec change. Without it, the tiles show only the number and a "Since page opened" sparkline built in the browser.
6. **Command palette and glossary are extra scope** beyond the Tier 1 screens in the spec; they cost little and answer "more features" and "tooltips for complicated things", but need a decision.
7. **Popover API.** Fine for current Chrome, Edge, Firefox and Safari. If an older browser matters, the 20-line fallback is needed.

Not verified here: behaviour in a real browser beyond the static screenshots, the exact glyphs of the shipped icons, whether the app fonts' licences allow web use, and a real-phone scan at 360 px QR size.
