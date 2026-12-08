# UI mockups — 2026-12-07 batch

Companion to `2026-12-07-session-name-lid-timeout-crash-devices-sendnow-design.md`.
Colours use the app's tokens: **accent** (purple), **amber** (needs you), **mint** (ok), **coral** (error),
**soft/faint** (grey secondary text), **raised/sunken** (card / input backgrounds).

---

## A. New session — Name field

```
┌──────────────────────────────────┐
│ New session                    ✕ │
│                                  │
│ Project                          │
│ [📁 storefront] [api] [Browse]   │
│                                  │
│ Tool                             │
│ [ Claude Code |  Kiro  ]         │
│                                  │
│ Separate worktree           ( ○) │
│ Ask before                       │
│ [Everything|Risky|Nothing]       │
│                                  │
│ Name                     ← NEW   │
│ ┌──────────────────────────────┐ │
│ │ Optional — e.g. Fix login bug│ │
│ └──────────────────────────────┘ │
│                                  │
│ Task                             │
│ ┌──────────────────────────────┐ │
│ │ Optional — first message to  │ │
│ │ the agent…                   │ │
│ │                              │ │
│ └──────────────────────────────┘ │
│ [🖼 Photo]                       │
│                                  │
│ [       Start session       ]    │
└──────────────────────────────────┘
```

- Name: one line, sunken box like Task. Empty → title comes from the task (as today), or the folder name.
- Task empty → session opens idle with the composer focused: "Send the first message…".
- Session list / header show the Name.

---

## B. Choose a computer (cold start)

Bottom sheet over Home, shown once each time the app is opened fresh. Nothing connects until you tap.

```
┌──────────────────────────────────┐
│ ●  Not connected            🔍   │
│ Today                            │
│ ░░░░ (dimmed home behind) ░░░░░  │
│╭────────────────────────────────╮│
││           ────                 ││
││ Choose a computer              ││
││ Pick which one to connect to   ││
││                                ││
││ ┌────────────────────────────┐ ││
││ │ 💻 Work laptop          ›  │ ││
││ │    Windows · last used 2h  │ ││
││ └────────────────────────────┘ ││
││ ┌────────────────────────────┐ ││
││ │ 💻 Home MacBook         ›  │ ││
││ │    macOS · last used 3d    │ ││
││ └────────────────────────────┘ ││
││                                ││
││ ⊕ Pair a new computer          ││
││                                ││
││       Not now                  ││
│╰────────────────────────────────╯│
└──────────────────────────────────┘
```

Tapping a row → row shows a small spinner "Connecting…", sheet closes when online.
If it can't connect in ~8 s → the row turns: "Can't reach it · Retry" (sheet stays open so you can pick another).

"Not now" → Home with the banner:

```
┌──────────────────────────────────┐
│ ⚠ Not connected   [Choose ›]     │
└──────────────────────────────────┘
```

Settings → Computer section (switch / forget):

```
 COMPUTER
┌──────────────────────────────────┐
│ 💻 Work laptop            ● mint │
│    Windows · connected · 42 ms   │
├──────────────────────────────────┤
│ 💻 Home MacBook        [Switch]  │
│    macOS · last used 3d          │
├──────────────────────────────────┤
│ ⊕ Scan a new pairing code        │
└──────────────────────────────────┘
 Long-press a computer to forget it.
```

Forget → confirm dialog: "Forget Home MacBook? You'll need to scan its code again." [Forget] [Cancel].

---

## C. Live "working" line (bottom of chat)

```
 I'll start by looking at the
 project structure.
 >_ Run Command
 >_ Run Command

 ✻ Untangling… · 14s              ← NEW
```

States (suffix after the verb, soft grey; verb in accent; glyph breathing):

```
 ✻ Pondering… · 3s                  just sent, nothing back yet
 ✻ Whittling… · thinking · 21s      reasoning text arriving
 ✻ Rummaging… · Read Store.kt · 33s tool running (tool's own title)
 ✻ Brewing… · writing · 1m 05s      answer streaming
```

- Needs approval → line hidden, the approval dock shows instead.
- Motion: line fades in + rises 6 dp (320 ms); verb swaps every 3 s (old fades up, new rises in);
  glyph pulses softly (1.4 s); exit fades down (200 ms). Reduced motion → instant, static glyph.

---

## D. Queued message with "Send now"

```
                ┌────────────────┐
                │ also add tests │
                └────────────────┘
       Queued · sends after this turn
                      [ ⚡ Send now ]   ← NEW (accent text button)
```

After tap:

```
                ┌────────────────┐
                │ also add tests │
                └────────────────┘
              Stopping current turn…
```

…then it becomes a normal sent bubble. Other queued messages keep their place.
Button hidden on an older daemon (feature flag).

---

## E. Agent asks a question

### E1. Structured question (Claude's question tool) — replaces the composer area

```
 …chat above…
┌──────────────────────────────────┐
│▌ ? Claude is asking              │  ← accent left bar,
│▌                                 │    raised card,
│▌ Which database should the       │    question in 15 sp
│▌ cache use?                      │
│▌                                 │
│▌ ┌──────────────────────────────┐│
│▌ │ ◉ Redis                      ││  ← selected: accent
│▌ │   Fast, needs a server       ││    border + wash
│▌ └──────────────────────────────┘│
│▌ ┌──────────────────────────────┐│
│▌ │ ○ SQLite                     ││
│▌ │   No server, single machine  ││
│▌ └──────────────────────────────┘│
│▌ ┌──────────────────────────────┐│
│▌ │ ○ Other…                     ││  ← tap → text box
│▌ └──────────────────────────────┘│
│▌                                 │
│▌ [ Skip ]     [  Send answer  ]  │
└──────────────────────────────────┘
```

Multi-select uses checkboxes and a hint line "Pick any":

```
│▌ Which checks should run?  Pick any│
│▌ ☑ Unit tests                    │
│▌ ☑ Lint                          │
│▌ ☐ E2E                           │
```

Several questions in one request → stacked in the same card, each with a small header chip
(`Database`, `Tests`); the card scrolls inside a max height (60 % of screen) so the buttons stay visible.

- Send answer enabled only when every question has a pick (or Other text).
- Skip → tells the agent you declined; it carries on.
- The session list shows amber "Asking you" and a notification "Question: Which database…".

### E2. Plain-text question (any agent / older daemon)

When a turn ends and the agent's last paragraph ends with "?":

```
 I've updated the login flow and
 added the tests.

┌──────────────────────────────────┐
│▌ ? Waiting for your answer       │  ← amber bar + amberWash
│▌ Should I also update the API    │
│▌ docs?                           │
└──────────────────────────────────┘
┌──────────────────────────────────┐
│ +  Answer…                   🎤  │  ← placeholder changes
└──────────────────────────────────┘
```

---

## F. Lid protection timeout (Settings → Keep awake)

```
 KEEP AWAKE
┌──────────────────────────────────┐
│ While tasks are running          │
│ Sleeps normally when nothing…    │
├──────────────────────────────────┤
│ Close-lid protection      (● )   │
│ On · stays reachable with the    │
│ lid closed                       │
├──────────────────────────────────┤
│ Keep awake after you leave       │  ← NEW (only when
│ [Always|15m|30m|1h|2h]           │    protection is on)
└──────────────────────────────────┘
 After this, with no phone connected and
 nothing running, the laptop can sleep —
 open the lid to reach it again.
```

Subtitle of the close-lid row when the timer has run out:

```
│ Close-lid protection      (● )   │
│ Paused — no phone for 30 min.    │
│ Resumes when you connect.        │
```

Hidden on an older daemon.

---

## G. Last crash report (Settings → About)

```
 ABOUT
┌──────────────────────────────────┐
│ Remote Control            1.4.0  │
├──────────────────────────────────┤
│ Last crash report       [Clear]  │
│ 2026-12-07 14:02 UTC · crash on  │
│ main — java.lang.Illegal…        │
│ · tap to copy                    │
└──────────────────────────────────┘
```

Only appears when a report exists. Tap copies the full report (paste it to me).
