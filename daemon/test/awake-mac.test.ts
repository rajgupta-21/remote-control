import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { macAwake } from '../src/platform/awake-mac.ts';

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
  return { runs, spawned, b: macAwake(run, spawn) };
}

const OFF = 'sudo -n /usr/bin/pmset -a disablesleep 0';
const ON = 'sudo -n /usr/bin/pmset -a disablesleep 1';

test('recover re-enables lid sleep', async () => {
  const { runs, b } = fakes();
  await b.recover();
  assert.deepEqual(runs, [OFF]);
});

test('engage starts caffeinate tied to our pid and disables lid sleep', async () => {
  const { runs, spawned, b } = fakes();
  assert.equal(b.method, 'pmset');
  assert.deepEqual(await b.engage(), { holding: true, lidProtected: true });
  assert.deepEqual(spawned[0].args, ['caffeinate', '-i', '-s', '-w', String(process.pid)]);
  assert.deepEqual(runs, [ON]);
});

test('release stops caffeinate and restores lid sleep', async () => {
  const { runs, spawned, b } = fakes();
  await b.engage();
  await b.release();
  assert.equal(spawned[0].killed, true);
  assert.deepEqual(runs, [ON, OFF]);
});

test('no sudo rule: still holds awake, lid not protected, nothing to restore', async () => {
  const { runs, b } = fakes(false);
  assert.deepEqual(await b.engage(), { holding: true, lidProtected: false });
  await b.release();
  assert.deepEqual(runs, [ON]);
});

test('open-lid only: caffeinate but never touches lid sleep', async () => {
  const { runs, spawned, b } = fakes();
  assert.deepEqual(await b.engage(false), { holding: true, lidProtected: false });
  assert.equal(spawned.length, 1);
  await b.release();
  assert.deepEqual(runs, []);
});
