import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { tempHome } from './helpers.ts';
import { desktopFile, linuxService, unitFile } from '../src/platform/service-linux.ts';

const spec = { node: '/usr/bin/node', rc: '/home/me/rc/daemon/bin/rc.ts', log: '/home/me/.remote-control/daemon.log', path: '/usr/bin:/bin' };

test('unit files run rc start / rc tunnel and always restart', () => {
  const t = unitFile(spec, 'tunnel');
  assert.match(t, /ExecStart=\/usr\/bin\/node \/home\/me\/rc\/daemon\/bin\/rc\.ts tunnel/);
  assert.match(t, /Restart=always/);
  assert.match(t, /WantedBy=default\.target/);
  assert.match(unitFile(spec, 'start'), /rc\.ts start/);
});

test('with systemd: writes both units, reloads, enables them', async () => {
  const home = tempHome();
  const runs: string[] = [];
  const s = linuxService({ hasSystemd: true, home, runOut: async (c, a) => { runs.push([c, ...a].join(' ')); return { code: 0, stdout: '' }; }, startDetached: () => {} });
  assert.equal(s.kind, 'systemd');
  await s.install(spec);
  const dir = join(home, '.config', 'systemd', 'user');
  assert.match(readFileSync(join(dir, 'remote-control-tunnel.service'), 'utf8'), /rc\.ts tunnel/);
  assert.deepEqual(runs, [
    'systemctl --user daemon-reload',
    'systemctl --user enable --now remote-control.service',
    'systemctl --user enable --now remote-control-tunnel.service',
  ]);
  await s.uninstall();
  assert.equal(existsSync(join(dir, 'remote-control.service')), false);
});

test('without systemd: XDG autostart entry runs rc supervise, started now', async () => {
  const home = tempHome();
  const started: string[][] = [];
  const s = linuxService({ hasSystemd: false, home, runOut: async () => ({ code: 0, stdout: '' }), startDetached: (args) => started.push(args) });
  assert.equal(s.kind, 'autostart');
  await s.install(spec);
  const f = readFileSync(join(home, '.config', 'autostart', 'remote-control.desktop'), 'utf8');
  assert.equal(f, desktopFile(spec));
  assert.match(f, /Exec=\/usr\/bin\/node \/home\/me\/rc\/daemon\/bin\/rc\.ts supervise/);
  assert.deepEqual(started, [['/usr/bin/node', '/home/me/rc/daemon/bin/rc.ts', 'supervise']]);
});
