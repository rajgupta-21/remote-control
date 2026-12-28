import test from 'node:test';
import assert from 'node:assert/strict';
import { writeFileSync } from 'node:fs';
import { join } from 'node:path';

import { tempDir } from './helpers.ts';
import { tailLog } from '../src/admin/logs.ts';
import { CriticalBattery, parsePowercfg } from '../src/admin/battery.ts';
import { redactText, safeConfig } from '../src/admin/bundle.ts';

// Trimmed from the real `powercfg /query SCHEME_CURRENT SUB_BATTERY` of the 2026-12-27 laptop.
const POWERCFG = `Power Scheme GUID: 381b4222-f694-41f0-9685-ff5bb260df2e  (Balanced)
  Subgroup GUID: e73a048d-bf27-4f12-9731-8b2076e8891f  (Battery)
    Power Setting GUID: 637ea02f-bbcb-4015-8e2c-a1c7b9c0b546  (Critical battery action)
      Possible Setting Index: 000
      Possible Setting Friendly Name: Do nothing
      Possible Setting Index: 002
      Possible Setting Friendly Name: Hibernate
    Current AC Power Setting Index: 0x00000001
    Current DC Power Setting Index: 0x00000002

    Power Setting GUID: 9a66d8d7-4ff7-4ef9-b5a2-5a326ca2a469  (Critical battery level)
      Minimum Possible Setting: 0x00000000
      Maximum Possible Setting: 0x00000064
      Possible Settings increment: 0x00000001
    Current AC Power Setting Index: 0x00000005
    Current DC Power Setting Index: 0x00000007
`;

test('the critical battery level and action are found by GUID, using the on-battery value', () => {
  assert.deepEqual(parsePowercfg(POWERCFG), { criticalLevel: 7, criticalAction: 'hibernate', onBattery: true });
  assert.equal(parsePowercfg('nothing useful'), null);
  // translated names change nothing, because only GUIDs are read
  assert.deepEqual(parsePowercfg(POWERCFG.replace('Critical battery level', 'Niveau critique')), { criticalLevel: 7, criticalAction: 'hibernate', onBattery: true });
});

test('CriticalBattery caches, reports typed errors and refuses other systems', async () => {
  let runs = 0;
  const ok = new CriticalBattery('wsl', async () => { runs++; return { kind: 'ok', stdout: POWERCFG }; });
  const [a, b] = await Promise.all([ok.get(), ok.get()]);
  assert.equal(a.ok, true);
  assert.equal(b, a);
  await ok.get();
  assert.equal(runs, 1);
  assert.deepEqual(await new CriticalBattery('mac', async () => { throw new Error('never'); }).get().then((r) => !r.ok && r.error), 'unsupported');
  assert.deepEqual(await new CriticalBattery('windows', async () => ({ kind: 'timeout' })).get().then((r) => !r.ok && r.error), 'timeout');
  assert.deepEqual(await new CriticalBattery('windows', async () => ({ kind: 'ok', stdout: 'garbage' })).get().then((r) => !r.ok && r.error), 'parse');
});

test('tailLog reads only the end, clips long lines and never throws for a missing file', () => {
  const dir = tempDir('rc-adm-');
  const f = join(dir, 'daemon.log');
  assert.equal(tailLog(join(dir, 'nope.log')).missing, true);
  const big = Array.from({ length: 20000 }, (_, i) => `[rc] line ${i} ${'x'.repeat(30)}`).join('\n') + '\n' + 'y'.repeat(5000) + '\n';
  writeFileSync(f, big);
  const t = tailLog(f, { lines: 5000 });
  assert.equal(t.truncated, true);
  assert.equal(t.lines.length, 1000, 'never more than 1000 lines');
  assert.equal(t.lines.at(-1)!.text.length, 2000, 'long lines are clipped');
  assert.ok(t.lines[0]!.text.startsWith('[rc] line'), 'the half line at the cut is dropped');
  assert.equal(tailLog(f, { q: 'LINE 19999' }).lines.length, 1);
  assert.equal(tailLog(f, { q: '.*' }).lines.length, 0, 'the filter is plain text, not a pattern');
});

test('redactText hides values, not patterns, and keeps harmless hex', () => {
  const token = 'ab'.repeat(32);
  const out = redactText(`t=${token} ip=10.20.30.40 sum=${'cd'.repeat(32)}`, [token, 'short']);
  assert.ok(!out.includes(token));
  assert.match(out, /ip=10\.20\.30\.x/);
  assert.ok(out.includes('cd'.repeat(32)), 'a 64-hex value that is not a secret stays');
  const c = safeConfig({ machineId: 'm', name: 'n', token: 't', port: 1, recentProjects: ['a', 'b'] } as any);
  assert.deepEqual(c, { name: 'n', port: 1, recentProjectCount: 2 });
});
