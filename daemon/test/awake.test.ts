import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { Awake } from '../src/awake.ts';

function fakes(sudoOk = true) {
  const runs: string[] = [];
  const spawned: { args: string[]; killed: boolean }[] = [];
  const run = async (cmd: string, args: string[]) => { runs.push([cmd, ...args].join(' ')); return { code: sudoOk ? 0 : 1 }; };
  const spawn = ((cmd: string, args: string[]) => {
    const p: any = new EventEmitter();
    const rec = { args: [cmd, ...args], killed: false };
    spawned.push(rec);
    p.kill = () => { rec.killed = true; };
    return p;
  }) as any;
  return { runs, spawned, a: new Awake(run, spawn) };
}

const OFF = 'sudo -n /usr/bin/pmset -a disablesleep 0';
const ON = 'sudo -n /usr/bin/pmset -a disablesleep 1';

test('init resets lid sleep', async () => {
  const { runs, a } = fakes();
  await a.init();
  assert.deepEqual(runs, [OFF]);
});

test('set(true) starts caffeinate and disables lid sleep once', async () => {
  const { runs, spawned, a } = fakes();
  await a.set(true);
  await a.set(true);
  assert.equal(spawned.length, 1);
  assert.deepEqual(spawned[0].args.slice(0, 3), ['caffeinate', '-i', '-s']);
  assert.deepEqual(runs, [ON]);
  assert.deepEqual(a.status(), { holding: true, lidSleepDisabled: true });
});

test('set(false) stops caffeinate and restores lid sleep', async () => {
  const { runs, spawned, a } = fakes();
  await a.set(true);
  await a.set(false);
  assert.equal(spawned[0].killed, true);
  assert.deepEqual(runs, [ON, OFF]);
  assert.deepEqual(a.status(), { holding: false, lidSleepDisabled: false });
});

test('sudo failure still holds caffeinate', async () => {
  const { a } = fakes(false);
  await a.set(true);
  assert.deepEqual(a.status(), { holding: true, lidSleepDisabled: false });
});

test('set(false) racing an in-flight set(true) still ends with lid sleep restored', async () => {
  const runs: string[] = [];
  const spawned: any[] = [];
  const run = (cmd: string, args: string[]) => new Promise<{ code: number }>((r) => { runs.push(args.at(-1)!); setTimeout(() => r({ code: 0 }), 20); });
  const spawn = ((c: string, args: string[]) => { const p: any = new EventEmitter(); p.args = args; p.killed = false; p.kill = () => { p.killed = true; p.emit('exit'); }; spawned.push(p); return p; }) as any;
  const a = new Awake(run, spawn);
  const p1 = a.set(true);
  const p2 = a.set(false);
  await Promise.all([p1, p2]);
  assert.deepEqual(a.status(), { holding: false, lidSleepDisabled: false });
  if (runs.includes('1')) assert.equal(runs.at(-1), '0'); // if lid sleep was ever disabled, it was re-enabled last
  assert.ok(spawned.every((p) => p.killed));
  // and the reverse order: on, settle, then off while a second on is queued
  const p3 = a.set(true);
  await p3;
  const p4 = a.set(true);
  const p5 = a.set(false);
  await Promise.all([p4, p5]);
  assert.deepEqual(a.status(), { holding: false, lidSleepDisabled: false });
  assert.equal(runs.at(-1), '0');
});

test('caffeinate is tied to the daemon pid so it cannot outlive it', async () => {
  const { spawned, a } = fakes();
  await a.set(true);
  assert.deepEqual(spawned[0].args, ['caffeinate', '-i', '-s', '-w', String(process.pid)]);
});

test('an old caffeinate exiting does not orphan a newer one', async () => {
  const kids: any[] = [];
  const spawn = ((c: string, args: string[]) => { const p: any = new EventEmitter(); p.kill = () => {}; kids.push(p); return p; }) as any;
  const a = new Awake(async () => ({ code: 0 }), spawn);
  await a.set(true);
  await a.set(false);
  await a.set(true);
  kids[0].emit('exit');
  assert.equal(a.status().holding, true);
});
