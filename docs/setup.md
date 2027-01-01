# Setup

Remote Control has two parts: the **daemon** (`rc`) on your computer and the **Android app**. They talk through a free Cloudflare quick tunnel — no VPN app, no Cloudflare account. Nothing here needs admin rights; the one optional admin step (macOS lid-close) is clearly marked.

You need **Node 22.18 or newer** on the computer, plus `kiro-cli` and/or Claude Code, logged in.

## 1. Install the daemon

### macOS

```bash
kiro-cli login            # and/or: claude auth login
cd daemon
npm install
npm link                  # gives you the `rc` command
rc install
```

`rc install`:
1. Downloads `cloudflared` into `~/.remote-control/bin` if it isn't installed (or install it yourself: `brew install cloudflared`).
2. Registers two LaunchAgents — the daemon and the tunnel — so both start at login and restart if they stop.
3. Optionally (admin password) adds one sudo rule so tasks keep running with the lid closed. Say no if you don't have admin; tasks still run while the lid is open.
4. Waits for the tunnel and shows the pairing QR.

### Windows laptop with WSL (Ubuntu)

Run everything **inside Ubuntu**, where your projects, `kiro-cli` and `claude` live:

```bash
# in the Ubuntu terminal
curl -fsSL https://deb.nodesource.com/setup_22.x | sudo -E bash - && sudo apt-get install -y nodejs   # if Node < 22.18
kiro-cli login            # and/or: claude auth login
cd daemon && npm install && npm link
rc install
```

`rc install` adds a per-user Windows start-up entry (no admin) that launches a hidden `wsl.exe … rc supervise` at login. That keeps Ubuntu running and restarts the daemon and the tunnel if they stop. While close-lid protection is on (Settings, on by default), a small PowerShell helper keeps Windows awake and the daemon sets the lid action to "do nothing" — restored when you turn it off or the daemon stops. It reads the setting with `powercfg /qh`, because many laptops hide it. If your company locks power settings, the app shows "keep the lid open".

### Linux (desktop)

Same as WSL without the Windows parts. With systemd, `rc install` creates two user units (`remote-control.service`, `remote-control-tunnel.service`); `loginctl enable-linger $USER` keeps them running when you log out. Without systemd it adds an autostart entry running `rc supervise`. Keep-awake and lid-close use `systemd-inhibit`. Blocking the lid switch needs polkit permission, which a background user service may not get; then Settings says so. To always ignore the lid instead, set `HandleLidSwitch=ignore` (and `HandleLidSwitchExternalPower=ignore`) in `/etc/systemd/logind.conf` and run `sudo systemctl restart systemd-logind` (admin).

### Windows (no WSL)

Works the same way as WSL (start-up entry + `rc supervise`), with `cloudflared.exe` downloaded or installed via `winget install --id Cloudflare.cloudflared`. Less tested than macOS and WSL.

### Terminals

The Terminal (the >_ button in a session's header) uses a prebuilt PTY module (`@lydell/node-pty`, installed by `npm install`) — no compiler needed on macOS, Linux, WSL or Windows. If it can't load, terminals still work in a simpler "basic" mode (no line editing; the app labels it).

### Preview

Preview (the globe button in a session's header) opens a dev server running on the computer through its own temporary Cloudflare link (a second `cloudflared`, started only when you open Preview). Only the app can load it: every request needs a secret cookie that changes each time you open the preview. Third-party sign-in (Google/GitHub OAuth) won't work in previews, because those providers only return to registered addresses.

### Optional: GitHub CLI for "Create PR"

The repository view's **Create PR** (Changes → tap the branch) uses the GitHub CLI on the computer: install `gh` and run `gh auth login` once. Without it the app opens GitHub's compare page in your browser instead. Push, pull and fetch use your existing git credentials (ssh keys or a credential helper); the daemon never prompts, so a missing login shows up as an error in the app.

## 2. Install the app

Build it on the Mac (Java 21 and the Android SDK are already set up by the build):

```bash
cd android
./gradlew :app:assembleRelease
# → android/app/build/outputs/apk/release/app-release.apk
```

Then pick one:

- **USB:** enable *Developer options → USB debugging* on the phone, plug in, and run
  `~/Library/Android/sdk/platform-tools/adb install -r android/app/build/outputs/apk/release/app-release.apk`
- **File:** copy `app-release.apk` to the phone, open it from the Files app and allow *Install unknown apps* once.

Updating: build again and install over the top — your pairing is kept.

## 3. Pair

Open the app and scan the QR from `rc install` (or run `rc pair` any time). Keep the code private: it lets a phone control the computer. A code adds **one** phone and works for 10 minutes; run `rc pair` again for the next phone.

Each phone gets a key of its own that can't be copied out of it. From then on only the phones on the list can connect, so an older version of the app has to be updated and paired again. See and remove phones in the app (Settings → Phones of this computer) or with `rc phones`. A removed phone is cut off at once.

**The tunnel address changes when the computer restarts** (and if the tunnel ever crashes). Daemon restarts and updates keep it. When it changes, the app shows "Its address changed" — run `rc pair` on the computer and scan again.

### A second way in: the relay

Some networks (many offices) block the port the tunnel needs, 7844. The relay is a small program in your own free Cloudflare account that works on port 443, like any website. The phone uses whichever way answers first and changes over by itself. No extra app is needed on the phone.

1. Create a free account at [dash.cloudflare.com](https://dash.cloudflare.com/sign-up).
2. Run `rc relay setup`. A browser window asks you to log in to Cloudflare. The command puts the relay online and saves its address and a random key in `~/.remote-control/relay.json`.
3. Restart rc, run `rc pair` and scan the code. After that the phone learns new tunnel addresses by itself, so you don't have to scan again.

To see which ways a network allows, run `node daemon/scripts/netcheck.ts` on it. On a company network, check first that your IT rules allow this.

What it can't do: reach a computer that is asleep, switched off or without internet. Preview, board links and webhooks still use the tunnel only. The free Cloudflare plan allows 100,000 requests a day, far more than chatting needs.

## Optional features

- **Voice input** uses the phone's speech recognizer. Allow the microphone when asked. "On-device only" in Settings keeps audio off the network (needs the offline language pack).
- **Separate worktree** (new-session sheet) runs the session on its own branch in `../.rc-worktrees/`. When you end it, choose Keep, Merge into the base branch, or Delete.
- **Preview errors** (Settings → Notifications) notifies you when a previewed app gets a 5xx or a failed request, at most once per 30 s per preview.
- **Copy from the chat**: long-press a message to select text; long-press a tool line for "Copy file name", "Copy path" or "Copy command"; code blocks have a copy button.
- **Updating rc**: Computer tab → rc on this computer → Check for updates, or `rc update` on the computer. rc fast-forwards its git checkout, checks the new code (typecheck, and a test start on a spare port), and goes back to the old version by itself if anything fails. It refuses while the rc folder has local changes, and asks first while an agent is working. If you started rc by hand (`rc start` in a terminal), restart it yourself afterwards. rc also checks every 12 hours and notifies you when an update is available.
- **Schedules** (Sessions → Schedules) run an agent on a timer (every N minutes, daily, weekdays, weekly or a custom cron), on a new commit, on changed files, when a test command starts failing, or on a signed webhook. Each run is a normal session tagged with the schedule name. Every run has a time limit (default 30 min) and optional cost limits; a run waiting on an approval for 30 min is stopped and marked "needs you". At most 2 scheduled runs go at once, and "Pause all" stops new ones. "Ask before: nothing" is only allowed when the run uses its own worktree. The morning report sums up the night's runs at a time you choose. Schedules live in `~/.remote-control/schedules.json`, runs in `runs.json`.
- **Webhooks**: a schedule with the "Webhook" rule shows a secret. Send `POST <your tunnel address>/hook/<schedule id>` with header `X-RC-Signature: sha256=<HMAC-SHA256 of the body with the secret>`, for example `curl -X POST -H "X-RC-Signature: sha256=$(printf '%s' "$BODY" | openssl dgst -sha256 -hmac "$SECRET" | cut -d' ' -f2)" -d "$BODY" "$URL"`. The body reaches the agent as data, never as instructions. The tunnel address changes when the computer restarts.
- **Boards** (Design → Boards) put designs, wireframes and images on one canvas with arrows, comments and approvals. They are saved in the project under `.rc/boards/`, which rc adds to `.git/info/exclude` so client names and comments are not committed by accident (remove that line if you want boards in git). Owners can send open comments to the agent for a new design version, turn a comment into a GitHub issue (needs `gh`) or a session, edit wireframes, use the AI helpers (fill a frame, hi-fi, loading/empty/error states, review, sitemap from code, sketch to wireframe, components from code, task plan), build every approved screen (one worktree and pull request per screen, 2 at a time), apply design tokens to the code, and export a sign-off sheet or the whole board as one HTML file.
- **Board links** (inside a board → Share) let a client open the board in any browser with no app or account: view only, comment and approve, or edit (each edit waits for your OK). Each link has its own server and its own Cloudflare tunnel, separate from the one your phone uses, so a leaked link cannot reach sessions, files, terminals or git. Links expire (default 7 days, max 30), can have a passcode, can be revoked at any time, and stop when rc restarts. The board is reachable only while this computer is on and awake.
- **Watch the agent's browser**: ask an agent to do something on a website. A card with the site and the current step appears in the chat; nothing is streamed until you tap **Watch live**, and it stops when you leave that page. **Take over** lets you tap, scroll and type yourself, for example to log in or to pay; **Hand back** lets the agent go on. The button with the phone on its side turns the view to landscape, the lock keeps a finger from touching the page while you zoom. It needs Chromium once: `rc browser setup` (about 180 MB). The browser is hidden, and some sites (many ticket and bank sites) refuse such browsers.
- **Landscape and lock**: the preview has the same landscape button. On a board, the lock above the zoom buttons keeps screens in place, so you can zoom and move around freely.
- **Recap**: when you come back to the app, it shows what each session did while you were away.

## Commands

| Command | What it does |
|---|---|
| `rc install` | Set up cloudflared and the start-at-login services, then show the QR |
| `rc pair` | Show the pairing QR for the current tunnel address |
| `rc phones` / `rc phones remove <number>` | The phones that may use this computer; remove one |
| `rc browser setup` | Download the browser for agents (once, about 180 MB) |
| `rc admin` | Open the admin portal in your browser on this computer (see below) |
| `rc relay setup` / `status` / `off` | Set up, check or remove the relay (restart rc after setup or off) |
| `rc status` | Tunnel address and health, services, keep-awake method, CLI logins, warnings |
| `rc uninstall` | Remove the services and restore any lid setting we changed |
| `rc update` | Update rc from git with a check and automatic rollback (`--check` only reports, `--force` updates even while an agent works, `-y` skips the question) |
| `rc start` / `rc tunnel` / `rc supervise` | What the services run; you rarely need these by hand |

## Admin portal (on the computer)

`rc admin` opens a web page for checking rc from the computer itself: health at a glance, a pairing QR, connected phones, keep-awake and battery, sleep history, and a "Why can't my phone connect?" checker.

1. Run `rc admin` in a terminal on the computer where rc runs. It prints a link and tries to open your browser.
2. The link works once and only for 60 seconds. If it expired, run `rc admin` again.
3. Use `localhost` or `127.0.0.1`. The portal listens on port 7422 of this computer only; it is not reachable through the tunnel or from the phone.
4. The session ends after 30 minutes without use, after 8 hours, or when rc restarts.

Turn it off with `"adminPortal": false` in `~/.remote-control/config.json`. Change the port with `"adminPort"`. The portal is read-only except for three actions that ask you to confirm: rotate the token, turn close-lid protection off, and sign out. Sleep history and the critical battery level are read on Windows (including WSL) only. It also has Activity (sessions and usage), Logs (a text filter over `daemon.log`), a downloadable diagnostics file with secrets removed, an update banner, and optional browser alerts while the tab is open.

## Troubleshooting

| Symptom | Fix |
|---|---|
| App says "Its address changed" | The computer restarted. Run `rc pair` and scan again. |
| `rc pair` says the tunnel isn't up | `rc status`; check `~/.remote-control/daemon.log`. On macOS/Linux the services restart it within seconds. |
| App says "Not logged in — run kiro-cli login" | Run `kiro-cli login` (or `claude auth login`) on the computer. |
| App says "Computer asleep" | It's asleep or offline. Open the lid / wake it. |
| Settings: "On, but not protected: …" | The text says why. macOS: run `rc install` and allow the lid rule (admin). Linux: polkit refused — see the logind note above. Windows: power settings locked by your company — keep the lid open. |
| Lid closed, app says "Computer asleep" though protection was on | Check Settings shows "stays reachable". Wi-Fi must stay on with the lid closed: on battery some laptops still drop Wi-Fi; plug in to be sure. |
| `rc status` warns about many wrong codes | Someone is guessing. Delete `~/.remote-control/config.json`, run `rc install`, and pair again (new token). |
| `rc admin` says the portal is not answering | rc started before the portal existed, or `adminPortal` is false. Restart rc (`rc install` again, or restart `rc supervise`), then run `rc admin`. |
| Remove everything | `rc uninstall`; on macOS also `sudo rm /etc/sudoers.d/remote-control` if you added the lid rule. |

## Check it works (developer)

With the services running: `node daemon/scripts/smoke.ts` → `SMOKE OK` (local), and `node daemon/scripts/smoke.ts --tunnel` → `SMOKE OK` through the public URL.
