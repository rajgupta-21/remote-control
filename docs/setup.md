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

The Terminal tab uses a prebuilt PTY module (`@lydell/node-pty`, installed by `npm install`) — no compiler needed on macOS, Linux, WSL or Windows. If it can't load, terminals still work in a simpler "basic" mode (no line editing; the app labels it).

### Preview

The Preview tab opens a dev server running on the computer through its own temporary Cloudflare link (a second `cloudflared`, started only when you open Preview). Only the app can load it: every request needs a secret cookie that changes each time you open the preview. Third-party sign-in (Google/GitHub OAuth) won't work in previews, because those providers only return to registered addresses.

### Optional: GitHub CLI for "Create PR"

The Git tab's **Create PR** uses the GitHub CLI on the computer: install `gh` and run `gh auth login` once. Without it the app opens GitHub's compare page in your browser instead. Push, pull and fetch use your existing git credentials (ssh keys or a credential helper); the daemon never prompts, so a missing login shows up as an error in the app.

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

Open the app and scan the QR from `rc install` (or run `rc pair` any time). Keep the code private: it lets a phone control the computer.

**The tunnel address changes when the computer restarts** (and if the tunnel ever crashes). Daemon restarts and updates keep it. When it changes, the app shows "Its address changed" — run `rc pair` on the computer and scan again.

## Optional features

- **Voice input** uses the phone's speech recognizer. Allow the microphone when asked. "On-device only" in Settings keeps audio off the network (needs the offline language pack).
- **Separate worktree** (new-session sheet) runs the session on its own branch in `../.rc-worktrees/`. When you end it, choose Keep, Merge into the base branch, or Delete.
- **Preview errors** (Settings → Notifications) notifies you when a previewed app gets a 5xx or a failed request, at most once per 30 s per preview.

## Commands

| Command | What it does |
|---|---|
| `rc install` | Set up cloudflared and the start-at-login services, then show the QR |
| `rc pair` | Show the pairing QR for the current tunnel address |
| `rc status` | Tunnel address and health, services, keep-awake method, CLI logins, warnings |
| `rc uninstall` | Remove the services and restore any lid setting we changed |
| `rc start` / `rc tunnel` / `rc supervise` | What the services run; you rarely need these by hand |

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
| Remove everything | `rc uninstall`; on macOS also `sudo rm /etc/sudoers.d/remote-control` if you added the lid rule. |

## Check it works (developer)

With the services running: `node daemon/scripts/smoke.ts` → `SMOKE OK` (local), and `node daemon/scripts/smoke.ts --tunnel` → `SMOKE OK` through the public URL.
