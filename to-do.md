# Admin portal: to-do

Spec: `docs/superpowers/specs/2026-12-27-admin-portal-design.md` (v2)
Reviews: `docs/superpowers/reviews/2026-12-27-admin-portal-{security,test}-review.md`

Rule for this file: an item is ticked `[x]` only after its code exists AND its test passes (`npm test` in `daemon/`).
`[ ]` = not started · `[~]` = in progress · `[x]` = done and verified · `[user]` = only the user can do it

Assumptions used for the spec's open decisions (the spec's own recommendations): Tier 1 first, plain ES modules,
wrap the existing `qrcode-terminal` encoder, admin port 7422, session kept in `sessionStorage`, local-only access.

## Phase 0: setup
- [x] to-do.md created and kept up to date
- [x] Baseline: `npm test` and `npm run typecheck` in `daemon/` green before any change

## Phase 0.5: visual design (asked for first, 2026-12-27)
- [x] Board "Admin portal – design" (id admin-portal-design-b22e7a): 3 Overview options (A sidebar, B status first, C console) + B screens: Pair, Connection, Power, Diagnose, Sign-in
- [ ] You review the screens. Phase 3 was built on option B (status first, the spec's recommendation); say if you want A or C
- [ ] Rotate-token confirm dialog and a Paper (light) check of every screen (toggle is on every screen)

## Phase 0.6: redesign v2 (2026-12-27, after your feedback on v1)
- [x] 3 review agents ran: UX writing + tooltips, UI layout + components, product features. Reports in `docs/superpowers/reviews/` (`*-ux-writing-review.md`, `*-ui-components-review.md`, `*-features-review.md`)
- [x] New board "Admin portal – design v2 (dense)" (id admin-portal-design-v2-dense-9e890b)
- [x] Screen 1 Dashboard: rail + health strip + dense grid, CSS tooltips, contrast-fixed tokens, density + theme toggle. Rendered in headless Chromium and fixed (overflow, clipping)
- [x] Playbook found: `scd-complaince/specs/2026-12-23-new-platform-ui-ux-playbook.md`. Used for structure and rules only. Colours stay rc Graphite/Paper (owner: no Niyantrak maroon)
- [x] Screen 2 Analytics (header card + toolbar card with tabs, 4 KPI tiles with tooltips, capsule/waffle charts, no donuts or gauges, no sidebar counts). Rendered at 1280 px, no script errors
- [ ] Analytics: check at 1440 px; CPU chart y-axis is 0-100% and wastes half the card (rescale to 0-50%)
- [ ] Analytics tabs Connection, Power, Agents, Security (only Overview is drawn)
- [x] Dashboard (screen 1) fixed against the playbook (v3), rendered and checked
- [x] Screen 4 Connection (v2): phones table + inspector, address history, guard, 24 h lanes
- [x] Screen 3 Pair a Phone (v1): QR with countdown, steps, before-you-scan checks, rotate
- [x] Screen 5 Power (v2): real sleep history from the Windows log; removed invented battery and tunnel details
- [x] Screen 6 Diagnose (v1): connection path + nine checks + result
- [ ] Pair: add a row at the bottom (trouble scanning, recent pairing activity); about 170 px empty at 800 px
- [ ] Diagnose: Result card is half empty; add probe timings
- [ ] Check screens 3-6 in Paper theme and at 1440 px
- [ ] Screen 6 Approvals and Sessions
- [ ] Screen 7 Automation (usage and schedules)
- [ ] Screen 8 Security and exposure
- [ ] Screen 9 Sign-in (refreshed copy)
- [ ] Screen 10 Component sheet (every component and state)
- [ ] You choose: Approve from the portal or Deny-only; always-on 60 s sampler; localStorage for preferences; local font files (these change the spec)
- [ ] Spec v3: add health strip, approvals, sessions, reachability history, exposure panel, glossary, component rules, token fixes

## Phase 1: pure modules (paused while the design is reviewed)
- [x] Constants (admin section) in `daemon/src/constants/index.ts`
- [x] `requestpath.ts` + `requestpath.test.ts` (fixes the `//[` crash)
- [x] `AuthGuard` options, `snapshot()`, pruning + tests
- [x] `saveConfig` atomic write, `loadConfig` error message, keep `adminPortal`/`adminPort`, save invented token + tests
- [x] `admin/guard.ts` + `admin-guard.test.ts` (negative matrix)
- [x] `admin/session.ts` (launch file, session, confirmId, own guard) + `admin-session.test.ts`
- [x] `admin/static.ts` + `admin-static.test.ts`
- [x] `admin/qr.ts` (matrix, `\uXXXX` escaping) + test
- [x] `admin/powerlog.ts` (runner, parsers, cache) + `powerlog.test.ts`
- [x] `admin/diagnose.ts` + `admin-diagnose.test.ts`
- [x] `admin-web-lint.test.ts` (no innerHTML family)
- [x] TEMP_PREFIXES updated for new tests

## Phase 2: state modules and portal core
- [x] `clients.ts` + `clients.test.ts`
- [x] `connhistory.ts` + `connhistory.test.ts`
- [x] `admin/bus.ts`
- [x] `admin/snapshot.ts`
- [x] `admin/events.ts` + `admin-events.test.ts`
- [x] `admin/api.ts` + `admin-api.test.ts`
- [x] `admin/launch.ts` + `admin-launch.test.ts`
- [x] `admin/index.ts` `createAdmin(deps)` + `admin-server.test.ts` (port 0, fakes)

## Phase 3: frontend (`daemon/web/admin/`)
- [x] `index.html`, `style.css`, `app.js` (ES modules, no innerHTML)
- [x] Overview screen (cards, plain-words problems)
- [x] Pair screen (QR reveal 60 s, copy code, rotate)
- [x] Connection screen (phones, address history, failed attempts)
- [x] Power screen (keep-awake, lid switch, timeline, copy-paste fixes)
- [x] Diagnose wizard (9 checks)
- [x] Loading / empty / error / stale / disconnected states on every screen
- [x] `daemon/scripts/admin-dev.ts` (fake-data harness, random port)

## Phase 4: wiring into the existing daemon (code only, no restart)
- [x] `server.ts`: `requestPath` at the 3 `new URL` calls (+ test: `//[` survives)
- [x] `server.ts`: refuse `/v1` upgrade with browser `Origin` (+ test)
- [x] `server.ts`: `ClientRegistry`, `applyLid`, `rotateToken`, previous-token grace, `broadcastMachine` -> bus, start/stop `createAdmin`
- [x] `rc.ts`: `rc admin` command, tunnel history hook
- [x] `preview.ts`: refuse daemon / metrics / admin ports (+ test)
- [x] `docs/protocol.md`: "Admin portal" section; `docs/setup.md`: how to open the portal
- [x] Full `npm test` + `npm run typecheck` green

## Phase 5: restart and manual checks `[user]`
- [user] Restart rc yourself (it cuts the rc connection, so I do not do it)
- [user] Run `rc admin`, open the portal
- [user] Manual checks (list at the end of this file)
- [user] Confirm a real phone still connects (the `/v1` Origin refusal is the thing to watch)

## Phase 6: Tier 2 (after Tier 1 is verified)
- [x] Logs tail (bounded) + text filter
- [x] Diagnostics bundle (redacted)
- [x] Update banner
- [x] Sessions and usage screens
- [x] Browser notifications (tab open)

- [x] Persisted pause history (the timeline is saved about once a minute, so a crash still shows as a gap)
- [x] Critical-battery reader (`powercfg /query`, by GUID; checked on the real laptop: 5%, hibernate)
- [x] Sleep-history parser checked against the real Windows log: it shows the 2026-12-27 critical-battery sleep (14:58 UTC) and the wake at 15:53

## Findings from the reviews: status
(filled in as items close; see "Review finding -> decision" in the spec)

## Manual checks for Phase 5 `[user]`
1. Windows browser: `http://localhost:7422/` and `http://127.0.0.1:7422/` work after `rc admin`; `http://[::1]:7422/` fails.
2. Open the public tunnel host + `/`: plain 404, no portal.
3. Pair a real phone from the portal QR and from `rc pair`.
4. Rotate token: phone disconnects, old QR dead, new QR works, phone not blocked.
5. Kill cloudflared (supervisor restarts it): new address shown, QR updates, wizard says "address changed".
6. Close lid on battery, wake: Power timeline shows the sleep.
7. Put a dummy server on 7422 before start: daemon still starts, log says portal could not.
8. Browser history and cache hold no token or QR.
