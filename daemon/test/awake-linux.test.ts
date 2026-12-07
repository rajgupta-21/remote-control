import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { linuxAwake } from '../src/platform/awake-linux.ts';

/** Spawn fake: `dies[i]` true means the i-th child exits (code 1) right away, like a polkit refusal. */
function fakes(dies: boolean[]) {
  const spawned: { args: string[]; killed: boolean }[] = [];
  const spawn = ((cmd: string, args: string[]) => {
    const p: any = new EventEmitter();
    const rec = { args: [cmd, ...args], killed: false };
    const i = spawned.push(rec) - 1;
    p.kill = () => { rec.killed = true; p.emit('exit', null); };
    if (dies[i]) setTimeout(() => p.emit('exit', 1), 2);
    return p;
  }) as any;
  return { spawned, b: linuxAwake(spawn, 20) };
}

const LINUX_REFUSED = 'Your system refused to block the lid switch (polkit). Keep the lid open, or set HandleLidSwitch=ignore in /etc/systemd/logind.conf';

test('inhibitor with lid switch stays up: lid protected', async () => {
  const { spawned, b } = fakes([false]);
  assert.equal(b.method, 'systemd-inhibit');
  assert.deepEqual(await b.engage(), { holding: true, lidProtected: true });
  assert.equal(spawned[0].args[0], 'systemd-inhibit');
  assert.ok(spawned[0].args.includes('--what=idle:sleep:handle-lid-switch'));
  assert.ok(spawned[0].args.includes('--mode=block'));
});

test('the inhibitor dies with the daemon even if the daemon crashes (no service manager to clean up)', async () => {
  const { spawned, b } = fakes([false]);
  await b.engage();
  assert.deepEqual(spawned[0].args.slice(-4), ['tail', `--pid=${process.pid}`, '-f', '/dev/null']);
});

test('lid switch refused: falls back to sleep-only inhibitor', async () => {
  const { spawned, b } = fakes([true, false]);
  assert.deepEqual(await b.engage(), { holding: true, lidProtected: false, detail: LINUX_REFUSED });
  assert.ok(spawned[1].args.includes('--what=idle:sleep'));
});

test('both refused: nothing held', async () => {
  const { b } = fakes([true, true]);
  assert.deepEqual(await b.engage(), { holding: false, lidProtected: false, detail: LINUX_REFUSED });
});

test('release kills the live inhibitor', async () => {
  const { spawned, b } = fakes([false]);
  await b.engage();
  await b.release();
  assert.equal(spawned[0].killed, true);
});

test('open-lid only: sleep-only inhibitor, the lid switch is left alone', async () => {
  const { spawned, b } = fakes([false]);
  assert.deepEqual(await b.engage(false), { holding: true, lidProtected: false });
  assert.ok(!spawned[0].args.some((a) => a.includes('handle-lid-switch')));
});
