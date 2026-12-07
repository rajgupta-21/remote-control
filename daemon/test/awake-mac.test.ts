import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { macAwake } from '../src/platform/awake-mac.ts';

const NO_RULE = 'sudo: a password is required\n';

function fakes(sudoOk = true, stderr = NO_RULE, caffeinateMissing = false) {
  const runs: string[] = [];
  const spawned: { args: string[]; killed: boolean }[] = [];
  const run = async (cmd: string, args: string[]) => { runs.push([cmd, ...args].join(' ')); return sudoOk ? { code: 0, stdout: '' } : { code: 1, stdout: '', stderr }; };
  const spawn = ((cmd: string, args: string[]) => {
    const p: any = new EventEmitter();
    const rec = { args: [cmd, ...args], killed: false };
    spawned.push(rec);
    p.kill = () => { rec.killed = true; };
    // like Node: 'spawn' once the process started, 'error' if it couldn't
    process.nextTick(() => caffeinateMissing ? p.emit('error', new Error('spawn caffeinate ENOENT')) : p.emit('spawn'));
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
  assert.deepEqual(await b.engage(), { holding: true, lidProtected: false, detail: "The lid rule isn't installed — run rc install on the Mac and allow the lid rule" });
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

test('pmset fails for another reason: the first stderr line is reported', async () => {
  const { b } = fakes(false, 'pmset: something broke\nmore\n');
  assert.deepEqual(await b.engage(), { holding: true, lidProtected: false, detail: 'pmset failed: pmset: something broke' });
});

test('caffeinate missing: not holding', async () => {
  const { b } = fakes(true, '', true);
  const r = await b.engage();
  assert.equal(r.holding, false);
});
