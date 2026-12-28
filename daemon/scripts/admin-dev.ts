// Opens the admin portal with FAKE data, on a random port, so the pages can be tried without a real daemon or tunnel.
//   node scripts/admin-dev.ts            (from daemon/)
// It touches nothing real: its folder is a new temp folder, the tunnel, phones and battery are made up.
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { createAdmin } from '../src/admin/index.ts';
import { AdminBus } from '../src/admin/bus.ts';
import { PowerLog } from '../src/admin/powerlog.ts';
import { Timeline } from '../src/admin/timeline.ts';
import { writeLaunch } from '../src/admin/launch.ts';
import { CriticalBattery } from '../src/admin/battery.ts';
import { AuthGuard } from '../src/authguard.ts';
import { ClientRegistry } from '../src/clients.ts';
import { ConnectionHistory } from '../src/connhistory.ts';
import type { AwakeStatus, Config, TunnelStatus } from '../src/types/index.ts';

const home = mkdtempSync(join(tmpdir(), 'rc-adm-dev-'));
const config: Config = { machineId: 'dev-machine', name: 'Dev laptop (José)', token: 'dev-token-not-real', port: 7420, recentProjects: [] };
const t0 = Date.now();

const state: { tunnel: TunnelStatus; awake: AwakeStatus; battery: number; charging: boolean } = {
  tunnel: { url: 'https://quiet-river-demo.trycloudflare.com', healthy: true },
  awake: { holding: true, lidProtected: true, method: 'powercfg' as any, lidWanted: true, reason: 'protected' },
  battery: 64, charging: false,
};

const registry = new ClientRegistry();
const fakeWs = { close() {} } as any;
registry.add(fakeWs, { ip: '49.36.12.7', host: 'quiet-river-demo.trycloudflare.com' });

const history = new ConnectionHistory(home);
history.recordTunnel({ url: 'https://old-address-demo.trycloudflare.com', healthy: true });
history.recordTunnel(state.tunnel);
history.recordPhone('quiet-river-demo.trycloudflare.com', '49.36.12.7');

const timeline = new Timeline(home);
for (let i = 0; i < 40; i++) timeline.record({ cpu: 10 + (i % 7), mem: 50, batt: 90 - i, chg: false, up: 1, ph: 1 });

const guard = new AuthGuard();
guard.fail('203.0.113.9');
guard.fail('203.0.113.9');

const logFile = join(home, 'daemon.log');
writeFileSync(logFile, ['[rc] listening on 127.0.0.1:7420 (linux)', '2026-12-28T06:00:01Z INF Registered tunnel connection connIndex=0', '[rc] admin portal on 127.0.0.1:7422', '2026-12-28T06:01:12Z ERR retrying <script>alert(1)</script>'].join('\n') + '\n');
const bus = new AdminBus();
const admin = await createAdmin({
  config, home, os: 'linux', startedAt: t0, version: { package: '0.0.0-dev', commit: 'devdev1' },
  awake: { status: () => state.awake }, tunnel: () => state.tunnel,
  stats: { sample: () => ({ cpu: 12, mem: 48, battery: state.battery, charging: state.charging, uptimeS: 5000 }) },
  registry, history, timeline, guard,
  sessionList: () => [{ id: 's1', title: 'Fix the login bug <b>not bold</b>', cwd: '/x', project: 'x', cli: 'claude', askBefore: 'edits' as any, state: 'running' as any, createdAt: new Date().toISOString(), updatedAt: new Date().toISOString(), added: 3, removed: 1 } as any],
  usage: () => [],
  powerLog: new PowerLog('linux'),
  dns: async () => true,
  applyLid: async (on) => { state.awake = { ...state.awake, lidWanted: on, lidProtected: on, reason: on ? 'protected' : 'off' }; bus.changed(); },
  rotateToken: async () => { config.token = 'rotated-' + Date.now(); return registry.closeAll(4401, 'token rotated'); },
  rotatedSinceStart: () => false,
  logFile, batteryPolicy: new CriticalBattery('windows', async () => ({ kind: 'ok', stdout: 'Power Setting GUID: 9a66d8d7-4ff7-4ef9-b5a2-5a326ca2a469  (Critical battery level)\n Current AC Power Setting Index: 0x00000005\n Current DC Power Setting Index: 0x00000005\n Power Setting GUID: 637ea02f-bbcb-4015-8e2c-a1c7b9c0b546 (x)\n Current AC Power Setting Index: 0x00000002\n Current DC Power Setting Index: 0x00000002\n' })),
  update: async () => ({ current: 'aaa', latest: 'bbb', behind: 2, ahead: 0, commits: [{ sha: 'bbb', subject: 'admin: add the logs screen' }], dirty: false, busy: false, restartable: true }),
  bus, log: (l) => console.log(l), port: 0,
});

const { url } = writeLaunch(home, admin.port);
console.log(`Fake admin portal (nothing real). Open once, within 60 s:\n\n  ${url}\n\nCtrl+C to stop.`);
// Dev only: with RC_DEV_SHOTS=1 a fresh one-time link is written to a file every 2 s so several headless screenshots can log in.
if (process.env.RC_DEV_SHOTS === '1') setInterval(() => { const l = writeLaunch(home, admin.port); writeFileSync(join(tmpdir(), 'rc-admin-dev-url'), l.url); }, 2000).unref();
process.on('SIGINT', () => void admin.close().then(() => process.exit(0)));
