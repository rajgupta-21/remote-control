# Admin portal: UX writing and tooltip review

Date: 2026-12-27 · Scope: language, clarity and explanations (your points 1 and 2). Not covered: more features, layout and empty space, component design (points 3 to 5).

**What I read.** The eight design screens (a/b/c Overview, Pair, Connection v2, Power, Diagnose, Sign in), `docs/superpowers/specs/2026-12-27-admin-portal-design.md`, `docs/setup.md`, and the phone app's own strings (`SettingsScreen.kt`, `PairScreens.kt`, `ReconnectScreen.kt`, `ComputerScreen.kt`, `HomeModel.kt`) so the portal matches the phone.

**Facts checked in code** (files in `daemon/src/`):

| Fact | Where |
|---|---|
| Wrong token: 5 failures from one IP within 10 min block that IP for 1 hour. 50 failures from all IPs within 1 hour raise the alarm. | `authguard.ts`, `constants/index.ts` lines 15 to 19 |
| Tunnel health check runs every 60 s, with a 5 s timeout. It fetches `<tunnel address>/healthz` and expects the text `ok`. | `tunnel.ts` (`TunnelWatch.refresh`), `TUNNEL_HEALTH_MS`, `TUNNEL_FETCH_TIMEOUT_MS` |
| After 3 failed checks, while cloudflared says it is connected to Cloudflare, rc kills cloudflared. The address then changes. If the computer is simply offline, rc does not restart it. | `tunnel.ts` (`edgeConnected`, `TUNNEL_FAILS_BEFORE_RESTART`) |
| After 3 "Tunnel not found" lines, rc restarts cloudflared. Cloudflare deletes a quick tunnel that stays disconnected for a while. | `tunnel.ts` (`TUNNEL_GONE`) |
| cloudflared runs with `--protocol http2` (TCP), because some Wi-Fi networks drop the default QUIC (UDP). | `tunnel.ts` (`runTunnel`) |
| The pairing code is JSON `{v:2, url:"wss://…/v1", token, name, id}`. | `pair.ts`, `tunnel.ts` (`wsUrl`) |
| A phone must send `hello` with the token within 5 s. Wrong token gives `unauthorized`, close code 4401. | `server.ts`, `HELLO_TIMEOUT_MS` |
| Windows keep-awake has two parts. A hidden PowerShell helper calls `SetThreadExecutionState(0x80000001)`, which is `ES_CONTINUOUS \| ES_SYSTEM_REQUIRED`, and it holds until rc exits. `powercfg` sets the lid action to "do nothing" for AC and DC, and rc restores the original value afterwards. | `platform/awake-windows.ts` |
| rc reads the lid action with `powercfg /qh` first, because many laptops hide it from `/q`. | `platform/awake-windows.ts` (`readLid`) |
| The five `LidReason` values are `protected \| off \| idle \| refused \| timed_out`. | `awake.ts`, `types/protocol.ts` |
| A refused engage is retried after 60 s, doubling up to 10 min. | `awake.ts` (`RETRY_MS`, `RETRY_MAX_MS`) |
| "Keep awake after you leave" choices are 15, 30, 60 and 120 min. | `LID_TIMEOUT_CHOICES` |
| Ports: 7420 daemon, 7421 cloudflared metrics, 7422 admin portal. | `constants/index.ts` |
| Portal session limits: sign-in code lasts 60 s, idle limit 30 min, absolute limit 8 h, confirm token 30 s, 5 wrong sign-in codes block for 60 s. | `ADMIN_*` constants |
| Pause detector: ticks every 5 s and reports a gap of more than 30 s. | `ADMIN_PAUSE_TICK_MS`, `ADMIN_PAUSE_GAP_MS` |

**Not in the code (important for accuracy).** The words `SetSuspendState`, "critical battery" and the sleep-reason events do **not** exist anywhere in `daemon/src`. They come from the Windows System log, and the spec says the event IDs are still unconfirmed. So the sleep-reason tooltips below describe the *Windows behaviour* in general terms. The wording of each reason must be re-checked once the real parser exists.

---

## 1. Critique of the current copy

Severity: **H** = misleads or hides an action, **M** = unclear or inconsistent, **L** = polish.

### 1.1 Inconsistent terms (fix these first)

| Concept | Words used today (where) | Problem | Chosen word |
|---|---|---|---|
| The public https name of the tunnel | "Tunnel" (card), "address" (Connection, Diagnose, Pair), "Address" `wss://…/v1` (Pair table), "Tunnel: solid-carry-aids" (Pair) | Same thing, three names. The Pair table shows the `wss://` form while all other screens show the `https` form. | **tunnel address** (always with "tunnel"). Show `https://name.trycloudflare.com` everywhere. Show the `wss://…/v1` form only as "Phone address" with a tooltip. |
| An IP address | "Blocked addresses", "ADDRESS" column (Connection), "an address is blocked" | Collides with the tunnel address on the same page. **H** | **IP address**, never bare "address" |
| The secret QR text | "code", "pairing code", "Copy code", "the code leaked", "the same code that `rc pair` shows" | The Pair page uses "code" for the QR, for the pasted text and for the leak. | **pairing code** (the QR and its text). The phone app already says "Scan a new pairing code". |
| The secret inside the code | "token", "Rotate token…", "Token: hidden" | A developer may not know the token is the password inside the code. | **token** only for the secret, always explained on first use as "the secret inside the pairing code". |
| Portal login | "Signed in", "Session ended", "sign-in code" (Sign in), "launch code" (spec), "Failed sign-in attempts" (Overview b) | "Sign-in attempts" on Overview means wrong **phone** tokens, not portal sign-ins. "Session" also means an *agent session* in the phone app. **H** | Portal: **sign in / signed out / sign-in code**. Phones: **connection attempt**. **Session** is reserved for agent sessions. |
| Phone relationship | "paired" (Pair, Overview b "a phone paired earlier"), "connected" (everywhere) | Paired means "has the token". Connected means "link open now". The daemon cannot see pairing (spec), only connections. | **paired** = has the token. **connected** = live link right now. Never claim when a phone was paired. |
| The program | "Daemon" (card, Overview), "rc" (paused, started, running), "rc 0.1.0" | The user sees both words for one thing. | **rc**. "Daemon" appears only inside a tooltip. Card title: "rc". |
| The phone app | "Remote Control app", "the app", "phone" | OK but mixed. | **the app** after first use of "Remote Control app". |
| Keep awake vs lid protection | "Keep awake", "Close-lid protection", "Lid protection" (spec), "Protected", "Lid close does nothing" | One switch (lid protection) is inside the larger feature (keep awake). The screens blur them. | **Keep awake** = the feature. **Close-lid protection** = the switch. Status word **Protected**. |
| Sleep/wake events | "paused", "asleep", "Went to sleep", "sleep" | "rc was paused" is rc's inference. "Went to sleep" is Windows' record. | **"rc did not run"** for gaps (inferred). **"Went to sleep" / "Woke up"** only for Windows log events. |
| Screens | "screen", "page", "Pair screen" | Mixed. | **page** for the portal. **screen** for the phone app. |
| Page for failure help | "Diagnose" (nav), "Why can't my phone connect?" (title, button) | Fine, but the nav item says nothing. | Nav **Diagnose**, page title **Why can't my phone connect?** (keep). |
| Time and units | "2 h 14 m", "2h14m", "0:42", "today 11:05" / "Today 20:28", "49.36.x.x" vs "203.0.113.9" | Four duration styles, two capitalisations, IP masking differs between rows and from the spec ("last part masked"). | See section 2. |

### 1.2 Phrase by phrase

**Shell and Overview (A, B, C)**

| Phrase | Problem | Better |
|---|---|---|
| "Graphite / Paper" (theme button) | Internal design names. A reader cannot guess it is a theme switch. **M** | "Theme: dark" / "Theme: light" |
| "LATER" above Sessions, Usage, Logs, Settings | Unclear whether they are broken or planned. **L** | "Coming later" |
| "Signed in · ends in 29:41" | The 30 min limit is an *idle* limit. Every click resets it, so a countdown that says "ends in" is wrong. The hard limit is 8 h. **H** | "Signed in" with a tooltip. Show "Signed out soon" only in the last 2 min of idle time. |
| "Only this computer can open this page" | Good idea, but cut off from the reason. | "This page works only on this computer" + tooltip (T29) |
| "Updated just now · live" | OK. | Keep. Add "as of 14:22:07" when stale. |
| B: "Your phone can reach this computer" (green ✓) | Overpromises. The page runs on the computer and cannot see a sleeping computer. The same screen shows an address change and a low battery, so a green headline contradicts the cards. **H** | Derive the headline from the worst card: "Everything rc can check looks good" or "Working, with 2 things to check". |
| "The tunnel is up, keep-awake is on, and 1 phone is connected right now." | "up" and "on" are vague. "keep-awake" has a hyphen here, "Keep awake" elsewhere. | "The tunnel is reachable, keep awake is protected, and 1 phone is connected." |
| Card "Daemon / Running for 2 h 14 m" | Jargon title. | Card "rc" · "Running for 2 h 14 min" |
| "Version 0.1.0 on WSL. Admin page on port 7422, this computer only." | "WSL" and "port" unexplained. Two facts crammed in one line. | "Version 0.1.0 · runs inside WSL (Ubuntu on Windows)" and, on a second line, "This admin page: localhost:7422" |
| "Reachable. The address changed 3 h ago, so a phone paired earlier needs a new scan." | "paired earlier" is wrong in logic (the phone is still paired, it holds the old address). Two ideas in one card. **M** | "Reachable. The tunnel address changed 3 h ago. A phone that last connected before that must scan the pairing code again." |
| "Protected / Closing the lid does nothing. The computer stays awake while rc runs (powercfg)." | "does nothing" reads as "lid is broken". The sentence is also not fully true: critical battery still puts Windows to sleep. "(powercfg)" is a bare tool name. **H** | "Protected. You can close the lid and the computer keeps running. Low battery can still put it to sleep." |
| "10% and charging / Low. If the charger is removed, the computer will go to sleep when the battery runs out." | "Low" while charging is a warning label with no rule behind it. "will go to sleep" is too certain: Windows decides at its *critical* level, and rc does not know the percentage (spec AC-1.4). | "10%, charging. Keep the charger plugged in. If you unplug it, Windows may sleep when the battery reaches its critical level." |
| "Keep the charger plugged in" (button-like chip) | A command that looks clickable. | Plain text, or "Why this matters" link |
| "Phones connected → " | The arrow does not say where. | "Phones connected · View all" |
| "Phone · 49.36.x.x / Connected 12 min ago · last seen just now" | Two times in one line, no phone name. | "Phone 1 · 49.36.x.x · connected 12 min ago" |
| "No other phones connected / Pair another phone from the Pair screen" | "other" implies one exists. "Pair screen" is an unlabelled nav item. | "No other phone is connected. Pair another one on the Pair a phone page." |
| "Failed sign-in attempts in the last hour: 0" | Wrong word (see 1.1). **H** | "Failed connection attempts, last hour: 0" |
| "What happened lately" / "Recent" (A) | Two names. | "Recent events" |
| "rc was paused 20:28 to 21:23. The computer was asleep." | rc cannot know the cause. It only noticed its timer stopped for more than 30 s. **H** | "rc did not run from 20:28 to 21:23 (55 min). The computer was probably asleep." Say "asleep" only when the Windows log confirms it. |
| C (console): "guard / 0 failed attempts / last hour" | "guard" is internal. | "Failed attempts · last hour · 0" |
| C: "cloudflared restarted", "sleep: critical battery", "rc paused 53 min (asleep)" | Lowercase, terse, mixes inference and fact. | "cloudflared restarted (tunnel program)", "Computer went to sleep: critical battery", "rc did not run for 53 min" |
| C: "tunnel / healthy" | "healthy" differs from "Reachable" in A and B. | "Reachable" |
| C: lowercase labels ("daemon", "overview", "pair") | Fits the console style but breaks the capitalisation rule in section 2. | Sentence case or keep lowercase *only* in the console variant and say so in the design system. |

**Pair a phone**

| Phrase | Problem | Better |
|---|---|---|
| "Scan this code with the Remote Control app. It is the same code that `rc pair` shows in the terminal." | Good. "code" needs "pairing". | "Scan this pairing code with the Remote Control app. It is the same code that `rc pair` prints in the terminal." |
| "Hides in 0:42" | Unclear what hides. | "QR hides in 0:42" |
| "Tunnel: solid-carry-aids" | Half an address. | "Tunnel address: solid-carry-aids.trycloudflare.com" |
| "Hide now" / "Copy code" | "Copy code" copies JSON text, not a link (spec AC-2.5). The user may paste it into a chat. **H** | "Hide QR" / "Copy pairing code" and the hint "This text contains the token. Paste it only into the app." |
| "⚠ The address changed. A phone paired before 11:05 uses the old one. Scan this code again on that phone." | "address", "paired before", "the old one" are all vague. | "The tunnel address changed at 11:05. A phone that last connected before then still has the old address. Scan this code again on that phone." |
| "On your phone" step 2: "Go to Settings and choose Scan a new pairing code" | **Verified**: matches `SettingsScreen.kt` ("Scan a new pairing code"). Keep. | Keep, make the menu names bold. |
| "Or choose Enter code instead and paste what Copy code gave you." | **Verified** against `PairScreens.kt` ("Enter code instead"). Fine, but it hides *why* you would paste. | "No camera? Choose Enter code instead and paste the pairing code you copied." |
| "Point the camera at this screen" | "this screen" is the computer, which could be confused with the phone's screen. | "Point the phone's camera at the QR on this page." |
| "The phone connects right away and appears under Connection." | Good. | "The phone connects within a few seconds and appears on the Connection page." (do not promise "right away") |
| Table "Address / wss://…/v1" | `wss` unexplained, inconsistent with other screens. | Row "Phone address (wss)" with tooltip T18 |
| "Token / hidden (only inside the code)" | "Token" undefined. | "Token: hidden. It is inside the pairing code." with tooltip T21 |
| "Lost a phone, or the code leaked? Rotating the token disconnects every phone. You pair them again afterwards." | Clear in intent. Still "code" and "token" mixed. Does not say what happens to *the computer*, or that the old token stops working at once. | "Lost a phone, or shared the pairing code by mistake? Rotating the token signs out every phone at once. You scan the new code on each phone you still use." |
| "Rotate token…" | The dots are correct (opens a dialog). | "Rotate token…" |

**Connection**

| Phrase | Problem | Better |
|---|---|---|
| "Who is connected, which address phones must use, and who tried and failed." | "address" ambiguity, "who" for IPs. | "Phones that are connected now, the tunnel address they use, and failed connection attempts." |
| Table "PHONE / ADDRESS / CONNECTED / LAST SEEN" | "ADDRESS" is an IP here. All caps are hard to read. | "Phone / IP address / Connected since / Last seen" (sentence case) |
| "14:10 (12 min)" | Unclear what the bracket means. | "14:10 · 12 min ago" |
| "Tunnel addresses / newest first / FIRST SEEN / STATE: current, replaced" | "FIRST SEEN" is the first time rc saw it. Good idea. "replaced" is good. | "Tunnel address history", columns "Tunnel address / First seen / Status" (Current, Replaced) |
| "The address changes whenever Cloudflare drops the tunnel or the computer restarts. Phones must scan the new code." | Partly wrong. A computer restart gives a new address because cloudflared starts again. Sleep alone can also cause it (Cloudflare deletes a long-disconnected quick tunnel). Also "must" is not exact: the app tells the user. | "The tunnel address changes when cloudflared starts again. That happens after a restart, or when Cloudflare deletes a tunnel that stayed disconnected too long (for example during sleep). After a change, scan the pairing code again." |
| "Sign-in attempts / last hour / 0 / failed" | Wrong noun (see 1.1). | "Failed connection attempts · last hour · 0" |
| "Blocked addresses · none" | Wrong noun. | "Blocked IP addresses · none" |
| "Alarm · quiet" | "Alarm" has no definition. "quiet" is odd. | "Alarm · not raised" |
| "After 5 wrong tries an address is blocked for 1 hour. 50 wrong tries in an hour raise the alarm." | Omits that the 5 tries must happen within 10 min, and that the 50 are counted over **all** IPs. **M** | "5 wrong tokens from one IP address within 10 min block that IP for 1 hour. 50 wrong tokens from any IP within 1 hour raise the alarm." |
| "If someone were guessing / example" | Sample data inside a real page can be mistaken for fact. **H** | Label "Example only, not real data". Use a visible tag, not small grey text. |
| "TRIES", "watching" | "watching" is vague. | "Wrong tokens", status "Counting (2 of 5)" |
| IP masking "49.36.x.x" vs "203.0.113.9" | Inconsistent with itself and the spec ("last part masked"). | Decide once (see open question Q2). |

**Power**

| Phrase | Problem | Better |
|---|---|---|
| "Why the computer stays awake, and why it went to sleep before." | Good idea, "before" is vague. | "Why the computer stays awake, and why it slept in the past 7 days." |
| "Close-lid protection / Stay reachable with the lid closed. Same switch as in the phone app." | Good. | Keep. Add "Turning it off asks you to confirm." |
| "Method: powercfg (Windows via WSL)" | `powercfg` is only half the method. The PowerShell helper holds the system awake. | "Method: Windows power settings (powercfg) and a PowerShell helper, reached from WSL" |
| "Lid close does / nothing" | Reads as a broken lid. | "Closing the lid: the computer keeps running" |
| "Battery / Low / 10% / charging / Read just now" | "Read just now" is stray text. | "Battery 10%, charging · checked just now" |
| "CHECK THE LEVEL WHERE WINDOWS SLEEPS · YOU RUN THIS YOURSELF" | Shouting, awkward, two ideas. | Title "Find the critical battery level". Note below: "You run this yourself. The portal never runs it." |
| "powercfg /query SCHEME_CURRENT SUB_BATTERY" | Fine as a command. No explanation of what to look for. | Add: "Look for 'Critical battery level' and 'Critical battery action'." (verify on a real PC, per spec). |
| "Sleep and wake history · last 7 days · from the Windows log" | "the Windows log" is vague. | "Sleep and wake history · last 7 days · from the Windows System event log" |
| "Went to sleep / Reason: critical battery" | Clear. The labels "battery", "wake", "application", "idle" are tag chips with no explanation. | Keep sentence, make the reason a dotted-underline term (T43 to T46). |
| "Reason: a program asked Windows to sleep" | Good plain wording. | Keep. Tooltip explains `SetSuspendState`. |
| "Asleep for 55 min. rc was paused during this time." | OK. | "Asleep for 55 min. rc did not run during this time." |
| "3 of the last 5 sleeps were not caused by the lid. Lid protection cannot stop those. Keep the charger in." | **Arithmetic mismatch:** the list shows only 4 sleeps (critical battery, application, critical battery, idle). Also **technically wrong for "idle"**: keep awake *does* stop idle sleep while rc runs. "Keep the charger in" fits only the battery ones. **H** | Compute the sentence from data: "2 of the last 4 sleeps were caused by a critical battery. Close-lid protection cannot stop those. Keep the charger plugged in." Handle "idle" separately: "1 idle sleep happened before keep awake was on." (only if true). |

**Diagnose**

| Phrase | Problem | Better |
|---|---|---|
| "Checks run in the order you would try them, and stop at the first real problem." | **Contradicts the screen**, which shows all nine checks after the failing one (and the spec AC-5.1 requires all nine). **H** | "rc runs nine checks, in the order you would try them. The first problem is shown at the top." |
| "Found the likely cause / The tunnel address changed since your phone last connected." | Good. Needs "tunnel". | "Likely cause: the tunnel address changed since your phone last connected." |
| Check titles: "The daemon is running", "A tunnel exists", "The tunnel answers", "The address resolves", "The address changed since a phone last connected", "No token problems", "Keep-awake is on", "Battery is low", "Recent sleep" | Titles mix a *fact* with a *verdict*. Check 5 and 8 state the bad news in the title, others state good news. Titles lie when the status flips (a ✓ row cannot be re-used as a failed row). "address" ambiguity. | Use a neutral **topic** as title and put the result in the sentence (section 4.6). |
| Status icons "✓ ! ?" | "!" is used for both "likely cause" (check 5) and "just a warning" (check 8). "?" row (9) has a firm sentence, which is a contradiction. | Four icons with text labels: OK, Warning, Problem, Unknown. Row 9 says "Unknown" only if no data; otherwise use Warning or OK. |
| "Open Pair a phone and scan the new code with the app." | Fine. Make it a button. | "Go to Pair a phone" (button) |
| "This runs on the computer, so it cannot tell you when the computer is asleep right now. If the phone says 'Computer asleep', check the battery and the lid first." | Excellent in content, but it sits at the bottom in small text. It is critical info. | Show it **above** the checks as a visible note (never in a tooltip). |
| "Version 0.1.0, up for 2 h 14 m." | "up for" is jargon-lite. | "Version 0.1.0, running for 2 h 14 min." |
| "The name is known to public DNS." | "DNS" unexplained. | "The tunnel name resolves on the public internet (DNS)." + T14 |

**Sign in**

| Phrase | Problem | Better |
|---|---|---|
| "Session ended" | "Session" collides with agent sessions. Cold. | "You were signed out" |
| "For safety this page signs out after 30 minutes without use." | "For safety" is vague. | "To protect the pairing token, this page signs you out after 30 minutes without use." |
| "To sign in again, run one command on this computer." | Good. | Keep. |
| "The sign-in code works once and expires after 60 seconds." | Good. First mention of "sign-in code" has no explanation. | Add T27. |
| "Run the command above. It opens this page and signs you in." | Good. | Keep. |
| "If the browser does not open, copy the link it prints." | Missing: paste it into a browser **on this computer**. | "If the browser does not open, copy the link the command prints and paste it into a browser on this computer." |
| "This page only opens from this computer. It is not reachable through the tunnel or from your phone." | Excellent. | Keep. |
| Missing | No wording for "rc is not running" (`rc admin` refuses to write a code, spec). | Add: "If `rc admin` says rc is not running, start it with `rc status`, then `rc supervise`." |

**Missing everywhere:** no tooltips, no definition for `rc`, tunnel, token, WSL, powercfg, DNS, port, cloudflared. No empty, error, loading, stale or disconnected wording (the spec requires all five on every screen, AC-0.6).

---

## 2. Voice and terminology guide

### 2.1 Voice in one paragraph
Write like a patient senior colleague at the same desk. Say what is happening, why it matters, and what to do next, in that order. Use plain words. Keep the technical depth: name the real thing (`cloudflared`, `powercfg`, port 7422) and explain it once, in plain words, the first time it appears.

### 2.2 Terminology (one word per concept)

| Concept | Use | Do not use |
|---|---|---|
| The program on the computer | **rc** | daemon, server, service, backend (only inside a tooltip: "also called a daemon") |
| The Android app | **the app** (first mention: "the Remote Control app") | client, mobile app, device |
| The phone | **phone** | device, client |
| The computer rc runs on | **this computer** (in the portal) · **the computer** (in the app) | laptop, host, machine, PC (except in a Windows quote) |
| Cloudflare connection | **tunnel** | connection (for the tunnel), pipe |
| The public https name | **tunnel address** | URL, link, endpoint, domain, hostname |
| The program that makes the tunnel | **cloudflared** (monospace) | agent, client |
| Free random tunnel | **quick tunnel** | temporary tunnel |
| QR and its text | **pairing code** | token (for the QR), key, QR code (for the whole) |
| The secret | **token** (explained once as "the secret inside the pairing code") | password, key, secret, API key |
| Link phone to computer | **pair** (done once) | register, link, sync |
| Live link open now | **connected** | online, logged in |
| Change the token | **rotate the token** | reset, regenerate, revoke |
| Portal login | **sign in**, **signed out**, **sign-in code** | log in, session (reserved), launch code (internal name only) |
| Command that opens the portal | **`rc admin`** | open admin |
| Sleep prevention (feature) | **keep awake** | wake lock, caffeinate, no-sleep |
| The lid switch | **close-lid protection** | lid protection (short form allowed after first use), lid lock |
| IP of a device | **IP address** | address, client |
| Wrong-token tries | **failed connection attempts** (count) · **wrong token** (single try) | failed logins, sign-in attempts, auth failures |
| Block after 5 | **blocked** | banned, locked out |
| 50 in an hour | **alarm** | alert, incident |
| rc could not run | **rc did not run** | rc was paused, rc crashed |
| Windows log events | **went to sleep**, **woke up** | suspended, resumed, hibernated (unless Windows says so) |
| AI tool rc starts | **agent** | bot, AI, worker |
| Agent work in the app | **session** (agent sessions only) | task, job |
| Pages in the portal | **page** | screen, tab, view |

### 2.3 Tone rules
1. Sentence case everywhere: headlines, buttons, table headers, tooltips. Capital letters only for the start of a sentence, product names (Cloudflare, Windows, WSL, Remote Control) and acronyms (IP, DNS, QR).
2. One idea per sentence. Maximum 20 words in a status line. Maximum 2 sentences in a tooltip.
3. Active voice, "you" for the person, "rc" as subject for what the program does ("rc checks the tunnel every 60 seconds").
4. Contractions are fine ("can't", "isn't") because the phone app uses them. No exclamation marks, no "please", no "oops", no emoji.
5. Say what you know and what you guess. Use "probably" for inferences (a gap in rc's timer). Use "unknown" when no data. Never show 0 for "no data".
6. Put the action in a button or a visible line. Never only in a tooltip.
7. Commands are in monospace with a Copy button, and one line says who runs them ("You run this yourself. The portal never runs it.").
8. Name the object in every button: "Copy pairing code", not "Copy". "Rotate token…", not "Reset".
9. A button that opens a dialog ends with "…". A button that does the thing immediately does not.
10. Every number comes with a unit and every time says which clock ("local time" only once per page, in the header).

### 2.4 Sentence patterns

**Status (state, then meaning, then next step when needed)**
- OK: `<Thing> is <state>. <What it lets you do.>` → "The tunnel is reachable. Your phone can connect through it."
- Warning: `<Thing> is <state>. <Risk.> <Action.>` → "Battery is 10% and charging. If you unplug it, Windows may sleep at its critical level. Keep the charger plugged in."
- Problem: `<Thing> isn't <state>. <Cause, if known.> <Action.>` → "The tunnel isn't set up. rc has no tunnel address yet. Run `rc status`, then check `daemon.log`."
- Unknown: `rc can't tell <thing>. <Reason.>` → "rc can't read the battery. Windows did not answer in 10 s."

**Error (what failed → why → what to do → Retry)**
- "Couldn't load the power history. PowerShell took longer than 10 seconds. Try again." [Retry]
- Never show stack traces, paths or raw `stderr`. The spec already forbids it.

**Warning with a side effect (confirm dialog)**
- Title: the action as a question ("Rotate the token?").
- Body: effect first, with numbers ("This signs out 2 phones now."), then what is not reset, then one sentence on recovery.
- Buttons: the specific verb ("Rotate token"), and "Cancel". The dangerous button is not the default.

**Empty state (what is missing → why → how to fill it)**
- "No phone is connected. Pair a phone, or open the app on a phone that is already paired." [Pair a phone]

**Loading:** "Checking the tunnel…" (a skeleton, never "0%").

**Stale:** "Showing data from 14:22:07. rc has not updated it since." **Disconnected:** "Lost the connection to rc. Trying again…"

### 2.5 Number, time and format rules

| Item | Format | Example |
|---|---|---|
| Time of day | 24 h, local, `HH:MM` | 14:10 |
| Time with seconds | only for "as of" | as of 14:22:07 |
| Date | `D Mon`, year only if not this year | 27 Dec |
| Relative day | lowercase mid-sentence, capital at the start of a cell | today 11:05 · Today 11:05 |
| Elapsed time | `N h N min`, `N min`, `N d N h`, `just now` (< 1 min), "ago" for past | 2 h 14 min · 12 min ago |
| Countdown | `M:SS` | 0:42 |
| Duration limit in prose | words | 60 seconds · 30 minutes · 1 hour |
| Percent | no space | 10% |
| Count of things | digits, singular/plural | 1 phone · 2 phones · 0 phones |
| Ports and addresses | monospace | `localhost:7422` |
| Tunnel address | full, monospace, with `https://` hidden only in tight tables | `solid-carry-aids.trycloudflare.com` |
| Commands, file names | monospace | `rc admin`, `daemon.log` |
| IP address | decide once (Q2) | 49.36.12.x |
| "No data" | the word "Unknown" or "No battery information" | never 0 |

---

## 3. Glossary of tooltips

**How to read the table.** *Type* is one of: **(i)** inline icon, **Term** dotted underline, **Text** show as visible text instead (see section 5). *Tooltip* is at most two short sentences. *Learn more* is optional and appears in an expandable "Explain" line or on a Glossary page, never inside the tooltip bubble.

Facts marked **[spec]** come from the design document and are not yet confirmed in implemented code. Facts marked **[Windows]** describe general Windows behaviour, not rc code.

### 3.1 rc and the phone

| ID | Label | Type | Tooltip | Learn more |
|---|---|---|---|---|
| T01 | rc | Term | rc is the program on this computer. It runs in the background, keeps the tunnel open and talks to your phone. | Developers call a background program a *daemon*. rc listens only on this computer, on port 7420, and starts at login. |
| T02 | Daemon | Term | A daemon is a program that runs in the background without a window. In this portal we simply call it rc. | Source: `daemon/` folder; started by `rc install` as a login service. |
| T03 | Remote Control app | Term | The Android app. It connects to rc through the tunnel, so you can start and watch agent work from your phone. | It stores the pairing token and the tunnel address after you scan the pairing code. |
| T04 | Agent | Term | An AI coding assistant, such as kiro-cli or Claude Code, that rc starts for you. "Working" means one is running a task now. | While an agent works, rc keeps the computer awake even if close-lid protection is off. |
| T05 | Paired vs connected | (i) | Paired means the phone has your token and can connect any time. Connected means it has a live link to rc right now. | rc can see connections, not the moment of pairing. So this portal never says "paired at". |
| T06 | Phones connected | (i) | Phones that have an open, signed-in link to rc right now. A phone that is paired but closed is not listed. | A phone is listed only after it sends a valid token (`hello`, within 5 seconds). |
| T07 | Last seen | Term | The last time this phone sent rc a message. A phone that is connected but quiet can show an older time. | The phone and rc exchange a ping about every 25 seconds, so "just now" can mean up to 25 seconds ago. |
| T08 | Version | Term | The version of rc running now. If the app and rc differ a lot, update rc with `rc update`. | `rc update` checks the new code and goes back by itself if the check fails. |
| T09 | Running for | Term | How long rc itself has been running. This is not the computer's uptime. | A computer restart resets this number. A daemon-only restart does too. |

### 3.2 Tunnel and addresses

| ID | Label | Type | Tooltip | Learn more |
|---|---|---|---|---|
| T10 | Tunnel | (i) | A tunnel gives your computer a public https address without opening your router. cloudflared connects *out* to Cloudflare, and Cloudflare forwards phone traffic back in. | This is why a phone on mobile data can reach a laptop at home. The tunnel forwards to port 7420 on this computer only. |
| T11 | Quick tunnel | Term | A quick tunnel is Cloudflare's free tunnel that needs no account. It gets a random name ending in `trycloudflare.com`. | The trade-off: the name is random and changes whenever the tunnel is created again. A named tunnel would stay fixed but needs an account and a domain. |
| T12 | Tunnel address | (i) | The public https address phones use to reach rc, for example `solid-carry-aids.trycloudflare.com`. It changes when the tunnel is created again. | The app stores it in the pairing code as the `wss://…/v1` form. |
| T13 | Why the address changes | (i) | cloudflared gets a new name every time it starts. That happens after a restart, or when Cloudflare deletes a quick tunnel that stayed disconnected too long. | rc also restarts cloudflared by itself after 3 failed health checks, but only when cloudflared says it is connected to Cloudflare. If the computer is just offline, rc leaves it alone so the name stays. |
| T14 | cloudflared | Term | cloudflared is Cloudflare's small program that creates the tunnel. rc starts it and watches it. | rc runs it over HTTP/2 (TCP), because some Wi-Fi networks block the default QUIC (UDP) and cloudflared would retry forever. |
| T15 | Reachable | (i) | rc fetched `/healthz` through the public tunnel address and got `ok`. So the path from the internet to rc works. | rc repeats this every 60 seconds, with a 5-second timeout. "Not reachable" can mean the computer is offline or the tunnel is restarting. |
| T16 | Resolves (DNS) | Term | DNS is the internet's phone book: it turns a name into an IP address. A brand-new tunnel name can take a short time to appear in it. | rc asks public DNS resolvers, not your own network, with a 5-second limit. If it fails, wait a minute and run the check again. |
| T17 | Tunnel address history | (i) | A list of tunnel addresses rc has used, newest first. It shows when the address changed and which one is current. | Kept on disk, so it survives an rc restart. History starts on the date shown. **[spec]** |
| T18 | Phone address (wss) | Term | `wss://…/v1` is the tunnel address in the form the app uses. `wss` is a secure WebSocket, one live link that stays open. | Same host as the https address; `/v1` is the protocol version path. |
| T19 | Last phone address | Term | The tunnel address a phone last connected through. rc compares it with the current address to tell if a phone has an old one. | If no phone has ever connected, this check is skipped. **[spec]** |
| T20 | Port | Term | A port is a numbered door on this computer. rc uses 7420 for phones, 7421 for cloudflared's status and 7422 for this admin page. | Only 7420 is given to the tunnel. That is why this page cannot be reached from outside. |

### 3.3 Pairing and tokens

| ID | Label | Type | Tooltip | Learn more |
|---|---|---|---|---|
| T21 | Pairing code | (i) | The QR code and its text. It holds the tunnel address, the token, the computer name and its ID. Anyone who gets it can control this computer. | The text form is JSON starting with `{"v":2`. It is the same code `rc pair` prints. |
| T22 | Token | Term | The token is the secret inside the pairing code. A phone proves it is allowed to connect by sending it. | It is 64 hexadecimal characters stored in `~/.remote-control/config.json`. With it, a phone can use terminals, files and git on this computer. |
| T23 | Show for 60 s | (i) | The QR hides after 60 seconds, when you leave the tab or when you leave the page. This limits who can photograph it. | It hides because the pairing code is a password in picture form. |
| T24 | Copy pairing code | Term | Copies the code as text. It can end up in your clipboard history, so paste it only into the app. | The page tries to clear the clipboard after 60 seconds, but a clipboard manager may keep a copy. **[spec]** |
| T25 | Rotate token | (i) | Rotating creates a new token and signs out every phone at once. Use it if a phone is lost or the code was shared. | After rotating, scan the new code on each phone you still use. For 10 minutes, an old token from a phone is refused without counting as a guess. **[spec]** |
| T26 | QR may be out of date | Text | Show this as visible text. It appears when the page lost its link to rc, so the tunnel address may have changed. | Never hide this. See section 5. |

### 3.4 Signing in to the portal

| ID | Label | Type | Tooltip | Learn more |
|---|---|---|---|---|
| T27 | `rc admin` | Term | A command you run in a terminal on this computer. It opens this page and signs you in with a one-time code. | It never prints the pairing token. If rc is not running, it says so instead of making a code. |
| T28 | Sign-in code | Term | A random code that works once and expires after 60 seconds. It travels in the part of the link after `#`, which browsers never send to a server. | Because it is one-time, a copy in your browser history is harmless after a minute. |
| T29 | This computer only (local-only) | (i) | This page listens on the *loopback* address (127.0.0.1), which only programs on this computer can reach. The tunnel never points at it. | Loopback is the computer talking to itself. This is why nobody on the internet, and not even your phone, can open this page. |
| T30 | localhost | Term | `localhost` means this computer itself. `127.0.0.1` is the same place written as numbers. | Use `localhost`. The page does not work at `[::1]`, because it listens on IPv4 only. |
| T31 | Signed in | (i) | You are signed out after 30 minutes of no use, or after 8 hours in total. Only one browser can be signed in at a time. | Restarting rc signs you out. A new `rc admin` replaces the old sign-in. |

### 3.5 Power and sleep

| ID | Label | Type | Tooltip | Learn more |
|---|---|---|---|---|
| T32 | Keep awake | (i) | While on, rc asks the operating system not to sleep, so your phone can always reach the computer. It cannot stop sleep that Windows forces, such as a critical battery. | With close-lid protection on, rc holds it for as long as rc runs. With it off, rc holds it only while an agent is working. |
| T33 | Close-lid protection | (i) | When on, closing the lid does not put the computer to sleep. rc changes the lid setting and puts it back when it stops. | On Windows rc sets "lid close action" to "do nothing" for both plugged-in and battery. On macOS it uses `pmset disablesleep` (needs a sudo rule). On Linux it holds a systemd inhibitor. |
| T34 | Lid action | Term | A Windows setting that says what happens when you close the lid: nothing, sleep, hibernate or shut down. rc temporarily sets it to "do nothing". | rc saves your original value in a file, so it can restore it even after a crash. |
| T35 | Method | Term | How rc keeps the computer awake on this system. The name changes by operating system. | `powercfg` on Windows and WSL, `pmset` on macOS, `systemd-inhibit` on Linux. |
| T36 | powercfg | Term | `powercfg` is the Windows command-line tool for power settings. rc uses it to change the lid action and to read it back. | rc reads with `powercfg /qh`, because many laptops hide this setting from the normal `/q` view. |
| T37 | PowerShell helper | Term | A small hidden PowerShell process that tells Windows "the system is in use". Windows then does not start idle sleep while it runs. | It calls `SetThreadExecutionState` with `ES_CONTINUOUS \| ES_SYSTEM_REQUIRED` and exits when rc exits. **[Windows]** This blocks idle sleep only. It does not block critical-battery sleep or a program that asks Windows to sleep. |
| T38 | WSL | Term | WSL (Windows Subsystem for Linux) runs Ubuntu inside Windows. rc runs in Ubuntu, and reaches Windows' `powercfg` and PowerShell through it. | If WSL starts before Windows is ready to answer these calls, rc retries after 1 minute, then 2, up to 10. |
| T39 | Interop | Term | WSL's bridge that lets Ubuntu start Windows programs such as `powercfg.exe`. If it is off, rc cannot control Windows power settings. | The power history needs it too ("unavailable" in the error list). |
| T40 | Protected | (i) | rc holds the computer awake and the lid action is "do nothing". You can close the lid and rc stays reachable. | Low battery can still put Windows to sleep. |
| T41 | Not protected | (i) | rc asked for lid protection, but the operating system refused. The reason is shown next to it. | Common reasons: Windows power settings locked by your company, a missing macOS sudo rule, or Linux polkit refusing. rc tries again later. |
| T42 | Paused (no phone) | (i) | You set rc to stop lid protection after no phone is connected and no agent is working for a while. Protection returns when a phone connects. | The choices are 15, 30, 60 or 120 minutes. The setting name in the app is "keep awake after you leave". |
| T43 | Starting | Term | Lid protection is wanted but not on yet. This normally lasts a few seconds after rc starts. | If it stays like this, open Diagnose. |
| T44 | Battery | (i) | Charge level and charging state, read by rc. Some computers have no battery sensor, so it shows "No battery information" instead of 0%. | Read on macOS and on Linux/WSL from `/sys/class/power_supply`. The first reading can be missing for a few seconds. |
| T45 | Critical battery | (i) | Windows has a "critical battery level". At that level it takes an action, often sleep or hibernate, whatever your other settings say. | You set the level and action in Windows power options. Run the command on the Power page to read them. **[Windows]** rc does not know the percentage. |
| T46 | Sleep reason: critical battery | Term | Windows slept because the battery reached its critical level. Close-lid protection does not stop this. | Keep the charger plugged in. |
| T47 | Sleep reason: a program asked Windows to sleep | Term | A program called Windows' sleep function (`SetSuspendState`). This is the "application" reason. Keep awake does not override an explicit request. | Examples: another power tool, an update, a script. **[Windows]** Confirm the exact event mapping before shipping. **[spec]** |
| T48 | Sleep reason: idle | Term | Windows slept because the computer had no activity for the set time. Keep awake blocks this while rc runs. | An idle sleep after keep awake was on suggests the helper failed. Check the Keep awake status. |
| T49 | Sleep reason: lid | Term | Windows slept because the lid was closed while the lid action was "sleep". Close-lid protection prevents this. | If it shows up while protection was on, protection was not active at that time. |
| T50 | Sleep and wake history | (i) | A timeline from the Windows System event log for the last 7 days (up to 200 events). rc reads it only when you open this page. | It uses a fixed PowerShell command with a 10-second limit, and caches the result for 60 seconds. **[spec]** |
| T51 | rc did not run | (i) | rc checks its own clock every 5 seconds. A gap longer than 30 seconds means rc was not running, most likely because the computer slept. | This is a guess, so the wording says "probably". Windows events confirm it when they exist. |
| T52 | You run this yourself | Text | Show as visible text next to every copyable command. The portal only shows commands. It never runs them. | Reason: running system commands from a web page would make the page a target for attacks. **[spec]** |

### 3.6 Failed attempts and blocking

| ID | Label | Type | Tooltip | Learn more |
|---|---|---|---|---|
| T53 | Failed connection attempts | (i) | Times a device connected with a wrong token in the last hour. A phone that was just un-paired by a token rotation can cause a few. | rc counts them by IP address. The tunnel address is public, so guessing a token must be slow. |
| T54 | Blocked IP address | (i) | An IP address that sent 5 wrong tokens within 10 minutes. rc refuses it for 1 hour. | The block clears by itself. The remaining time is shown. |
| T55 | Alarm | (i) | The alarm is raised when 50 wrong tokens arrive from any addresses within 1 hour. It means someone may be guessing. | If this appears and you did nothing, rotate the token. |
| T56 | IP address (masked) | Term | The address a device connects from, as Cloudflare reports it. The end of it is hidden on this page. | A phone on mobile data shows the carrier's address, which changes often. rc reads it from the `CF-Connecting-IP` header. **[spec: masking rule]** |
| T57 | Counting (2 of 5) | Term | This IP address has sent 2 wrong tokens in the last 10 minutes. At 5 it is blocked. | Counts expire 10 minutes after each try. |

### 3.7 Page behaviour

| ID | Label | Type | Tooltip | Learn more |
|---|---|---|---|---|
| T58 | Live | (i) | The page receives changes from rc as they happen, at most one update per second. If nothing arrives for 35 seconds it reconnects. | After the computer sleeps the link is often dead without the browser noticing, so the page watches for silence. |
| T59 | As of (stale data) | Term | The data shown is older than its normal refresh time. The time tells you how old it is. | Greyed values mean the page lost its link to rc. |
| T60 | Why Diagnose cannot see sleep now | Text | Show as visible text on the Diagnose page. The checks run on the computer, so they cannot run while it sleeps. | See section 4.6. |
| T61 | `daemon.log` | Term | rc's log file in `~/.remote-control/`. It has no log levels and is not rotated yet. | It contains `[rc]` lines and cloudflared output. The token is never written to it. |

**Count:** 61 entries (T01 to T61). Entries typed *Text* (T26, T52, T60) are listed so no one hides them in a tooltip by mistake.

---

## 4. Rewritten copy, screen by screen

Conventions: `[Button]`, *italic = secondary text*, `monospace` = literal. "State" lines show wording per status.

### 4.1 Shell (all pages)

| Element | Copy |
|---|---|
| Brand | rc Admin |
| Nav | Overview · Pair a phone · Connection · Power · Diagnose |
| Nav, later | *Coming later:* Sessions · Usage · Logs · Settings |
| Theme button | Theme: dark / Theme: light |
| Footer | rc 0.1.0 · running 2 h 14 min · Signed in · This computer only |
| Live badge | Live · updated 14:22:07 |
| Stale banner | Showing data from 14:22:07. rc has not sent an update since. [Retry] |
| Disconnected banner | The page lost its link to rc. Trying again… If rc is not running, run `rc status` on this computer. |
| Session ended banner | You were signed out. Run `rc admin` to sign in again. |
| Too many tabs (429) | Too many admin tabs are open. Close one and reload. (rc allows 4 live pages.) |
| JavaScript crash fallback | This page hit an error and can't show its data. Reload it, or run `rc admin` again. |

### 4.2 Overview

**Headline logic**

| Situation | Headline | Subtitle |
|---|---|---|
| All fine | Everything rc can check looks good | The tunnel is reachable, keep awake is protected and 1 phone is connected. |
| 1 or more warnings | Working, with 2 things to check | Battery is low and the tunnel address changed 3 h ago. See the cards below. |
| Problem found | Your phone probably can't connect | The tunnel isn't reachable. Run the checks to find out why. |
| Data missing | rc can't read everything yet | Some cards are still loading. |

Buttons: [Why can't my phone connect?] [Pair a phone]

**Cards**

| Card | Title | State and copy |
|---|---|---|
| rc | rc | **Running** · Running for 2 h 14 min · *Version 0.1.0 · inside WSL (Ubuntu on Windows)* · *Admin page: localhost:7422, this computer only* |
| Tunnel | Tunnel | **Reachable** · `solid-carry-aids.trycloudflare.com` · *The tunnel address changed 3 h ago. A phone that last connected before then must scan the pairing code again.* |
|  |  | **Not reachable** · *rc has an address but the public check failed. cloudflared may be restarting, or the computer is offline.* |
|  |  | **Not set up** · *rc has no tunnel address yet. Run `rc status`, then check `daemon.log`.* |
| Keep awake | Keep awake | **Protected** · *You can close the lid and rc stays reachable. Low battery can still put the computer to sleep.* · *Method: powercfg and a PowerShell helper* |
|  |  | **Off** · *Close-lid protection is off. rc keeps the computer awake only while an agent is working.* |
|  |  | **Starting** · *Protection is being turned on. This takes a few seconds.* |
|  |  | **Not protected** · *The system refused: {detail}. Keep the lid open.* · *rc will try again in about {n} min.* |
|  |  | **Paused** · *No phone has been connected for {n} min, so lid protection paused. It returns when a phone connects.* |
|  |  | **Not supported** · *Keeping awake isn't supported on this computer. Keep the lid open.* |
| Battery | Battery | **10%, charging** · *Keep the charger plugged in. If you unplug it, Windows may sleep when the battery reaches its critical level.* |
|  |  | **No battery information** · *This computer has no battery sensor that rc can read.* |
|  |  | *Checked 3 min ago* (shown only when older than 60 s) |
| Phones | Phones connected | **1 phone** · *Phone 1 · 49.36.12.x · connected 12 min ago* · [View all] |
|  |  | **No phone connected** · *Open the app on a phone that is paired, or pair a new phone.* [Pair a phone] |
| Failed attempts | Failed connection attempts | **0 in the last hour** · *No one has sent a wrong token.* |
|  |  | **3 in the last hour** · *A device sent a wrong token. If you rotated the token, an old phone can cause this.* [View details] |
|  |  | **Alarm raised** · *50 or more wrong tokens in the last hour. Someone may be guessing. Consider rotating the token.* [View details] |
| Recent events | Recent events | *Phone connected · 12 min ago* · *Tunnel address changed · 3 h ago* · *rc did not run 20:28 to 21:23 (55 min). The computer was probably asleep.* · *rc started · 2 h 14 min ago* |
|  | Empty | No events yet. Events appear when a phone connects, the tunnel address changes, or rc stops. |

**Error state of one card:** "Couldn't read {the battery}. {Reason in one line.} [Retry]" (other cards stay as they are).
**Loading:** card title and a grey skeleton; no number.

### 4.3 Pair a phone

| Element | Copy |
|---|---|
| Title | Pair a phone |
| Subtitle | Scan this pairing code with the Remote Control app. It is the same code that `rc pair` prints in the terminal. |
| Hidden state | The QR is hidden. [Show for 60 s] · *Anyone who photographs the pairing code can control this computer.* |
| Shown state | QR hides in 0:42 · Tunnel address: `solid-carry-aids.trycloudflare.com` · [Hide QR] [Copy pairing code] |
| Copy hint | This text contains the token. Paste it only into the app. The page tries to clear your clipboard after 60 seconds. |
| Copy refused | Your browser blocked copying. Select the text below and copy it yourself. |
| Address-changed warning | **The tunnel address changed at 11:05.** A phone that last connected before then still has the old address. Scan this code again on that phone. |
| Out-of-date QR | **This QR may be out of date.** The page lost its link to rc, so the tunnel address may have changed. Reload the page. |
| Tunnel down (no QR) | **There is no QR because the tunnel isn't up.** Run `rc status` to see why. `rc pair` says the same when the tunnel isn't up. |
| Steps title | On your phone |
| Step 1 | **Open Remote Control.** *Install the app first if you haven't.* |
| Step 2 | **Go to Settings and choose Scan a new pairing code.** *No camera? Choose Enter code instead and paste the pairing code you copied.* |
| Step 3 | **Point the phone's camera at the QR on this page.** *The phone connects within a few seconds and appears on the Connection page.* |
| Details rows | Computer: ACCTHNLTW0603-Raj-Gupta · Tunnel address: `solid-carry-aids.trycloudflare.com` · Phone address (wss): `wss://solid-carry-aids.trycloudflare.com/v1` · Token: hidden, inside the pairing code |
| Danger zone title | Lost a phone, or shared the pairing code by mistake? |
| Danger zone body | Rotating the token signs out every phone at once. Scan the new code on each phone you still use. |
| Button | [Rotate token…] |
| Rotate dialog title | Rotate the token? |
| Rotate dialog body | This signs out **2 phones** now. Their old token stops working. rc keeps your sessions, files and settings. You must scan the new pairing code on each phone you still use. |
| Rotate dialog not reset | Not changed: the tunnel address, the computer name, and any open agent sessions on the computer. |
| Dialog buttons | [Cancel] [Rotate token] |
| Rotate success | Token rotated. 2 phones were signed out. Scan the new pairing code on each phone. |
| Rotate error | Couldn't save the new token. The old token still works. Try again. |

### 4.4 Connection

| Element | Copy |
|---|---|
| Title | Connection |
| Subtitle | Phones that are connected now, the tunnel addresses they used, and failed connection attempts. |
| Card 1 title | Phones connected now · *updates live* |
| Columns | Phone · IP address · Connected since · Last seen |
| Row | Phone 1 · 49.36.12.x · 14:10 · 12 min ago · just now |
| Empty | No phone is connected. A phone appears here once it connects with a valid token. [Pair a phone] |
| Card 2 title | Tunnel address history · *newest first* |
| Columns | Tunnel address · First seen · Status |
| Status words | Current · Replaced |
| Footnote | The tunnel address changes when cloudflared starts again. That happens after a restart, or when Cloudflare deletes a tunnel that stayed disconnected too long. After a change, scan the pairing code again. |
| Empty | No history yet. rc started recording on 27 Dec. |
| Corrupt history | The history file couldn't be read. The current tunnel address is still shown. |
| Card 3 title | Failed connection attempts · *last hour* |
| Values | Wrong tokens: 0 · Blocked IP addresses: none · Alarm: not raised |
| Rule line | 5 wrong tokens from one IP address within 10 minutes block that address for 1 hour. 50 wrong tokens from any address within 1 hour raise the alarm. |
| Empty (no attempts) | No failed attempts in the last hour. |
| Example block title | Example only, not real data: what a guessing attempt looks like |
| Example columns | IP address · Status · Wrong tokens |
| Example rows | 203.0.113.9 · Blocked, 54 min left · 5 / 198.51.100.4 · Counting (2 of 5) · 2 |

### 4.5 Power

| Element | Copy |
|---|---|
| Title | Power |
| Subtitle | Why the computer stays awake, and why it went to sleep in the past 7 days. |
| Keep awake card | **Protected** · Closing the lid: the computer keeps running. · Method: Windows power settings (powercfg) and a PowerShell helper, reached from WSL |
| Switch | **Close-lid protection** · *Stay reachable with the lid closed. This is the same switch as in the app.* [on/off] |
| Switch off dialog title | Turn off close-lid protection? |
| Switch off dialog body | If you close the lid, the computer will sleep and your phone can't reach it. rc restores your original lid setting. |
| Dialog buttons | [Cancel] [Turn off] |
| Battery card | **10%, charging** · checked just now |
| Find-the-level block | **Find the critical battery level** · *Windows sleeps or hibernates at this level, and rc can't change that.* · `powercfg /query SCHEME_CURRENT SUB_BATTERY` [Copy] · *You run this yourself. The portal never runs it. Look for "Critical battery level" and "Critical battery action".* |
| Warning on action change | Setting the critical action to "do nothing" can lose unsaved work when the battery runs out. |
| History title | Sleep and wake history · *last 7 days · from the Windows System event log* |
| Row (sleep) | Today 20:28 · **Went to sleep** · Reason: critical battery |
| Row (wake) | Today 21:23 · **Woke up** · Asleep for 55 min. rc did not run during this time. |
| Row (app) | 27 Dec 01:32 · **Went to sleep** · Reason: a program asked Windows to sleep |
| Row (idle) | 25 Dec 17:30 · **Went to sleep** · Reason: no activity (idle) |
| Summary (computed) | 2 of the last 4 sleeps happened because the battery reached its critical level. Close-lid protection can't stop that. Keep the charger plugged in. |
| Empty history | No sleep or wake events in the last 7 days. |
| Loading | Reading the Windows event log… (this can take up to 5 seconds) |
| Error: unavailable | Couldn't start PowerShell from here. In WSL this means Windows interop is off. Everything else on this page still works. |
| Error: timeout | Windows took longer than 10 seconds to answer. Try again in a minute. |
| Error: too-large | The event log answer was too big to read. Try again later. |
| Error: no-permission | Windows didn't allow reading the System event log for this user. |
| Error: parse | Windows answered, but rc couldn't understand it. The rest of the page is fine. |
| Error: failed | The Windows event log command failed. Try again. |
| Fallback (no PowerShell) | Only rc's own gaps are shown: "rc did not run from 20:28 to 21:23. The computer was probably asleep." |

### 4.6 Diagnose: "Why can't my phone connect?"

**Page text**

| Element | Copy |
|---|---|
| Title | Why can't my phone connect? |
| Subtitle | rc runs nine checks, in the order you would try them. The first problem is shown at the top. |
| Always-visible note (above checks) | These checks run on this computer, so they can't see that it is asleep **right now**. If the app says "Computer asleep", check the battery and the lid first. |
| Result: problem | **Likely cause:** {check title result}. [Go to the fix] |
| Result: all OK | **All nine checks passed.** If the phone still can't connect, check the phone's own internet, and whether this computer is awake. |
| Button | [Run checks again] |
| Running | Running check 4 of 9… |

**The nine checks.** Each title is neutral. The sentence below it changes with the status: **OK / Warning / Problem / Unknown**.

| # | Title | OK | Warning / Problem | Unknown | Fix (for Warning / Problem) |
|---|---|---|---|---|---|
| 1 | rc is running | rc is running. Version 0.1.0, up for 2 h 14 min. | *(Problem if the page can't reach rc.)* This page can't reach rc. | n/a | Run `rc status`, then `rc supervise`. |
| 2 | A tunnel is set up | rc has a tunnel address: `solid-carry-aids.trycloudflare.com`. | **Problem:** rc has no tunnel address. cloudflared isn't running or hasn't connected yet. | rc can't read the tunnel state. | Run `rc install`, or look in `daemon.log`. |
| 3 | The tunnel is reachable | rc fetched `/healthz` through the tunnel and got `ok`. | **Problem:** rc knows the address, but the public check failed. cloudflared may be restarting, or this computer is offline. | The check has not run yet. It runs every 60 seconds. | Wait a minute, then run the checks again. |
| 4 | The tunnel name resolves (DNS) | Public DNS knows the tunnel name. | **Problem:** Public DNS doesn't know the tunnel name yet. A new tunnel can take a short time to appear. | The DNS check took longer than 5 seconds. | Wait a minute and run again. |
| 5 | The tunnel address matches your phone | Your phone last connected through the current tunnel address. | **Problem:** Your phone last used `workflow-sleeping-ending`. The current address is `solid-carry-aids`. | No phone has connected yet, so rc can't compare. | Scan the pairing code on the Pair a phone page. [Go to Pair a phone] |
| 6 | Phones use the right token | 0 wrong tokens in the last hour. | **Warning:** A phone sent a wrong token {n} times. If you rotated the token, that phone needs the new pairing code. | rc has no counter yet (just started). | Scan the new pairing code on that phone. |
| 7 | Keep awake | Keep awake is protected. You can close the lid. | **Problem:** {detail from the system}. Close-lid protection is not active. | rc can't read the keep-awake state. | Keep the lid open, or see the Power page. |
| 8 | Battery | Battery is 80%, or charging above the low level. | **Warning:** Battery is 10%. If you unplug it, Windows may sleep when the battery reaches its critical level. | No battery information on this computer. | Keep the charger plugged in. |
| 9 | Recent sleep | No gaps in the last 24 hours. | **Warning:** rc did not run from 20:28 to 21:23. The computer was probably asleep. | rc can't read the sleep history here. | See the Power page for the reasons. |

Status icons always have text: **OK**, **Warning**, **Problem**, **Unknown**. The "Problem" with the lowest number is the **Likely cause** at the top. The low-battery threshold for "Warning" is a design decision (Q3).

### 4.7 Sign in

| Element | Copy |
|---|---|
| Title | You were signed out |
| Subtitle | To protect the pairing token, this page signs you out after 30 minutes without use. To sign in again, run one command on this computer. |
| Command | `rc admin` [Copy] |
| Note | The sign-in code works once and expires after 60 seconds. |
| Step 1 | Open a terminal on this computer. |
| Step 2 | Run the command above. It opens this page and signs you in. |
| Step 3 | If the browser doesn't open, copy the link the command prints and paste it into a browser on this computer. |
| rc not running | If the command says rc isn't running, run `rc status` first, then `rc supervise`. |
| Footer | This page opens only from this computer. It can't be reached through the tunnel or from your phone. |
| First visit (never signed in) | Title: **Sign in to rc Admin** · Subtitle: Run the command below on this computer. It opens this page and signs you in. |
| Code expired | That sign-in code has expired or was already used. Run `rc admin` again. |
| Too many wrong codes | Too many wrong sign-in codes. Wait 60 seconds, then run `rc admin` again. |

---

## 5. Tooltip UX guidance

### 5.1 Which pattern to use

| Pattern | Use it for | Example |
|---|---|---|
| **Inline (i) icon** after a label | Card titles, table column headers, switch labels, headline numbers. Anything where the label is a noun the reader already scans. | "Keep awake (i)", "Failed connection attempts (i)", "Last seen (i)" |
| **Dotted-underline term** in running text | A technical word inside a sentence the first time it appears on a page. | "…through a **quick tunnel**…", "…runs in **WSL**…", "…**powercfg**…" |
| **Visible text** (never a tooltip) | Anything the user must read to avoid harm or loss, any instruction, any limitation of the page, any consequence of a button. | See 5.2 |

Do not use both icons on the same word. Use the dotted term for the first occurrence in a paragraph, then plain text for repeats. In headers and labels, use (i).

### 5.2 What must stay visible (never hidden)

- "Diagnose can't see a computer that is asleep right now" (T60).
- "You run this yourself. The portal never runs it." (T52).
- "QR may be out of date" and "The tunnel address changed, scan again" (T26, section 4.3).
- Consequences of Rotate token and Turn off close-lid protection (shown in the dialog).
- What to do next: every fix, command and button label.
- Any error, warning or alarm state, and the reason behind "Not protected".
- That a value is an example (Connection example block) or that data is old ("as of").
- The warning that a copied pairing code contains the token.
- The rule values the user may act on (5 per 10 min, 1 hour, 50 per hour): visible once as a rule line; the tooltip may repeat them.

### 5.3 Content rules

1. Two short sentences at most, about 200 characters. The first says what it is. The second says why it matters.
2. Plain text only: no links, buttons or formatting inside a tooltip. Put "Learn more" in an expandable line under the element, or on a Glossary page.
3. Same wording everywhere. All copy lives in one dictionary keyed by ID (T01…T61). A unit test checks length, sentence count and that every ID used on a page exists.
4. Don't repeat the visible label. "Alarm: an alarm is raised when…" is waste.
5. Mark unverified claims ([spec], [Windows]) in the source dictionary, not on screen. Remove the marker only after checking.

### 5.4 Keyboard and screen reader

- Build every trigger as a real `<button type="button">` (for the (i) icon and the dotted term). Not a `<span>` with a hover handler. It is then focusable and reachable with Tab.
- Accessible name: `aria-label="What is {label}?"` for the icon. For the dotted term, the visible word is the name.
- Link trigger and bubble with `aria-describedby` and give the bubble `role="tooltip"`. Keep the bubble in the DOM, hidden with a CSS class, so the reference stays valid.
- Open on keyboard focus and on hover. Close on `Esc`, on blur and on click outside. `Esc` must close it without moving focus.
- Follow WCAG 1.4.13: the bubble is **dismissible** (`Esc`), **hoverable** (the pointer can move onto it without it closing) and **persistent** (stays until dismissed, focus moves or the pointer leaves both).
- Delay 300 ms on hover to avoid flicker while the mouse crosses the page. No delay on focus.
- Bubble width about 280 px (up to 46 characters per line), 13 to 14 px text, contrast at least 4.5:1 against its background in both themes.
- Never put a tooltip on a disabled control. Show the reason as visible text next to it.
- Respect `prefers-reduced-motion`: no slide or fade longer than 100 ms.

### 5.5 Touch

- This page is for a computer, but a touch laptop or tablet may open it. Tap on the trigger opens the bubble, tap again or tap elsewhere closes it. Only one bubble is open at a time.
- The hit area of the (i) icon is at least 24 × 24 px (WCAG 2.2 target size) and 44 × 44 px with padding when touch is detected.
- Never rely on hover for any information (the visible-text list in 5.2 is the safety net).

### 5.6 Fit with the security design

- The page's CSP has no `'unsafe-inline'`, and the spec bans `innerHTML`. Build the bubble with `createElement` and `textContent`, style with CSS classes, and position with the DOM `.style` property (allowed). Tooltip text is a fixed local string, but the portal also shows text from the computer (names, logs). Never put that text in a tooltip through HTML.
- Do not load an external tooltip library. Write about 60 lines of plain JS, or use the native Popover API where the browser supports it.
- Tooltips must not carry the token, a sign-in code or a full IP address.

### 5.7 Suggested scale

Plan for about 25 (i) icons and 15 dotted terms on Overview, Pair, Connection, Power and Diagnose in total. If one page ends up with more than about 8 triggers, the visible text is probably too dense or the labels too vague. Fix the label first.

A **Glossary** page (all T-entries, searchable, with "Learn more" text) gives new users a place to read, and gives each tooltip a stable target. That is a feature, so it is only a suggestion here.

---

## 6. Open questions for you

- **Q1. Headline rule.** Should the Overview headline follow the worst card (my recommendation), or always show a green headline?
- **Q2. IP masking.** The spec says "last part masked" (`49.36.12.x`). The designs mask two parts (`49.36.x.x`) in one place and none in another. This page only opens on the computer, so full IPs may be more useful. Which do you want?
- **Q3. "Low battery" threshold.** Not in code or spec. I suggest Warning when the battery is 20% or less and not charging, and a softer note when it is charging. This is a product choice.
- **Q4. Sleep-reason wording.** T46 to T49 describe Windows in general. Re-check each wording once the real event IDs and providers are confirmed (the spec itself says they are unverified).
- **Q5. `launch code` vs `sign-in code`.** The spec says "launch code" and the sign-in screen says "sign-in code". I chose **sign-in code** for users and kept `launch code` as the internal name. Tell me if you prefer one name everywhere.

## 7. Items to fix in the designs (not just words)

1. Diagnose subtitle says it stops at the first problem, but shows all nine rows (section 1.2).
2. Power summary "3 of the last 5 sleeps…" does not match the 4 rows shown, and calls idle sleep "not caused by the lid", which keep awake could have prevented.
3. Overview B shows a green "Your phone can reach this computer" next to two warnings.
4. "Signed in · ends in 29:41" implies a fixed end, but the 30 minutes reset on use.
5. The Connection "example" block needs a clear "Example only" tag.
6. The screens use `<div>` for navigation tabs. They need links or buttons so the keyboard works.
