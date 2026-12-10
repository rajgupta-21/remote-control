import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { tempHome, until } from './helpers.ts';
import { RunEngine, type RunHost, type Run } from '../src/runs.ts';
import type { Schedule } from '../src/schedules.ts';

function schedule(over: Partial<Schedule> = {}): Schedule {
  return {
    id: 'sch1', name: 'Nightly', cwd: '/tmp', cli: 'fake', steps: [{ prompt: 'run the tests', continueOnFailure: false, passSummary: false }],
    askBefore: 'risky', worktree: false, rule: { kind: 'time', cron: '0 2 * * *' }, budget: { maxMinutes: 30 }, missed: 'skip',
    approvalTimeoutMin: 30, enabled: true, createdAt: '', updatedAt: '', ...over,
  };
}

/** A fake agent host: each prompt waits for the test to call `finish(result)`. */
function fakeHost() {
  const ev = new EventEmitter();
  const prompts: string[] = [];
  const cancelled: string[] = [];
  const started: any[] = [];
  let pending: ((r: 'done' | 'failed') => void) | null = null;
  let cost: number | undefined;
  const host: RunHost = {
    start: async (o) => { started.push(o); return `sess${started.length}`; },
    prompt: (sid, text) => { prompts.push(text); return new Promise((r) => { pending = r; }); },
    cancel: (sid) => { cancelled.push(sid); const p = pending; pending = null; p?.('failed'); },
    onState: (cb) => { ev.on('state', cb); return () => ev.off('state', cb); },
    cost: () => cost,
    filesChanged: () => 3,
    lastReply: () => `reply to: ${prompts.at(-1)}`,
  };
  return {
    host, prompts, cancelled, started,
    finish: async (r: 'done' | 'failed') => { await until(() => pending !== null); const p = pending!; pending = null; p(r); },
    waiting: () => pending !== null,
    state: (sid: string, s: string) => ev.emit('state', sid, s),
    setCost: (c: number) => { cost = c; },
  };
}

function engine(h: ReturnType<typeof fakeHost>, o: { costPollMs?: number; minuteMs?: number } = {}) {
  tempHome();
  const changes: Run[] = [];
  const e = new RunEngine({ host: h.host, costPollMs: o.costPollMs ?? 10, minuteMs: o.minuteMs ?? 60_000 });
  e.on('change', (r: Run) => changes.push(structuredClone(r)));
  return { e, changes };
}

const ended = (e: RunEngine, id: string) => until(() => e.get(id)?.state !== 'running');

test('a one-step run starts a tagged session, sends the prompt and ends done', async () => {
  const h = fakeHost();
  const { e, changes } = engine(h);
  const run = await e.execute(schedule(), 'manual');
  assert.equal(run.state, 'running');
  await h.finish('done');
  await ended(e, run.id);
  const r = e.get(run.id)!;
  assert.equal(r.state, 'done');
  assert.equal(r.sessionId, 'sess1');
  assert.equal(r.filesChanged, 3);
  assert.deepEqual(r.steps.map((s) => s.state), ['done']);
  assert.equal(h.started[0].schedule.runId, run.id);
  assert.equal(h.started[0].title, 'Nightly');
  assert.deepEqual(h.prompts, ['run the tests']);
  assert.ok(changes.length >= 2);
});

test('chain: steps run in order in one session; passSummary prefixes the previous reply', async () => {
  const h = fakeHost();
  const { e } = engine(h);
  const run = await e.execute(schedule({ steps: [
    { prompt: 'generate', continueOnFailure: false, passSummary: false },
    { prompt: 'test', continueOnFailure: false, passSummary: true },
  ] }), 'time');
  await h.finish('done');
  await h.finish('done');
  await ended(e, run.id);
  assert.equal(h.started.length, 1);
  assert.equal(h.prompts[0], 'generate');
  assert.match(h.prompts[1]!, /^Result of the previous step:\nreply to: generate\n\ntest$/);
  assert.equal(e.get(run.id)!.state, 'done');
});

test('chain stops on a failed step unless it may continue', async () => {
  const h = fakeHost();
  const { e } = engine(h);
  const run = await e.execute(schedule({ steps: [
    { prompt: 'a', continueOnFailure: false, passSummary: false },
    { prompt: 'b', continueOnFailure: false, passSummary: false },
  ] }), 'time');
  await h.finish('failed');
  await ended(e, run.id);
  assert.deepEqual(e.get(run.id)!.steps.map((s) => s.state), ['failed', 'skipped']);
  assert.equal(e.get(run.id)!.state, 'failed');
  assert.deepEqual(h.prompts, ['a']);

  const run2 = await e.execute(schedule({ id: 'sch2', steps: [
    { prompt: 'a', continueOnFailure: true, passSummary: false },
    { prompt: 'b', continueOnFailure: false, passSummary: false },
  ] }), 'time');
  await h.finish('failed');
  await h.finish('done');
  await ended(e, run2.id);
  assert.deepEqual(e.get(run2.id)!.steps.map((s) => s.state), ['failed', 'done']);
  assert.equal(e.get(run2.id)!.state, 'failed'); // a failed step still marks the run failed
});

test('time budget: the run is cancelled when it reaches maxMinutes', async () => {
  const h = fakeHost();
  const { e } = engine(h, { minuteMs: 20 });
  const run = await e.execute(schedule({ budget: { maxMinutes: 1 } }), 'time');
  await ended(e, run.id);
  const r = e.get(run.id)!;
  assert.equal(r.state, 'cancelled');
  assert.match(r.message!, /1-minute limit/);
  assert.deepEqual(h.cancelled, ['sess1']);
});

test('cost budget per run cancels the run', async () => {
  const h = fakeHost();
  const { e } = engine(h);
  const run = await e.execute(schedule({ budget: { maxMinutes: 30, maxCostUsd: 0.5 } }), 'time');
  await until(() => h.waiting());
  h.setCost(0.75);
  await ended(e, run.id);
  assert.equal(e.get(run.id)!.state, 'cancelled');
  assert.match(e.get(run.id)!.message!, /\$0\.50/);
  assert.equal(e.get(run.id)!.costUsd, 0.75);
});

test('daily cost budget counts earlier runs of the same schedule today', async () => {
  const h = fakeHost();
  const { e } = engine(h);
  const s = schedule({ budget: { maxMinutes: 30, maxCostUsdPerDay: 1 } });
  const first = await e.execute(s, 'time');
  await until(() => h.waiting());
  h.setCost(0.8);
  await new Promise((r) => setTimeout(r, 30));
  await h.finish('done');
  await ended(e, first.id);
  assert.equal(e.get(first.id)!.state, 'done');
  h.setCost(0);
  const second = await e.execute(s, 'time');
  await until(() => h.waiting());
  h.setCost(0.3); // 0.8 + 0.3 > 1
  await ended(e, second.id);
  assert.equal(e.get(second.id)!.state, 'cancelled');
  assert.match(e.get(second.id)!.message!, /today/);
});

test('waiting on an approval longer than the timeout cancels the run as needs_you', async () => {
  const h = fakeHost();
  const { e } = engine(h, { minuteMs: 10 });
  const run = await e.execute(schedule({ approvalTimeoutMin: 2, budget: { maxMinutes: 100 } }), 'time');
  await until(() => h.waiting());
  h.state('sess1', 'needs_you');
  await ended(e, run.id);
  assert.equal(e.get(run.id)!.state, 'needs_you');
  assert.match(e.get(run.id)!.message!, /approval/);
});

test('an approval answered in time clears the timer', async () => {
  const h = fakeHost();
  const { e } = engine(h, { minuteMs: 10 });
  const run = await e.execute(schedule({ approvalTimeoutMin: 3, budget: { maxMinutes: 100 } }), 'time');
  await until(() => h.waiting());
  h.state('sess1', 'needs_you');
  h.state('sess1', 'working');
  await new Promise((r) => setTimeout(r, 60));
  assert.equal(e.get(run.id)!.state, 'running');
  await h.finish('done');
  await ended(e, run.id);
  assert.equal(e.get(run.id)!.state, 'done');
});

test('cancelRun stops a run', async () => {
  const h = fakeHost();
  const { e } = engine(h);
  const run = await e.execute(schedule(), 'manual');
  await until(() => h.waiting());
  e.cancel(run.id);
  await ended(e, run.id);
  assert.equal(e.get(run.id)!.state, 'cancelled');
  assert.match(e.get(run.id)!.message!, /you/);
});

test('a session that fails to start ends the run failed with the reason', async () => {
  const h = fakeHost();
  h.host.start = async () => { throw new Error('kiro-cli is not logged in'); };
  const { e } = engine(h);
  const run = await e.execute(schedule(), 'manual');
  await ended(e, run.id);
  assert.equal(e.get(run.id)!.state, 'failed');
  assert.match(e.get(run.id)!.message!, /not logged in/);
});

test('runs are saved; a run left running when rc stopped loads as interrupted', async () => {
  const h = fakeHost();
  const { e } = engine(h);
  const run = await e.execute(schedule(), 'manual');
  await until(() => h.waiting());
  const again = new RunEngine({ host: fakeHost().host }); // same RC_HOME: simulates a restart
  const r = again.get(run.id)!;
  assert.equal(r.state, 'interrupted');
  assert.match(r.message!, /rc stopped/);
  assert.equal(again.list({ scheduleId: 'sch1' }).length, 1);
});

test('active() and list() filter by schedule, newest first', async () => {
  const h = fakeHost();
  const { e } = engine(h);
  const a = await e.execute(schedule(), 'manual');
  await until(() => h.waiting());
  assert.deepEqual(e.active().map((r) => r.id), [a.id]);
  e.skip(schedule({ id: 'other', name: 'Other' }), 'time', 'already running');
  assert.equal(e.list().length, 2);
  assert.equal(e.list({ scheduleId: 'other' })[0]!.state, 'skipped');
  await h.finish('done');
  await ended(e, a.id);
  assert.deepEqual(e.active(), []);
});

test('a session that starts after the time limit fired is cancelled, not left running', async () => {
  const h = fakeHost();
  let release!: (id: string) => void;
  h.host.start = () => new Promise((r) => { release = r; });
  const { e } = engine(h, { minuteMs: 10 });
  const run = await e.execute(schedule({ budget: { maxMinutes: 1 } }), 'time');
  await ended(e, run.id);
  assert.equal(e.get(run.id)!.state, 'cancelled');
  release('late-session');
  await until(() => h.cancelled.includes('late-session'));
  assert.equal(h.prompts.length, 0);
});
