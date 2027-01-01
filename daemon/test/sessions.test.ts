import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, realpathSync, symlinkSync } from 'node:fs';
import { join } from 'node:path';
import { SessionManager, ConflictError, relInside } from '../src/sessions.ts';
import { fakeAdapter, until, tempDir } from './helpers.ts';

const managers: SessionManager[] = [];
after(() => managers.forEach((m) => m.endAll()));

function setup(idleMs?: number) {
  const m = new SessionManager({ adapters: [fakeAdapter], dir: tempDir('rc-sess-'), idleMs });
  managers.push(m);
  const events: { id: string; seq: number; event: any }[] = [];
  m.on('event', (id, seq, event) => events.push({ id, seq, event }));
  const activity: boolean[] = [];
  m.on('activity', (a) => activity.push(a));
  const cwd = tempDir('rc-cwd-');
  return { m, events, activity, cwd };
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
  assert.equal(s.title, 'New session');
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

test('turn_end comes after the changes event for that turn', async () => {
  const { m, events, cwd } = setup();
  for (let i = 0; i < 5; i++) {
    const s = await m.create({ cwd, cli: 'fake', askBefore: 'nothing', prompt: `edit f${i}.txt` });
    await until(() => events.some((e) => e.id === s.id && e.event.kind === 'turn_end'));
    const kinds = events.filter((e) => e.id === s.id).map((e) => e.event.kind);
    assert.ok(kinds.indexOf('changes') > -1 && kinds.indexOf('changes') < kinds.indexOf('turn_end'), kinds.join(','));
  }
});

test('a session created without a prompt is idle, not starting', async () => {
  const { m, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
  assert.equal(m.get(s.id)!.state, 'idle');
  m.end(s.id);
});

test('end() cancels pending permissions so they cannot be answered or re-notified', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
  m.prompt(s.id, 'run ls').catch(() => {});
  await until(() => m.get(s.id)!.state === 'needs_you');
  const rid = m.get(s.id)!.pendingPermission!.requestId;
  m.end(s.id);
  assert.equal(m.get(s.id)!.pendingPermission, undefined);
  assert.ok(events.some((e) => e.event.kind === 'permission_resolved' && e.event.by === 'cancel'));
  assert.throws(() => m.answer(s.id, rid, 'allow'), ConflictError);
});

test('two prompts racing on an idled-out session revive one agent; the second is queued and runs next', async () => {
  process.env.FAKE_LOAD = '1';
  try {
    let spawns = 0;
    const counting = { ...fakeAdapter, spawn: (o: any) => { spawns++; return fakeAdapter.spawn(o); } };
    const m = new SessionManager({ adapters: [counting], dir: tempDir('rc-sess-'), idleMs: 50 });
    managers.push(m);
    const cwd = tempDir('rc-cwd-');
    const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo a' });
    await until(() => spawns === 1 && m.get(s.id)!.state === 'idle' && !(m as any).sessions.get(s.id).agent);
    const results = await Promise.allSettled([m.prompt(s.id, 'echo b'), m.prompt(s.id, 'echo c')]);
    assert.equal(results.filter((r) => r.status === 'fulfilled').length, 2);
    await until(() => m.log(s.id).since(0).filter((e) => e.event.kind === 'turn_end').length === 3);
    assert.equal(spawns, 2);
    m.end(s.id);
  } finally {
    delete process.env.FAKE_LOAD;
  }
});

test('relInside keeps agent paths inside the project', () => {
  assert.equal(relInside('/p', 'a/../../x'), undefined);
  assert.equal(relInside('/p', '/p/a/../b.txt'), 'b.txt');
  assert.equal(relInside('/p', '/etc/passwd'), undefined);
  assert.equal(relInside('/p', '..env'), '..env');
});

test('ended sessions are forgotten after the TTL (logs stay on disk)', async () => {
  const m = new SessionManager({ adapters: [fakeAdapter], dir: tempDir('rc-sess-'), endedTtlMs: 50 });
  managers.push(m);
  const s = await m.create({ cwd: tempDir('rc-cwd-'), cli: 'fake', askBefore: 'risky' });
  m.end(s.id);
  await until(() => m.get(s.id) === undefined);
  assert.deepEqual(m.list(), []);
});

test('relInside accepts real paths when the project was opened through a symlink', () => {
  const real = tempDir('rc-real-');
  const link = join(tempDir('rc-link-'), 'link');
  symlinkSync(real, link);
  assert.equal(relInside(link, join(realpathSync(real), 'notes.txt'), realpathSync(link)), 'notes.txt');
  assert.equal(relInside(link, join(link, 'a.txt'), realpathSync(link)), 'a.txt');
});

test('two approvals at once are both listed, oldest first; answering one keeps the other', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
  m.prompt(s.id, 'two').catch(() => {});
  await until(() => (m.get(s.id)!.pending?.length ?? 0) === 2);
  const [first, second] = m.get(s.id)!.pending!;
  assert.equal(first.title, 'first cmd');
  assert.equal(second.title, 'second cmd');
  m.answer(s.id, first.requestId, 'allow');
  assert.deepEqual(m.get(s.id)!.pending!.map((p) => p.requestId), [second.requestId]);
  assert.equal(m.get(s.id)!.pendingPermission!.requestId, second.requestId);
  m.answer(s.id, second.requestId, 'deny');
  await until(() => events.some((e) => e.event.kind === 'turn_end'));
  assert.ok(events.some((e) => e.event.update?.content?.text === 'a:allow b:deny'));
  m.end(s.id);
});

test('a prompt sent while a turn runs is queued and runs right after it', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
  m.prompt(s.id, 'slow').catch(() => {});
  await until(() => m.get(s.id)!.state === 'working');
  await m.prompt(s.id, 'echo next');
  const q = events.find((e) => e.event.kind === 'queued')!;
  assert.deepEqual({ text: q.event.text, position: q.event.position }, { text: 'echo next', position: 1 });
  assert.equal(m.get(s.id)!.queued, 1);
  m.cancel(s.id); // ends "slow"… and clears the queue
  await until(() => events.some((e) => e.event.kind === 'queue_cleared'));
  assert.equal(events.find((e) => e.event.kind === 'queue_cleared')!.event.count, 1);
  assert.equal(m.get(s.id)!.queued, 0);
  m.end(s.id);
});

test('queued prompts run in order after the current turn ends', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
  m.prompt(s.id, 'run ls').catch(() => {});
  await until(() => (m.get(s.id)!.pending?.length ?? 0) === 1);
  await m.prompt(s.id, 'echo one');
  await m.prompt(s.id, 'echo two');
  m.answer(s.id, m.get(s.id)!.pending![0].requestId, 'allow');
  await until(() => events.filter((e) => e.event.kind === 'turn_end').length === 3);
  const users = events.filter((e) => e.event.kind === 'user').map((e) => e.event.text);
  assert.deepEqual(users, ['run ls', 'echo one', 'echo two']);
  assert.equal(m.get(s.id)!.queued, 0);
  m.end(s.id);
});

test('the queue holds at most 5 follow-ups', async () => {
  const { m, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
  m.prompt(s.id, 'slow').catch(() => {});
  await until(() => m.get(s.id)!.state === 'working');
  for (let i = 0; i < 5; i++) await m.prompt(s.id, `echo ${i}`);
  await assert.rejects(m.prompt(s.id, 'echo 6'), ConflictError);
  m.end(s.id);
});

test('attachments reach the agent as content blocks and show on the user event without image data', async () => {
  process.env.FAKE_IMAGE = '1';
  try {
    const { m, events, cwd } = setup();
    const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
    await m.prompt(s.id, 'blocks please', [{ kind: 'image', mime: 'image/png', dataB64: 'iVBORw0KGgo=', name: 'shot.png' }]);
    await until(() => events.some((e) => e.event.kind === 'turn_end'));
    assert.ok(events.some((e) => e.event.update?.content?.text === 'text,image'));
    const user = events.find((e) => e.event.kind === 'user')!.event;
    assert.deepEqual(user.attachments, [{ kind: 'image', name: 'shot.png' }]);
    assert.ok(!JSON.stringify(user).includes('iVBOR'));
    m.end(s.id);
  } finally {
    delete process.env.FAKE_IMAGE;
  }
});

test('an agent without image support gets the saved path in the text instead', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
  await m.prompt(s.id, 'blocks please', [{ kind: 'image', mime: 'image/png', dataB64: 'iVBORw0KGgo=' }]);
  await until(() => events.some((e) => e.event.kind === 'turn_end'));
  assert.ok(events.some((e) => e.event.update?.content?.text === 'text'));
  m.end(s.id);
});

test('a queued prompt that cannot start reports an error and the rest of the queue still runs', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
  m.prompt(s.id, 'run ls').catch(() => {});
  await until(() => (m.get(s.id)!.pending?.length ?? 0) === 1);
  const tooBig = Buffer.alloc(5 * 1024 * 1024 + 10).toString('base64');
  await m.prompt(s.id, 'echo bad', [{ kind: 'image', mime: 'image/png', dataB64: tooBig }]);
  await m.prompt(s.id, 'echo good');
  m.answer(s.id, m.get(s.id)!.pending![0].requestId, 'allow');
  await until(() => events.some((e) => e.event.update?.content?.text === 'good'));
  assert.ok(events.some((e) => e.event.kind === 'error' && /queued message/i.test(e.event.message)));
  m.end(s.id);
});

test('a first prompt that cannot start leaves the session idle with an error, not stuck starting', async () => {
  const { m, events, cwd } = setup();
  const tooBig = Buffer.alloc(5 * 1024 * 1024 + 10).toString('base64');
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo x', attachments: [{ kind: 'image', mime: 'image/png', dataB64: tooBig }] });
  await until(() => events.some((e) => e.event.kind === 'error'));
  assert.notEqual(m.get(s.id)!.state, 'starting');
  m.end(s.id);
});

test('a name given at creation is the title, and the task still runs as the first message', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo hi', title: '  Fix   login  ' });
  assert.equal(s.title, 'Fix login');
  await until(() => events.some((e) => e.event.kind === 'turn_end'));
  assert.ok(events.some((e) => e.event.kind === 'user' && e.event.text === 'echo hi'));
  m.end(s.id);
});

test('queued items carry ids; sendNow stops the turn and sends that one next, keeping the rest in order', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
  m.prompt(s.id, 'slow').catch(() => {});
  await until(() => m.get(s.id)!.state === 'working');
  await m.prompt(s.id, 'echo one');
  await m.prompt(s.id, 'echo two');
  const ids = events.filter((e) => e.event.kind === 'queued').map((e) => e.event.queueId);
  assert.equal(ids.length, 2);
  assert.ok(ids.every(Boolean) && ids[0] !== ids[1]);
  m.sendNow(s.id, ids[1]);
  await until(() => events.filter((e) => e.event.kind === 'turn_end').length === 3);
  const users = events.filter((e) => e.event.kind === 'user').map((e) => e.event.text);
  assert.deepEqual(users, ['slow', 'echo two', 'echo one']);
  assert.ok(!events.some((e) => e.event.kind === 'queue_cleared'));
  assert.throws(() => m.sendNow(s.id, 'nope'), /queued message not found/);
  m.end(s.id);
});

test('an agent question is pending until answered; the answer goes back to the agent', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'ask' });
  await until(() => (m.get(s.id)!.questions?.length ?? 0) === 1);
  assert.equal(m.get(s.id)!.state, 'needs_you');
  const q = events.find((e) => e.event.kind === 'question')!.event.question;
  assert.equal(q.fields[0].options[1].value, 'SQLite');
  m.answerQuestion(s.id, q.requestId, 'accept', { question_0: 'SQLite' });
  await until(() => events.some((e) => e.event.kind === 'turn_end'));
  assert.ok(events.some((e) => e.event.kind === 'question_resolved' && e.event.requestId === q.requestId));
  assert.ok(events.some((e) => e.event.update?.content?.text === 'accept:{"question_0":"SQLite"}'));
  assert.equal(m.get(s.id)!.questions?.length, 0);
  assert.throws(() => m.answerQuestion(s.id, q.requestId, 'accept', {}), /already answered/);
  m.end(s.id);
});

test('stopping a turn cancels a waiting question', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'ask' });
  await until(() => (m.get(s.id)!.questions?.length ?? 0) === 1);
  m.cancel(s.id);
  await until(() => events.some((e) => e.event.update?.content?.text === 'cancel'));
  m.end(s.id);
});

test('a stale send-now flag never makes a later real failure look intentional', async () => {
  const { m, events, cwd } = setup();
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky' });
  await until(() => m.get(s.id)!.state === 'idle');
  (m as any).sessions.get(s.id).keepQueue = true; // what a send-now whose turn died on another path could leave behind
  const before = events.length;
  await m.prompt(s.id, 'fail').catch(() => {});
  await until(() => m.get(s.id)!.state !== 'working');
  assert.equal(m.get(s.id)!.state, 'error');
  assert.ok(events.slice(before).some((e) => e.event.kind === 'error'));
  m.end(s.id);
});

test('resume shows the earlier conversation the agent replays on load; old edits are history, not this session\'s changes', async () => {
  process.env.FAKE_LOAD = '1';
  process.env.FAKE_REPLAY = '1';
  try {
    const cwd = tempDir('rc-cwd-');
    const saving = { ...fakeAdapter, listSaved: async () => [{ id: 'old-1', cwd, title: 'Fix login', updatedAt: '' }] };
    const m = new SessionManager({ adapters: [saving], dir: tempDir('rc-sess-') });
    managers.push(m);
    const s = await m.resume('old-1');
    const evs = m.log(s.id).since(0).map((e) => e.event);
    // the phone only learns about a session from a state event: it must come before the history, or the app drops it
    assert.equal(evs[0].kind, 'state');
    // your earlier message comes back as one user message, before the agent's reply
    assert.deepEqual(evs.filter((e) => e.kind === 'user').map((e) => e.text), ['Fix the login bug']);
    const reply = evs.filter((e) => e.kind === 'acp' && e.update.sessionUpdate === 'agent_message_chunk').map((e) => e.update.content.text).join('');
    assert.equal(reply, 'Fixed it.');
    assert.ok(evs.findIndex((e) => e.kind === 'user') < evs.findIndex((e) => e.kind === 'acp' && e.update.sessionUpdate === 'agent_message_chunk'));
    assert.ok(evs.some((e) => e.kind === 'acp' && e.update.toolCallId === 'old-edit'));
    assert.equal(m.touched(s.id).size, 0); // history edits are not this session's changes
    assert.equal(m.get(s.id)!.state, 'idle');
    // a new message after resuming works and comes after the history
    await m.prompt(s.id, 'echo again');
    await until(() => m.log(s.id).since(0).some((e) => e.event.kind === 'turn_end'));
    assert.deepEqual(m.log(s.id).since(0).filter((e) => e.event.kind === 'user').map((e) => e.event.text), ['Fix the login bug', 'echo again']);
    m.end(s.id);
  } finally {
    delete process.env.FAKE_LOAD;
    delete process.env.FAKE_REPLAY;
  }
});

test('waking an idled-out session does not duplicate the history the agent replays', async () => {
  process.env.FAKE_LOAD = '1';
  process.env.FAKE_REPLAY = '1';
  try {
    const m = new SessionManager({ adapters: [fakeAdapter], dir: tempDir('rc-sess-'), idleMs: 50 });
    managers.push(m);
    const cwd = tempDir('rc-cwd-');
    const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo a' });
    await until(() => m.get(s.id)!.state === 'idle' && !(m as any).sessions.get(s.id).agent);
    await m.prompt(s.id, 'echo b');
    await until(() => m.log(s.id).since(0).filter((e) => e.event.kind === 'turn_end').length === 2);
    assert.deepEqual(m.log(s.id).since(0).filter((e) => e.event.kind === 'user').map((e) => e.event.text), ['echo a', 'echo b']);
    m.end(s.id);
  } finally {
    delete process.env.FAKE_LOAD;
    delete process.env.FAKE_REPLAY;
  }
});

test('note tools: servers from setMcp go to agents that support http MCP, keyed by the rc session id; ending forgets it', async () => {
  const said = (events: { id: string; event: any }[], id: string) => events.filter((e) => e.id === id && e.event.kind === 'acp' && e.event.update?.sessionUpdate === 'agent_message_chunk').map((e) => e.event.update.content.text);
  const { m, events, cwd } = setup();
  const asked: string[][] = [];
  const forgot: string[] = [];
  m.setMcp({ serverFor: (key, dir) => { asked.push([key, dir]); return [{ type: 'http', name: 'rc-notes', url: 'http://x/mcp', headers: [] }]; }, forget: (key) => forgot.push(key) });
  const plain = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'mcp' });
  await until(() => said(events, plain.id).length === 1);
  assert.deepEqual(said(events, plain.id), ['[]'], 'no http MCP support → no servers');
  assert.deepEqual(asked, []);
  process.env.FAKE_MCP = '1';
  try {
    const s = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'mcp' });
    await until(() => said(events, s.id).length === 1);
    assert.deepEqual(said(events, s.id), ['["rc-notes"]']);
    assert.deepEqual(asked, [[s.id, cwd]]);
    m.end(s.id);
    assert.ok(forgot.includes(s.id));
  } finally {
    delete process.env.FAKE_MCP;
  }
  m.end(plain.id);
});

test('personal notes: an AI write is rejected before the policy runs, even with askBefore nothing', async () => {
  const { m, events, cwd } = setup();
  const personal = join(realpathSync(tempDir('rc-personal-')), 'My learning');
  mkdirSync(personal);
  m.setPersonalDirs(() => [personal]);
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'nothing', prompt: `run echo hi > ${personal}/x.md` });
  await until(() => events.some((e) => e.event.kind === 'turn_end'));
  assert.ok(!states(events).includes('needs_you'));
  const resolved = events.find((e) => e.event.kind === 'permission_resolved')!.event;
  assert.equal(resolved.by, 'policy');
  assert.equal(resolved.optionId, 'deny');
  assert.equal(resolved.reason, 'Blocked: personal notes are read-only for the AI');
  const text = events.filter((e) => e.event.kind === 'acp').map((e) => e.event.update.content?.text);
  assert.ok(text.includes('chose:deny'));
  m.end(s.id);
});

test('personal notes: a command that does not touch them still follows the policy', async () => {
  const { m, events, cwd } = setup();
  m.setPersonalDirs(() => [join(cwd, 'nowhere')]);
  const s = await m.create({ cwd, cli: 'fake', askBefore: 'nothing', prompt: 'run echo hi > out.txt' });
  await until(() => events.some((e) => e.event.kind === 'turn_end'));
  const resolved = events.find((e) => e.event.kind === 'permission_resolved')!.event;
  assert.equal(resolved.optionId, 'allow');
  assert.equal(resolved.reason, undefined);
  m.end(s.id);
});

test('boardTools: false reaches serverFor on create and on revive; other sessions ask with board tools on', async () => {
  process.env.FAKE_MCP = '1';
  process.env.FAKE_LOAD = '1';
  try {
    const m = new SessionManager({ adapters: [fakeAdapter], dir: tempDir('rc-sess-'), idleMs: 50 });
    managers.push(m);
    const cwd = tempDir('rc-cwd-');
    const asked: [string, unknown][] = [];
    m.setMcp({ serverFor: (key, _dir, o) => { asked.push([key, o?.boardTools]); return []; }, forget: () => {} });
    const internal = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo a', boardTools: false });
    await until(() => m.get(internal.id)!.state === 'idle' && !(m as any).sessions.get(internal.id).agent);
    await m.prompt(internal.id, 'echo c'); // revive: loadSession asks for servers again
    const normal = await m.create({ cwd, cli: 'fake', askBefore: 'risky', prompt: 'echo b' });
    await until(() => asked.filter(([k]) => k === internal.id).length === 2);
    assert.deepEqual(asked.filter(([k]) => k === internal.id).map(([, b]) => b), [false, false]);
    assert.deepEqual(asked.filter(([k]) => k === normal.id).map(([, b]) => b), [true]);
    m.end(internal.id); m.end(normal.id);
  } finally {
    delete process.env.FAKE_MCP;
    delete process.env.FAKE_LOAD;
  }
});
