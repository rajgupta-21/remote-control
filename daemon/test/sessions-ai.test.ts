// The AI handles it: project memory for every new session, context that tidies itself, usage limits that switch CLI.
import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { join } from 'node:path';
import { SessionManager } from '../src/sessions.ts';
import { sessionHost } from '../src/schedulehost.ts';
import { COMPACT_HINT } from '../src/constants/index.ts';
import type { CliAdapter } from '../src/types/index.ts';
import { until, tempDir } from './helpers.ts';

const FAKE = join(import.meta.dirname, 'fake-agent.ts');
/** The fake agent under a real CLI's id (behaviour that depends on the CLI: limit texts, Kiro's own summaries). */
const fake = (id: string, env: Record<string, string> = {}): CliAdapter => ({
  id, name: id,
  detect: async () => ({ id, name: id, installed: true, version: '0.0.1', loggedIn: true }),
  spawn: ({ cwd }) => spawn(process.execPath, [FAKE], { cwd, stdio: ['pipe', 'pipe', 'inherit'], env: { ...process.env, ...env } }),
});

const managers: SessionManager[] = [];
after(() => managers.forEach((m) => m.endAll()));

function setup(adapters: CliAdapter[], o: { resetSlackMs?: number } = {}) {
  const m = new SessionManager({ adapters, dir: tempDir('rc-sess-'), ...o });
  managers.push(m);
  const events: { id: string; event: any }[] = [];
  m.on('event', (id, _seq, event) => events.push({ id, event }));
  return { m, events, cwd: tempDir('rc-cwd-') };
}
const of = (events: { id: string; event: any }[], id: string, kind?: string) => events.filter((e) => e.id === id && (!kind || e.event.kind === kind)).map((e) => e.event);
const replies = (events: { id: string; event: any }[], id: string) =>
  of(events, id, 'acp').filter((e) => e.update.sessionUpdate === 'agent_message_chunk').map((e) => e.update.content.text);
const turns = (events: { id: string; event: any }[], id: string) => of(events, id, 'turn_end').length;
const MEM = { text: 'What rc remembers about this project:\n- Note: Use tabs.', items: [{ title: 'Use tabs', from: 'note' as const }] };

// ---- memory ----

test('memory: one line at the top, sent before the first prompt only (agent without a system prompt option)', async () => {
  const { m, events, cwd } = setup([fake('kiro')]);
  const asked: any[] = [];
  m.setMemory((o) => { asked.push(o); return MEM; });
  const s = await m.create({ cwd, cli: 'kiro', askBefore: 'risky', prompt: 'fix it showall' });
  await until(() => turns(events, s.id) === 1);
  assert.deepEqual(asked, [{ cwd, cli: 'kiro', prompt: 'fix it showall', tools: false }], 'tools: no rc tool server for this agent');
  const kinds = of(events, s.id).map((e) => e.kind);
  assert.deepEqual(kinds.slice(0, 3), ['state', 'memory', 'user'], 'right after the session appears, before the prompt');
  assert.deepEqual(of(events, s.id, 'memory')[0], { kind: 'memory', count: 1, items: [{ title: 'Use tabs', from: 'note' }] });
  assert.deepEqual(of(events, s.id, 'user').map((e) => e.text), ['fix it showall'], 'the chat shows the prompt alone');
  assert.equal(replies(events, s.id).join(''), `${MEM.text}\n\nfix it showall`);
  await m.prompt(s.id, 'again showall');
  assert.equal(replies(events, s.id).at(-1), 'again showall');
  m.end(s.id);
});

test('memory: an agent that takes a system prompt gets it there (append), not in the first message', async () => {
  const { m, events, cwd } = setup([fake('claude', { FAKE_SYSPROMPT: '1' })]);
  m.setMemory(() => MEM);
  const s = await m.create({ cwd, cli: 'claude', askBefore: 'risky', prompt: 'hello showall' });
  await until(() => turns(events, s.id) === 1);
  assert.equal(replies(events, s.id).join(''), 'hello showall');
  await m.prompt(s.id, 'sysprompt');
  assert.equal(replies(events, s.id).at(-1), `append:${MEM.text}`);
  assert.equal(of(events, s.id, 'memory').length, 1);
  m.end(s.id);
});

test('memory: nothing remembered → no line and nothing added; a broken source never stops a session', async () => {
  const { m, events, cwd } = setup([fake('kiro')]);
  m.setMemory(() => ({ text: '', items: [] }));
  const a = await m.create({ cwd, cli: 'kiro', askBefore: 'risky', prompt: 'x showall' });
  await until(() => turns(events, a.id) === 1);
  assert.equal(of(events, a.id, 'memory').length, 0);
  assert.equal(replies(events, a.id).join(''), 'x showall');
  m.setMemory(() => { throw new Error('unreadable'); });
  const b = await m.create({ cwd, cli: 'kiro', askBefore: 'risky', prompt: 'y showall' });
  await until(() => turns(events, b.id) === 1);
  assert.equal(replies(events, b.id).join(''), 'y showall');
  m.end(a.id);
  m.end(b.id);
});

// ---- context ----

test('context: Claude used/size and Kiro percent land on the summary', async () => {
  const { m, events, cwd } = setup([fake('claude'), fake('kiro')]);
  const c = await m.create({ cwd, cli: 'claude', askBefore: 'risky', prompt: 'fill 42' });
  const k = await m.create({ cwd, cli: 'kiro', askBefore: 'risky', prompt: 'kiro 27.6' });
  await until(() => turns(events, c.id) === 1 && turns(events, k.id) === 1);
  assert.deepEqual(m.get(c.id)!.context, { pct: 42, used: 420_000, size: 1_000_000 });
  assert.deepEqual(m.get(k.id)!.context, { pct: 28 });
  m.end(c.id);
  m.end(k.id);
});

test('context: at 80% after a turn rc compacts once with the hint, hidden from the chat; queued prompts wait', async () => {
  const { m, events, cwd } = setup([fake('claude', { FAKE_COMPACT: '1' })]);
  const s = await m.create({ cwd, cli: 'claude', askBefore: 'risky' });
  await new Promise((r) => setTimeout(r, 100)); // the agent's command list arrives after session/new
  const p = m.prompt(s.id, 'fill 85');
  await p;
  assert.equal(m.get(s.id)!.state, 'done', 'the caller sees the turn end first');
  await m.prompt(s.id, 'echo queued meanwhile'); // compaction claimed the turn: this waits in the queue
  assert.equal(m.get(s.id)!.queued, 1);
  await until(() => turns(events, s.id) === 2);
  const evs = of(events, s.id);
  const tidied = evs.findIndex((e) => e.kind === 'context_tidied');
  assert.ok(tidied > 0);
  assert.equal(evs[tidied].by, 'rc');
  assert.ok(tidied < evs.findIndex((e) => e.kind === 'user' && e.text === 'echo queued meanwhile'), 'the queued prompt ran after the compaction');
  assert.ok(!evs.some((e) => e.kind === 'user' && e.text.startsWith('/compact')), 'no user message for it');
  assert.ok(!replies(events, s.id).includes('Conversation compacted'), 'its output stays out of the chat');
  assert.equal(m.get(s.id)!.context?.pct, 5);
  await m.prompt(s.id, 'lastcompact');
  assert.equal(replies(events, s.id).at(-1), COMPACT_HINT);
  m.end(s.id);
});

test('context: at most once per crossing (re-armed only well below the threshold); never for Kiro', async () => {
  const { m, events, cwd } = setup([fake('claude', { FAKE_COMPACT: '1', FAKE_COMPACT_TO: '70' }), fake('kiro', { FAKE_COMPACT: '1' })]);
  const s = await m.create({ cwd, cli: 'claude', askBefore: 'risky' });
  await new Promise((r) => setTimeout(r, 100));
  await m.prompt(s.id, 'fill 85');
  await until(() => of(events, s.id, 'context_tidied').length === 1 && m.get(s.id)!.state === 'done');
  await m.prompt(s.id, 'fill 90');
  await new Promise((r) => setTimeout(r, 200));
  assert.equal(of(events, s.id, 'context_tidied').length, 1, 'still above the re-arm level: no second compaction');
  const k = await m.create({ cwd, cli: 'kiro', askBefore: 'risky' });
  await new Promise((r) => setTimeout(r, 100));
  await m.prompt(k.id, 'fill 90');
  await new Promise((r) => setTimeout(r, 200));
  assert.equal(of(events, k.id, 'context_tidied').length, 0);
  m.end(s.id);
  m.end(k.id);
});

test('context: a CLI that summarised by itself (sharp drop) gets the same line', async () => {
  const { m, events, cwd } = setup([fake('kiro')]);
  const s = await m.create({ cwd, cli: 'kiro', askBefore: 'risky', prompt: 'kiro 81' });
  await until(() => turns(events, s.id) === 1);
  await m.prompt(s.id, 'kiro 70');
  assert.equal(of(events, s.id, 'context_tidied').length, 0, 'small changes are not a summary');
  await m.prompt(s.id, 'kiro 12');
  assert.deepEqual(of(events, s.id, 'context_tidied'), [{ kind: 'context_tidied' }]);
  m.end(s.id);
});

// ---- usage limits ----

test('limit: the task moves to the other CLI with a carry-over; queue, title and folder follow; old session ends after', async () => {
  const { m, events, cwd } = setup([fake('claude'), fake('kiro', { FAKE_NOLIMIT: '1' })]);
  const s = await m.create({ cwd, cli: 'claude', askBefore: 'nothing', title: 'Checkout page', prompt: 'echo started' });
  await until(() => turns(events, s.id) === 1);
  const failed = m.prompt(s.id, 'limit then build it showall');
  await m.prompt(s.id, 'echo and then this');
  await assert.rejects(failed);
  const fo = of(events, s.id, 'failover');
  assert.equal(fo.length, 1);
  assert.equal(fo[0].from, 'claude');
  assert.equal(fo[0].to, 'kiro');
  assert.match(fo[0].resetsAt, /^\d{4}-\d\d-\d\dT/);
  const next = fo[0].sessionId;
  assert.equal(m.current(s.id), next);
  assert.equal(m.origin(next), s.id);
  assert.equal(m.get(s.id)!.state, 'ended');
  assert.ok(!of(events, s.id).some((e) => e.kind === 'error'), 'a limit is not an error');
  const n = m.get(next)!;
  assert.equal(n.cli, 'kiro');
  assert.equal(n.title, 'Checkout page · Kiro');
  assert.equal(n.cwd, cwd);
  await until(() => turns(events, next) === 2);
  assert.deepEqual(of(events, next, 'user').map((e) => e.text), ['limit then build it showall', 'echo and then this']);
  const brief = replies(events, next)[0];
  assert.match(brief, /^You are continuing a task that Claude was working on in this folder\./);
  assert.match(brief, /## The goal\necho started/);
  assert.match(brief, /## Claude's last reply\nstarted/);
  assert.match(brief, /limit then build it showall$/);
  const order = of(events, s.id).map((e) => e.kind);
  assert.ok(order.indexOf('failover') < order.lastIndexOf('state'), 'ended after the hand-over line');
  m.end(next);
});

test('limit: no other CLI → needs you with the reset time, queue kept, the failed prompt re-sent after the reset', async () => {
  const { m, events, cwd } = setup([fake('claude', { FAKE_RESET_S: '1' })], { resetSlackMs: 50 });
  const s = await m.create({ cwd, cli: 'claude', askBefore: 'nothing' });
  const failed = m.prompt(s.id, 'limit once');
  await m.prompt(s.id, 'echo after reset');
  await assert.rejects(failed);
  assert.equal(m.get(s.id)!.state, 'needs_you');
  assert.equal(m.get(s.id)!.queued, 1, 'the queue is kept');
  const lim = of(events, s.id, 'limit');
  assert.equal(lim.length, 1);
  assert.equal(lim[0].cli, 'claude');
  assert.ok(!lim[0].estimated);
  assert.equal(m.get(s.id)!.limit?.resetsAt, lim[0].resetsAt);
  assert.ok(m.waiting(s.id));
  await until(() => turns(events, s.id) === 2, 5000);
  assert.deepEqual(of(events, s.id, 'user').map((e) => e.text), ['limit once', 'limit once', 'echo after reset']);
  assert.equal(m.get(s.id)!.limit, undefined);
  assert.equal(m.get(s.id)!.state, 'done');
  m.end(s.id);
});

test('limit: throttling is an ordinary error (no switch, no waiting)', async () => {
  const { m, events, cwd } = setup([fake('claude'), fake('kiro')]);
  const s = await m.create({ cwd, cli: 'claude', askBefore: 'nothing' });
  await assert.rejects(m.prompt(s.id, 'throttle'));
  assert.equal(m.get(s.id)!.state, 'error');
  assert.equal(of(events, s.id, 'failover').length + of(events, s.id, 'limit').length, 0);
  assert.equal(m.current(s.id), s.id);
  m.end(s.id);
});

test('limit (Kiro, unverified shape): a display_error about the monthly limit waits for an estimated reset', async () => {
  const { m, events, cwd } = setup([fake('kiro')]);
  const s = await m.create({ cwd, cli: 'kiro', askBefore: 'nothing' });
  await m.prompt(s.id, 'kirolimit');
  assert.equal(m.get(s.id)!.state, 'needs_you');
  assert.equal(of(events, s.id, 'limit')[0].estimated, true);
  m.end(s.id);
  assert.ok(!m.waiting(s.id), 'ending stops the wait');
});

test('limit: a scheduled run follows its task to the other CLI and reports how the turn there ended', async () => {
  const { m, cwd } = setup([fake('claude'), fake('kiro', { FAKE_NOLIMIT: '1' })]);
  const host = sessionHost(m);
  const states: [string, string][] = [];
  const off = host.onState((id, st) => states.push([id, st]));
  const id = await host.start({ cwd, cli: 'claude', askBefore: 'nothing', worktree: false, title: 'Nightly', schedule: { id: 'sch', name: 'Nightly', runId: 'r1' } });
  assert.equal(await host.prompt(id, 'limit please'), 'done');
  const next = m.current(id);
  assert.notEqual(next, id);
  assert.equal(m.get(next)!.schedule?.runId, 'r1');
  assert.equal(host.lastReply(id), 'ok');
  assert.equal(await host.prompt(id, 'echo step two'), 'done');
  assert.equal(host.lastReply(id), 'step two');
  assert.ok(states.every(([sid]) => sid === id), 'states are reported under the run\'s session id');
  assert.ok(!states.some(([, st]) => st === 'ended'), 'the hand-over is not the end of the run');
  off();
  m.end(next);
});
