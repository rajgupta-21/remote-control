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
  assert.deepEqual(spawned[0].args, ['caffeinate', '-i', '-s']);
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
