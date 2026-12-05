import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { tempHome } from './helpers.ts';
import { launchCommand, vbsScript, windowsService } from '../src/platform/service-windows.ts';

const spec = { node: '/usr/bin/node', rc: '/home/me/rc/daemon/bin/rc.ts', log: '/home/me/.remote-control/daemon.log', path: '/usr/bin' };

test('WSL launch command keeps the distro alive and runs rc supervise with the install-time PATH', () => {
  const s2 = { ...spec, path: '/home/me/.local/bin:/usr/bin:/mnt/c/Program Files/x' };
  assert.equal(
    launchCommand(s2, 'wsl', 'Ubuntu-24.04'),
    'wsl.exe -d "Ubuntu-24.04" --exec /usr/bin/env "PATH=/home/me/.local/bin:/usr/bin:/mnt/c/Program Files/x" /usr/bin/node /home/me/rc/daemon/bin/rc.ts supervise',
  );
  assert.throws(() => launchCommand(s2, 'wsl', undefined), /WSL_DISTRO_NAME/);
  assert.equal(launchCommand({ ...spec, node: 'C:\\node\\node.exe', rc: 'C:\\rc\\bin\\rc.ts' }, 'windows', undefined), '"C:\\node\\node.exe" "C:\\rc\\bin\\rc.ts" supervise');
});

test('vbs runs the command hidden without waiting', () => {
  assert.equal(vbsScript('"a b" c'), 'CreateObject("WScript.Shell").Run """a b"" c", 0, False\r\n');
});

test('install writes start.vbs, adds the HKCU Run value and starts it now; uninstall deletes the value', async () => {
  const linuxSide = tempHome();
  mkdirSync(join(linuxSide, 'remote-control'));
  const runs: string[] = [];
  const s = windowsService({
    os: 'wsl',
    distro: 'Ubuntu',
    runOut: async (c, a) => { runs.push([c, ...a].join(' ')); return { code: 0, stdout: '' }; },
    localAppData: async () => 'C:\\Users\\me\\AppData\\Local',
    toLocal: (w) => w.replace('C:\\Users\\me\\AppData\\Local', linuxSide).replace(/\\/g, '/'),
  });
  assert.equal(s.kind, 'run-key');
  await s.install(spec);
  assert.match(readFileSync(join(linuxSide, 'remote-control', 'start.vbs'), 'utf8'), /wsl\.exe -d ""Ubuntu"" --exec \/usr\/bin\/env ""PATH=\/usr\/bin""/);
  const vbs = 'C:\\Users\\me\\AppData\\Local\\remote-control\\start.vbs';
  assert.deepEqual(runs, [
    `reg.exe add HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run /v RemoteControl /t REG_SZ /d wscript.exe "${vbs}" /f`,
    `wscript.exe ${vbs}`,
  ]);
  assert.equal(await s.installed(), true);
  runs.length = 0;
  await s.uninstall();
  assert.deepEqual(runs, ['reg.exe delete HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run /v RemoteControl /f']);
});
