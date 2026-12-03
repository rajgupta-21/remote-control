import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { SessionManager, ConflictError } from '../src/sessions.ts';
import type { CliAdapter } from '../src/adapters/types.ts';

const FAKE = join(import.meta.dirname, 'fake-agent.ts');
export const fakeAdapter: CliAdapter = {
  id: 'fake',
  name: 'fake',
  detect: async () => ({ id: 'fake', name: 'fake', installed: true, version: '0.0.1', loggedIn: true }),
  spawn: ({ cwd }) => spawn(process.execPath, [FAKE], { cwd, stdio: ['pipe', 'pipe', 'inherit'] }),
};

function setup(idleMs?: number) {
  const m = new SessionManager({ adapters: [fakeAdapter], dir: mkdtempSync(join(tmpdir(), 'rc-sess-')), idleMs });
  const events: { id: string; seq: number; event: any }[] = [];
  m.on('event', (id, seq, event) => events.push({ id, seq, event }));
  const activity: boolean[] = [];
  m.on('activity', (a) => activity.push(a));
  const cwd = mkdtempSync(join(tmpdir(), 'rc-cwd-'));
  return { m, events, activity, cwd };
}

function until(fn: () => boolean, ms = 3000): Promise<void> {
  return new Promise((resolve, reject) => {
    const t0 = Date.now();
    const tick = () => (fn() ? resolve() : Date.now() - t0 > ms ? reject(new Error('timeout')) : setTimeout(tick, 10));
    tick();
  });
}

const states = (ev: { event: any }[]) => ev.filter((e) => e.event.kind === 'state').map((e) => e.event.state);

test('echo: user, acp chunk, turn_end; states starting → working → done', async () => {
  const { m, events, activity, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo hi' });
  await until(() => events.some((e) => e.event.kind === 'turn_end'));
  const kinds = events.map((e) => e.event.kind).filter((k) => k !== 'state');
  assert.deepEqual(kinds, ['user', 'acp', 'turn_end']);
  assert.deepEqual(states(events), ['starting', 'working', 'done']);
  assert.deepEqual(events.map((e) => e.seq), events.map((_, i) => i + 1));
  assert.deepEqual(activity, [true, false]);
  assert.equal(s.title, 'echo hi');
  m.end(s.id);
});

test('risky + execute → needs_you; answer resolves; second answer conflicts', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
  m.prompt(s.id, 'run ls');
  await until(() => m.get(s.id)!.state === 'needs_you');
  const perm = events.find((e) => e.event.kind === 'permission')!.event.request;
  assert.equal(perm.kind, 'execute');
  assert.equal(m.get(s.id)!.pendingPermission?.requestId, perm.requestId);
  m.answer(s.id, perm.requestId, 'allow');
  assert.throws(() => m.answer(s.id, perm.requestId, 'allow'), ConflictError);
  await until(() => events.some((e) => e.event.kind === 'turn_end'));
  const resolved = events.find((e) => e.event.kind === 'permission_resolved')!.event;
  assert.equal(resolved.by, 'phone');
  const text = events.filter((e) => e.event.kind === 'acp').map((e) => e.event.update.content?.text);
  assert.ok(text.includes('chose:allow'));
  m.end(s.id);
});

test('nothing → policy answers without needs_you', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'nothing', prompt: 'run ls' });
  await until(() => events.some((e) => e.event.kind === 'turn_end'));
  assert.ok(!states(events).includes('needs_you'));
  assert.equal(events.find((e) => e.event.kind === 'permission_resolved')!.event.by, 'policy');
  m.end(s.id);
});

test('allow_always adds a rule so the next identical command is auto-allowed', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
  m.prompt(s.id, 'run npm test');
  await until(() => m.get(s.id)!.state === 'needs_you');
  m.answer(s.id, m.get(s.id)!.pendingPermission!.requestId, 'always');
  await until(() => events.filter((e) => e.event.kind === 'turn_end').length === 1);
  await m.prompt(s.id, 'run npm build');
  await until(() => events.filter((e) => e.event.kind === 'turn_end').length === 2);
  const byPolicy = events.filter((e) => e.event.kind === 'permission_resolved' && e.event.by === 'policy');
  assert.equal(byPolicy.length, 1);
  m.end(s.id);
});

test('edit tracks touched files and emits a changes event', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'nothing', prompt: 'edit f.txt' });
  await until(() => events.some((e) => e.event.kind === 'turn_end'));
  assert.deepEqual([...m.touched(s.id)], ['f.txt']);
  assert.ok(events.some((e) => e.event.kind === 'changes'));
  m.end(s.id);
});

test('crash mid-turn → error, pending cancelled, activity false', async () => {
  const { m, events, activity, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'crash' });
  await until(() => m.get(s.id)!.state === 'error');
  assert.ok(events.some((e) => e.event.kind === 'error'));
  assert.equal(activity.at(-1), false);
});

test('idle timeout stops the agent; without loadSession the session ends', async () => {
  const { m, cwd } = setup(50);
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo hi' });
  await until(() => m.get(s.id)!.state === 'ended');
  await assert.rejects(m.prompt(s.id, 'echo again'), /ended/);
});

test('log(id) replays everything that was emitted', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo hi' });
  await until(() => events.some((e) => e.event.kind === 'turn_end'));
  assert.equal(m.log(s.id).since(0).length, events.length);
  m.end(s.id);
});
