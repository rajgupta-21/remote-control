# Setup

## 1. On the Mac (once)

1. **Log in to kiro:** `kiro-cli login`
2. **Install Tailscale:** download from https://tailscale.com/download/mac, open it, sign in.
3. **Install the daemon:**
   ```bash
   cd daemon
   npm install
   npm link          # gives you the `rc` command
   rc install        # runs rc in the background at login; offers the lid-closed option
   rc status         # check everything is green
   ```
4. **Pair:** `rc pair` shows a QR code. Keep it private: it lets a phone control this Mac.

## 2. On the Android phone (once)

1. Install **Tailscale** from the Play Store and sign in with the **same account** as the Mac.
2. Install the Remote Control app (see "Install the app" below, added with the Android build).
3. Open the app → scan the QR from `rc pair`.

## Troubleshooting

| Symptom | Fix |
|---|---|
| `rc pair` says Tailscale is not running | Open Tailscale on the Mac and sign in, then `rc install` again (restarts rc). |
| App says "Not logged in — run kiro-cli login" | Run `kiro-cli login` on the Mac. |
| App says "Laptop asleep" | The Mac is asleep or offline. Open the lid / wake it. |
| Tasks stop when the lid closes | You skipped the lid-closed rule. Run `rc install` again and answer `y`, or keep the lid open. |
| Pairing a new phone | `rc pair` again. To revoke all phones, delete `~/.remote-control/config.json` and `rc install` again (new token). |
| Remove everything | `rc uninstall`, then `sudo rm /etc/sudoers.d/remote-control` if you added the lid rule. |

## Check it works (developer)

With `rc start` running (or installed): `node daemon/scripts/smoke.ts` → prints `SMOKE OK`.
