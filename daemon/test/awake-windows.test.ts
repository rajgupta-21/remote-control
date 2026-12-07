import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { tempHome } from './helpers.ts';
import { parseLidAction, windowsAwake } from '../src/platform/awake-windows.ts';

const QUERY = `Power Scheme GUID: 381b4222-f694-41f0-9685-ff5bb260df2e  (Balanced)
  Subgroup GUID: 4f971e89-eebd-4455-a8de-9e59040e7347  (Power buttons and lid)
    Power Setting GUID: 5ca83367-6e45-459f-a27b-476b1d01c936  (Lid close action)
      Possible Setting Index: 000
      Possible Setting Friendly Name: Do nothing
    Current AC Power Setting Index: 0x00000001
    Current DC Power Setting Index: 0x00000002
`;

/** What `/q` prints on PCs where Windows hides the lid setting (seen on the user's laptop). */
const HIDDEN = `Power Scheme GUID: 381b4222-f694-41f0-9685-ff5bb260df2e  (Balanced)
  GUID Alias: SCHEME_BALANCED
`;

function fakes(failOn?: string, answers: Record<string, string> = { '/qh': QUERY, '/q': QUERY }) {
  const runs: string[] = [];
  const runOut = async (cmd: string, args: string[]) => {
    const line = [cmd, ...args].join(' ');
    runs.push(line);
    if (failOn && line.includes(failOn)) return { code: 1, stdout: '' };
    return { code: 0, stdout: answers[args[0]] ?? '' };
  };
  const spawned: any[] = [];
  const spawn = ((cmd: string, args: string[]) => {
    const p: any = new EventEmitter();
    p.args = [cmd, ...args];
    p.killed = false;
    p.stdin = { ended: false, end() { this.ended = true; } };
    p.kill = () => { p.killed = true; };
    spawned.push(p);
    return p;
  }) as any;
  const stateFile = join(tempHome(), 'lid.json');
  return { runs, spawned, stateFile, b: windowsAwake(runOut, spawn, stateFile) };
}

test('parseLidAction reads AC and DC indexes', () => {
  assert.deepEqual(parseLidAction(QUERY), { ac: 1, dc: 2 });
  assert.equal(parseLidAction('Access is denied.'), null);
});

test('engage holds awake via PowerShell and sets lid action to do nothing, saving the old values', async () => {
  const { runs, spawned, stateFile, b } = fakes();
  assert.equal(b.method, 'powercfg');
  assert.deepEqual(await b.engage(), { holding: true, lidProtected: true });
  assert.equal(spawned[0].args[0], 'powershell.exe');
  assert.match(spawned[0].args.join(' '), /SetThreadExecutionState/);
  assert.deepEqual(JSON.parse(readFileSync(stateFile, 'utf8')), { ac: 1, dc: 2 });
  assert.deepEqual(runs, [
    'powercfg.exe /qh SCHEME_CURRENT SUB_BUTTONS LIDACTION',
    'powercfg.exe /setacvalueindex SCHEME_CURRENT SUB_BUTTONS LIDACTION 0',
    'powercfg.exe /setdcvalueindex SCHEME_CURRENT SUB_BUTTONS LIDACTION 0',
    'powercfg.exe /setactive SCHEME_CURRENT',
  ]);
});

test('powercfg refused (no admin / policy): lid not protected; the original values are kept until a restore succeeds', async () => {
  const { stateFile, b } = fakes('/setdcvalueindex');
  assert.deepEqual(await b.engage(), { holding: true, lidProtected: false, detail: 'Windows refused to change the lid action (locked by policy?)' });
  assert.deepEqual(JSON.parse(readFileSync(stateFile, 'utf8')), { ac: 1, dc: 2 });
});

test('release restores the saved values and stops the holder', async () => {
  const { runs, spawned, stateFile, b } = fakes();
  await b.engage();
  runs.length = 0;
  await b.release();
  assert.equal(spawned[0].stdin.ended, true);
  assert.equal(spawned[0].killed, true);
  assert.deepEqual(runs, [
    'powercfg.exe /setacvalueindex SCHEME_CURRENT SUB_BUTTONS LIDACTION 1',
    'powercfg.exe /setdcvalueindex SCHEME_CURRENT SUB_BUTTONS LIDACTION 2',
    'powercfg.exe /setactive SCHEME_CURRENT',
  ]);
  assert.equal(existsSync(stateFile), false);
});

test('recover after a crash restores leftover values', async () => {
  const { runs, stateFile, b } = fakes();
  writeFileSync(stateFile, JSON.stringify({ ac: 3, dc: 1 }));
  await b.recover();
  assert.deepEqual(runs, [
    'powercfg.exe /setacvalueindex SCHEME_CURRENT SUB_BUTTONS LIDACTION 3',
    'powercfg.exe /setdcvalueindex SCHEME_CURRENT SUB_BUTTONS LIDACTION 1',
    'powercfg.exe /setactive SCHEME_CURRENT',
  ]);
  assert.equal(existsSync(stateFile), false);
});

test('recover with nothing saved does nothing', async () => {
  const { runs, b } = fakes();
  await b.recover();
  assert.deepEqual(runs, []);
});

test('open-lid only: holds awake, never changes the lid action', async () => {
  const { runs, b } = fakes();
  assert.deepEqual(await b.engage(false), { holding: true, lidProtected: false });
  assert.ok(!runs.some((r) => r.includes('/setacvalueindex') || r.includes('/q')));
});

test('hidden lid setting: /q shows nothing but /qh does, and the lid gets protected', async () => {
  const { runs, b } = fakes(undefined, { '/q': HIDDEN, '/qh': QUERY });
  assert.deepEqual(await b.engage(), { holding: true, lidProtected: true });
  assert.equal(runs[0], 'powercfg.exe /qh SCHEME_CURRENT SUB_BUTTONS LIDACTION');
});

test('falls back to /q when /qh fails', async () => {
  const { b } = fakes('/qh');
  assert.deepEqual(await b.engage(), { holding: true, lidProtected: true });
});

test('lid setting missing from both queries: says so', async () => {
  const { runs, b } = fakes(undefined, { '/q': HIDDEN, '/qh': HIDDEN });
  assert.deepEqual(await b.engage(), { holding: true, lidProtected: false, detail: "Couldn't read this PC's lid setting (powercfg)" });
  assert.ok(!runs.some((r) => r.includes('/setacvalueindex')));
});

test('parseLidAction reads non-English /qh output by its hex values', () => {
  const de = `GUID des Energieschemas: 381b4222-f694-41f0-9685-ff5bb260df2e  (Ausbalanciert)
    GUID der Energieeinstellung: 5ca83367-6e45-459f-a27b-476b1d01c936  (Zuklappen)
      Mögliche Einstellung: 000
    Aktueller Wechselstrom-Einstellungsindex: 0x00000001
    Aktueller Gleichstrom-Einstellungsindex: 0x00000001
`;
  assert.deepEqual(parseLidAction(de), { ac: 1, dc: 1 });
});

test('a failed restore keeps the saved value so the next start can try again', async () => {
  const { stateFile, b } = fakes();
  await b.engage();
  const broken = fakes('/setacvalueindex SCHEME_CURRENT SUB_BUTTONS LIDACTION 1');
  writeFileSync(broken.stateFile, readFileSync(stateFile));
  await broken.b.recover();
  assert.deepEqual(JSON.parse(readFileSync(broken.stateFile, 'utf8')), { ac: 1, dc: 2 });
});

test('lid already "do nothing" (another daemon holds it): nothing saved, nothing restored on release', async () => {
  const ZERO = QUERY.replace('0x00000001', '0x00000000').replace('0x00000002', '0x00000000');
  const { runs, stateFile, b } = fakes(undefined, { '/qh': ZERO, '/q': ZERO });
  assert.deepEqual(await b.engage(), { holding: true, lidProtected: true });
  assert.equal(existsSync(stateFile), false);
  assert.ok(!runs.some((r) => r.includes('/setacvalueindex')));
  runs.length = 0;
  await b.release();
  assert.ok(!runs.some((r) => r.includes('/setacvalueindex')));
});
