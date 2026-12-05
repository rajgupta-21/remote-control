import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { tempHome } from './helpers.ts';
import { macService, plist, sudoersLine } from '../src/platform/service-mac.ts';

const spec = { node: '/opt/node', rc: '/repo/daemon/bin/rc.ts', log: '/Users/me/.remote-control/daemon.log', path: '/usr/bin:/bin' };

test('daemon plist runs rc start at login and keeps it alive', () => {
  const x = plist(spec, 'start');
  assert.match(x, /<string>dev\.remote-control\.daemon<\/string>/);
  assert.match(x, /<string>\/opt\/node<\/string>\s*<string>\/repo\/daemon\/bin\/rc\.ts<\/string>\s*<string>start<\/string>/);
  assert.match(x, /<key>RunAtLoad<\/key>\s*<true\/>/);
  assert.match(x, /<key>KeepAlive<\/key>\s*<true\/>/);
  assert.match(x, /daemon\.log/);
});

test('tunnel plist runs rc tunnel as its own agent', () => {
  const x = plist(spec, 'tunnel');
  assert.match(x, /<string>dev\.remote-control\.tunnel<\/string>/);
  assert.match(x, /<string>tunnel<\/string>/);
  assert.doesNotMatch(x, /AbandonProcessGroup/); // a surviving cloudflared would fight the restarted one for the metrics port
});

test('sudoers line allows only the two pmset commands', () => {
  assert.equal(sudoersLine('rahul'), 'rahul ALL=(root) NOPASSWD: /usr/bin/pmset -a disablesleep 0, /usr/bin/pmset -a disablesleep 1');
});

test('install writes and bootstraps both agents; uninstall removes them', async () => {
  const home = tempHome();
  const runs: string[] = [];
  const s = macService(async (c, a) => { runs.push([c, ...a].join(' ')); return { code: 0, stdout: '' }; }, home, 501);
  assert.equal(s.kind, 'launchd');
  await s.install(spec);
  const dir = join(home, 'Library', 'LaunchAgents');
  assert.match(readFileSync(join(dir, 'dev.remote-control.tunnel.plist'), 'utf8'), /tunnel/);
  assert.ok(runs.includes(`launchctl bootstrap gui/501 ${join(dir, 'dev.remote-control.daemon.plist')}`));
  assert.ok(runs.includes(`launchctl bootstrap gui/501 ${join(dir, 'dev.remote-control.tunnel.plist')}`));
  assert.equal(await s.installed(), true);
  await s.uninstall();
  assert.ok(runs.includes('launchctl bootout gui/501/dev.remote-control.tunnel'));
  assert.equal(existsSync(join(dir, 'dev.remote-control.daemon.plist')), false);
});

test('reinstall retries bootstrap while launchd is still unloading the old agent', async () => {
  const home = tempHome();
  let bootstraps = 0;
  const s = macService(async (c, a) => {
    if (a[0] === 'bootstrap') return { code: ++bootstraps === 1 ? 5 : 0, stdout: '' };
    return { code: 0, stdout: '' };
  }, home, 501, 1);
  await s.install(spec);
  assert.equal(bootstraps, 3); // daemon: fail then ok; tunnel: ok
});
