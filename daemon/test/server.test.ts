import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, readdirSync, realpathSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import WebSocket from 'ws';
import { tempHome, fakeAdapter, until, tempDir } from './helpers.ts';
import { loadConfig } from '../src/config.ts';
import { SessionManager } from '../src/sessions.ts';
import { Awake } from '../src/awake.ts';
import { startServer, type ServerDeps } from '../src/server.ts';
import { writeStore } from '../src/store.ts';
import { NOTICE_REF_MAX, NOTICE_TEXT_MAX, NOTICE_TITLE_MAX } from '../src/constants/index.ts';

const cleanups: (() => unknown)[] = [];
after(async () => { for (const c of cleanups) await c(); });

async function boot(extra: Partial<ServerDeps> = {}) {
  const home = tempHome();
  const config = { ...loadConfig(), port: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const awake = new Awake(null);
  // the knowledge graph never looks at the real home folder in tests
  const kHome = realpathSync(tempDir('rc-srv-home-'));
  const srv = await startServer({ config, sessions, awake, adapters: [fakeAdapter], os: 'mac', tunnel: () => ({ url: 'https://a-b.trycloudflare.com', healthy: true }), knowledge: { home: kHome, claudeRoot: join(kHome, '.claude', 'projects') }, ...extra });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  return { config, sessions, srv };
}

type Client = { ws: WebSocket; frames: any[]; closed: Promise<number>; req: (type: string, body?: object) => Promise<any> };

function connect(port: number, headers: Record<string, string> = {}): Promise<Client> {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`ws://127.0.0.1:${port}/v1`, { headers });
    const frames: any[] = [];
    let id = 0;
    const waiters = new Map<number, (f: any) => void>();
    const closed = new Promise<number>((r) => ws.on('close', (code) => r(code)));
    ws.on('message', (d) => {
      const f = JSON.parse(String(d));
      frames.push(f);
      if (f.replyTo !== undefined) waiters.get(f.replyTo)?.(f);
    });
    cleanups.unshift(() => ws.terminate());
    ws.on('open', () =>
      resolve({
        ws, frames, closed,
        req: (type, body = {}) => new Promise((r) => { const i = ++id; waiters.set(i, r); ws.send(JSON.stringify({ id: i, type, ...body })); }),
      }),
    );
    ws.on('error', reject);
  });
}

const events = (c: Client) => c.frames.filter((f) => f.type === 'event' && f.sessionId);

function repo(): string {
  const d = tempDir('rc-srv-');
  execFileSync('git', ['init', '-q', '-b', 'main'], { cwd: d });
  execFileSync('git', ['-c', 'user.email=t@t', '-c', 'user.name=t', 'commit', '-q', '--allow-empty', '-m', 'i'], { cwd: d });
  return d;
}

test('bad token → unauthorized and close 4401', async () => {
  const { srv } = await boot();
  const c = await connect(srv.port);
  const r = await c.req('hello', { token: 'nope', protocol: 2, lastSeq: {} });
  assert.equal(r.ok, false);
  assert.equal(r.error.code, 'unauthorized');
  assert.equal(await c.closed, 4401);
  await srv.close();
});

test('non-hello first frame → close 4401', async () => {
  const { srv } = await boot();
  const c = await connect(srv.port);
  c.ws.send(JSON.stringify({ id: 1, type: 'listSessions' }));
  assert.equal(await c.closed, 4401);
  await srv.close();
});

test('hello returns machine and sessions', async () => {
  const { srv, config } = await boot();
  const c = await connect(srv.port);
  const r = await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.equal(r.ok, true);
  assert.equal(r.machine.name, config.name);
  assert.deepEqual(r.machine.clis.map((x: any) => x.id), ['fake']);
  assert.deepEqual(r.sessions, []);
  c.ws.terminate();
  await srv.close();
});

test('newSession streams sequenced events; reconnect replays exactly the missed ones', async () => {
  const { srv, config, sessions } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const r = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'echo hi' });
  assert.equal(r.ok, true);
  const id = r.session.id;
  await until(() => events(c).some((f) => f.event.kind === 'turn_end'));
  const total = sessions.log(id).lastSeq;
  assert.deepEqual(events(c).map((f) => f.seq), Array.from({ length: total }, (_, i) => i + 1));
  c.ws.terminate();

  const c2 = await connect(srv.port);
  await c2.req('hello', { token: config.token, protocol: 2, lastSeq: { [id]: 2 } });
  await until(() => events(c2).length === total - 2);
  await new Promise((r) => setTimeout(r, 50));
  assert.deepEqual(events(c2).map((f) => f.seq), Array.from({ length: total - 2 }, (_, i) => i + 3));
  c2.ws.terminate();
  sessions.endAll();
  await srv.close();
});

test('permission answered twice → second is conflict', async () => {
  const { srv, config, sessions } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'run ls' });
  await until(() => events(c).some((f) => f.event.kind === 'permission'));
  const rq = events(c).find((f) => f.event.kind === 'permission').event.request;
  const a = await c.req('permission', { sessionId: session.id, requestId: rq.requestId, optionId: 'allow' });
  const b = await c.req('permission', { sessionId: session.id, requestId: rq.requestId, optionId: 'allow' });
  assert.equal(a.ok, true);
  assert.equal(b.error.code, 'conflict');
  sessions.endAll();
  c.ws.terminate();
  await srv.close();
});

test('getChanges lists the session file; discard of a file with prior edits needs confirmation', async () => {
  const { srv, config, sessions } = await boot();
  const cwd = repo();
  writeFileSync(join(cwd, 'x.txt'), 'mine\n'); // owner's uncommitted file before the session
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd, cli: 'fake', askBefore: 'nothing', prompt: 'edit x.txt' });
  await until(() => events(c).some((f) => f.event.kind === 'turn_end'));
  const ch = await c.req('getChanges', { sessionId: session.id });
  const x = ch.files.find((f: any) => f.path === 'x.txt');
  assert.equal(x.fromSession, true);
  assert.equal(x.hadPriorChanges, true);
  assert.equal(ch.otherSessionInRepo, false);
  const d = await c.req('discard', { sessionId: session.id, paths: ['x.txt'], confirmPrior: false });
  assert.equal(d.error.code, 'conflict');
  assert.deepEqual(d.error.paths, ['x.txt']);
  const d2 = await c.req('discard', { sessionId: session.id, paths: ['x.txt'], confirmPrior: true });
  assert.equal(d2.ok, true);
  sessions.endAll();
  c.ws.terminate();
  await srv.close();
});

test('commit commits only session files', async () => {
  const { srv, config, sessions } = await boot();
  const cwd = repo();
  writeFileSync(join(cwd, 'mine.txt'), 'owner\n');
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd, cli: 'fake', askBefore: 'nothing', prompt: 'edit a.txt' });
  await until(() => events(c).some((f) => f.event.kind === 'turn_end'));
  const r = await c.req('commit', { sessionId: session.id, message: 'agent work' });
  assert.equal(r.ok, true);
  assert.match(r.commit, /^[0-9a-f]+$/);
  const left = execFileSync('git', ['status', '--porcelain'], { cwd }).toString();
  assert.match(left, /mine\.txt/);
  assert.doesNotMatch(left, /a\.txt/);
  sessions.endAll();
  c.ws.terminate();
  await srv.close();
});

test('file routes: escapes are bad_request; diff, files and usage work', async () => {
  const { srv, config, sessions } = await boot();
  const cwd = repo();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd, cli: 'fake', askBefore: 'nothing', prompt: 'edit n.txt' });
  await until(() => events(c).some((f) => f.event.kind === 'turn_end'));
  for (const path of ['../x', '/etc/passwd']) {
    assert.equal((await c.req('readFile', { sessionId: session.id, path })).error.code, 'bad_request');
    assert.equal((await c.req('getDiff', { sessionId: session.id, path })).error.code, 'bad_request');
    assert.equal((await c.req('listFiles', { sessionId: session.id, path })).error.code, 'bad_request');
  }
  const d = await c.req('getDiff', { sessionId: session.id, path: 'n.txt' });
  assert.match(d.diff, /\+hello/);
  assert.equal(d.truncated, false);
  const f = await c.req('listFiles', { sessionId: session.id, path: '' });
  assert.ok(f.entries.some((e: any) => e.path === 'n.txt'));
  assert.equal((await c.req('readFile', { sessionId: session.id, path: 'n.txt' })).text, 'hello\n');
  const u = await c.req('getUsage', { days: 7 });
  assert.equal(u.days.length, 7);
  assert.equal(u.days[6].prompts, 1);
  const dirs = await c.req('listDirs', { path: cwd });
  assert.equal(dirs.ok, true);
  sessions.endAll();
  c.ws.terminate();
  await srv.close();
});

test('server listens on 127.0.0.1 only and answers /healthz', async () => {
  const { srv } = await boot();
  const ok = await fetch(`http://127.0.0.1:${srv.port}/healthz`);
  assert.equal(ok.status, 200);
  assert.equal(await ok.text(), 'ok');
  assert.equal((await fetch(`http://127.0.0.1:${srv.port}/`)).status, 404);
  assert.equal(srv.address, '127.0.0.1');
});

test('a client that never says hello is closed within 5 s', async () => {
  const { srv } = await boot();
  const c = await connect(srv.port);
  const t0 = Date.now();
  assert.equal(await c.closed, 4401);
  assert.ok(Date.now() - t0 < 5_500);
});

test('5 bad hellos from one Cloudflare client IP lock it out, even with the right token', async () => {
  const { config, srv } = await boot();
  const bad = { 'CF-Connecting-IP': '203.0.113.9' };
  for (let i = 0; i < 5; i++) {
    const c = await connect(srv.port, bad);
    await c.req('hello', { token: 'f'.repeat(64), protocol: 2, lastSeq: {} });
    await c.closed;
  }
  await assert.rejects(connect(srv.port, bad), /429/);
  const other = await connect(srv.port, { 'CF-Connecting-IP': '198.51.100.4' });
  const r = await other.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.equal(r.ok, true);
});

test('hello reply carries os, tunnel and awake method', async () => {
  const { config, srv } = await boot();
  const c = await connect(srv.port);
  const r = await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.equal(r.machine.os, 'mac');
  assert.deepEqual(r.machine.tunnel, { url: 'https://a-b.trycloudflare.com', healthy: true });
  assert.deepEqual(r.machine.awake, { holding: false, lidProtected: false, lidWanted: true, method: null, reason: 'refused', detail: "Keeping awake isn't supported on this computer" });
});

test('broadcastMachine pushes a machine event (used when the tunnel changes)', async () => {
  const { config, srv } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  await srv.broadcastMachine();
  await until(() => c.frames.some((f) => f.type === 'event' && f.sessionId === null && f.event.kind === 'machine'));
});

test('a follow-up queued by a phone that then disconnects still runs, and replays once', async () => {
  const { config, sessions, srv } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'run ls' });
  await until(() => (sessions.get(session.id)!.pending?.length ?? 0) === 1);
  const r = await c.req('prompt', { sessionId: session.id, text: 'echo later' });
  assert.equal(r.ok, true);
  c.ws.close();
  sessions.answer(session.id, sessions.get(session.id)!.pending![0].requestId, 'allow');
  await until(() => sessions.log(session.id).since(0).filter((e) => e.event.kind === 'turn_end').length === 2);
  const c2 = await connect(srv.port);
  await c2.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  await until(() => events(c2).some((f) => f.event.kind === 'turn_end' && f.seq === sessions.get(session.id)!.lastSeq - 1) || events(c2).length >= sessions.get(session.id)!.lastSeq);
  assert.equal(events(c2).filter((f) => f.event.kind === 'user' && f.event.text === 'echo later').length, 1);
});

test('prompt: a full queue and a bad attachment come back as errors', async () => {
  const { config, sessions, srv } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'slow' });
  await until(() => sessions.get(session.id)!.state === 'working');
  for (let i = 0; i < 5; i++) assert.equal((await c.req('prompt', { sessionId: session.id, text: `echo ${i}` })).ok, true);
  const full = await c.req('prompt', { sessionId: session.id, text: 'echo 6' });
  assert.equal(full.error.code, 'conflict');
  const bad = await c.req('prompt', { sessionId: session.id, text: 'x', attachments: [{ kind: 'file', path: '../../etc/passwd' }] });
  assert.equal(bad.error.code, 'bad_request');
  sessions.end(session.id);
});

test('revertHunk: escapes are bad_request; a stale hash is a conflict', async () => {
  const { config, srv } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const cwd = repo();
  writeFileSync(join(cwd, 'n.txt'), 'hello\n');
  const { session } = await c.req('newSession', { cwd, cli: 'fake', askBefore: 'risky' });
  const esc = await c.req('revertHunk', { sessionId: session.id, path: '../x', hunk: 0, hunkHash: 'x' });
  assert.equal(esc.error.code, 'bad_request');
  const stale = await c.req('revertHunk', { sessionId: session.id, path: 'n.txt', hunk: 0, hunkHash: 'nope' });
  assert.equal(stale.error.code, 'conflict');
});

test('newSession with a bad attachment is a bad_request', async () => {
  const { config, srv } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const r = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'x', attachments: [{ kind: 'file', path: '../../etc/passwd' }] });
  assert.equal(r.error.code, 'bad_request');
});

test('setLidProtection saves the choice, applies it and reports it in machine', async () => {
  const { srv, config } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const r = await c.req('setLidProtection', { on: false });
  assert.equal(r.ok, true, JSON.stringify(r));
  assert.equal(loadConfig().lidProtection, false);
  await until(() => c.frames.some((f) => f.type === 'event' && f.event?.kind === 'machine' && f.event.machine?.awake?.lidWanted === false));
  assert.equal((await c.req('setLidProtection', { on: 'yes' })).error?.code, 'bad_request');
});

test('hello advertises the new features; setLidTimeout accepts only the offered choices', async () => {
  const { srv, config } = await boot();
  const c = await connect(srv.port);
  const r = await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.deepEqual([...r.machine.features].sort(), ['boardAi', 'boardShare', 'boards', 'lidTimeout', 'newSessionTitle', 'questions', 'recap', 'schedules', 'sendNow', 'update', 'webhooks', 'globalLists', 'knowledge', 'notes', 'memoryLine', 'contextMeter', 'failover', 'codeMap', 'containers', 'rules', 'sealedTunnel', 'phones', 'browser'].sort());
  assert.equal(r.machine.version.package, '0.1.0');
  assert.match(r.machine.version.commit, /^[0-9a-f]{7,40}$/);
  assert.equal((await c.req('setLidTimeout', { minutes: 30 })).ok, true);
  assert.equal(config.lidTimeoutMin, 30);
  assert.equal((await c.req('setLidTimeout', { minutes: 0 })).ok, true);
  assert.equal(config.lidTimeoutMin, undefined);
  assert.equal((await c.req('setLidTimeout', { minutes: 7 })).error.code, 'bad_request');
  c.ws.terminate();
  await srv.close();
});

test('rules requests are wired and refuse a bad project or memory name without touching files', async () => {
  const { srv, config } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.equal((await c.req('rulesList', { project: 'relative/dir' })).error?.code, 'bad_request');
  assert.equal((await c.req('rulesRead', { scope: 'nope', project: '/' })).error?.code, 'bad_request');
  assert.equal((await c.req('memoryDelete', { project: '/', file: '../x.md' })).error?.code, 'bad_request');
  assert.equal((await c.req('rulesAdd', { project: '/', text: '  ' })).error?.code, 'bad_request');
  c.ws.terminate();
  await srv.close();
});

test('newSession title, sendNow and answerQuestion work over the socket', async () => {
  const { srv, config, sessions } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'ask', title: 'Pick a db' });
  assert.equal(session.title, 'Pick a db');
  await until(() => events(c).some((f) => f.event.kind === 'question'));
  const q = events(c).find((f) => f.event.kind === 'question').event.question;
  const bad = await c.req('answerQuestion', { sessionId: session.id, requestId: q.requestId, action: 'maybe' });
  assert.equal(bad.error.code, 'bad_request');
  const ok = await c.req('answerQuestion', { sessionId: session.id, requestId: q.requestId, action: 'accept', values: { question_0: 'Redis' } });
  assert.equal(ok.ok, true);
  await until(() => events(c).some((f) => f.event.kind === 'turn_end'));
  const nf = await c.req('sendNow', { sessionId: session.id, queueId: 'q-nope' });
  assert.equal(nf.error.code, 'not_found');
  sessions.endAll();
  c.ws.terminate();
  await srv.close();
});

test('a phone that drops while hello is being answered is not counted as connected', async () => {
  const home = tempHome();
  const config = { ...loadConfig(), port: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const counts: number[] = [];
  const awake = new (class extends Awake { setClients(n: number) { counts.push(n); return super.setClients(n); } })(null);
  let release!: () => void;
  const gate = new Promise<void>((r) => (release = r));
  const slow = { ...fakeAdapter, detect: async () => { await gate; return fakeAdapter.detect(); } };
  const srv = await startServer({ config, sessions, awake, adapters: [slow], os: 'mac', tunnel: () => ({ url: null, healthy: false }) });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  const c = await connect(srv.port);
  c.ws.send(JSON.stringify({ id: 1, type: 'hello', token: config.token, protocol: 2, lastSeq: {} }));
  await new Promise((r) => setTimeout(r, 50));
  c.ws.terminate();
  await c.closed;
  await new Promise((r) => setTimeout(r, 50));
  release();
  await new Promise((r) => setTimeout(r, 100));
  assert.ok(!counts.includes(1), `counts ${JSON.stringify(counts)}`);
  await srv.close();
});

test('notify sends a machine-level notice event to every signed-in phone, with text capped', async () => {
  const { srv, config } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  srv.notify({ topic: 'schedule_run', title: 'Nightly tests'.padEnd(500, '!'), text: 'Passed. '.repeat(500), ref: 'sched-1' });
  await until(() => c.frames.some((f) => f.type === 'event' && f.event?.kind === 'notice'));
  const f = c.frames.find((x) => x.event?.kind === 'notice');
  assert.equal(f.sessionId, null);
  assert.equal(f.seq, 0);
  assert.equal(f.event.topic, 'schedule_run');
  assert.equal(f.event.ref, 'sched-1');
  assert.ok(f.event.title.startsWith('Nightly tests') && f.event.title.length <= NOTICE_TITLE_MAX);
  assert.ok(f.event.text.length <= NOTICE_TEXT_MAX);
  // Text that may come from a client link: control and bidi characters removed, ref capped; bad topic dropped, not thrown.
  srv.notify({ topic: 'board_comment', title: 'Ana\u202Egpj.exe\u0007', text: 'line1\nline2\u0000', ref: 'r'.repeat(1000) });
  await until(() => c.frames.some((x) => x.event?.kind === 'notice' && x.event.topic === 'board_comment'));
  const b = c.frames.find((x) => x.event?.topic === 'board_comment');
  assert.equal(b.event.title, 'Anagpj.exe');
  assert.equal(b.event.text, 'line1 line2');
  assert.equal(b.event.ref.length, NOTICE_REF_MAX);
  assert.doesNotThrow(() => srv.notify({ topic: 'nope' as never, title: 't', text: 'x' }));
  c.ws.terminate();
});

test('update feature: updateCheck and updateApply go through the injected updater and progress is broadcast', async () => {
  const home = tempHome();
  const config = { ...loadConfig(), port: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  let progress: ((p: any) => void) | null = null;
  const updater = {
    check: async () => ({ current: 'aaaaaaa', latest: 'bbbbbbb', behind: 1, ahead: 0, commits: [{ sha: 'bbbbbbb', subject: 'fix' }], dirty: false, busy: false, restartable: true }),
    apply: async (o: { force?: boolean }) => { setTimeout(() => progress!({ step: 'pull' }), 10); return { from: 'aaaaaaa', to: 'bbbbbbb', force: !!o.force }; },
  };
  const srv = await startServer({ config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'mac', tunnel: () => ({ url: null, healthy: false }),
    updater: (onProgress) => { progress = onProgress; return updater as any; } });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  const c = await connect(srv.port);
  const h = await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.ok(h.machine.features.includes('update'));
  const r = await c.req('updateCheck');
  assert.equal(r.behind, 1);
  assert.equal(r.commits[0].subject, 'fix');
  const a = await c.req('updateApply', { force: true });
  assert.deepEqual([a.from, a.to, a.force], ['aaaaaaa', 'bbbbbbb', true]);
  await until(() => c.frames.some((f) => f.event?.kind === 'update_progress' && f.event.step === 'pull'));
  c.ws.terminate();
});

test('schedules end to end: save a 2-step schedule, run it now, both steps run in one tagged session', async () => {
  const { srv, config, sessions } = await boot();
  const proj = tempDir('rc-sched-proj-');
  config.recentProjects = [proj];
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const bad = await c.req('saveSchedule', { schedule: { name: 'x', cwd: '/', cli: 'fake', steps: [{ prompt: 'echo hi' }], rule: { kind: 'time', cron: '0 2 * * *' } } });
  assert.equal(bad.error.code, 'bad_request');
  const saved = await c.req('saveSchedule', { schedule: { name: 'Two steps', cwd: proj, cli: 'fake', steps: [{ prompt: 'echo one' }, { prompt: 'echo two', passSummary: true }], rule: { kind: 'time', cron: '0 2 * * *' } } });
  assert.equal(saved.ok, true, JSON.stringify(saved));
  const id = saved.schedule.id;
  const list = await c.req('listSchedules');
  assert.equal(list.schedules[0].ruleText, 'Every day at 02:00');
  assert.equal(list.maxConcurrent, 2);
  const { run } = await c.req('runScheduleNow', { scheduleId: id });
  await until(() => c.frames.some((f) => f.event?.kind === 'schedule_run' && f.event.runId === run.id && f.event.state === 'done'), 10_000);
  const done = (await c.req('listRuns', { scheduleId: id })).runs[0];
  assert.deepEqual(done.steps.map((s: any) => s.state), ['done', 'done']);
  assert.equal(done.steps[0].summary, 'one');
  const sess = sessions.get(done.sessionId)!;
  assert.deepEqual(sess.schedule, { id, name: 'Two steps', runId: run.id });
  const users = sessions.log(sess.id).since(0).filter((e) => e.event.kind === 'user').map((e) => e.event.text);
  assert.deepEqual(users, ['echo one', 'Result of the previous step:\none\n\necho two']);
  assert.ok(c.frames.some((f) => f.event?.kind === 'notice' && f.event.topic === 'schedule_run' && f.event.title === 'Two steps: Finished'));
  const h2 = await c.req('setSchedulesPaused', { paused: true });
  assert.equal(h2.ok, true);
  assert.equal((await c.req('deleteSchedule', { scheduleId: id })).ok, true);
  c.ws.terminate();
});

test('boards end to end: owner edits over the control socket; a client link comment reaches the phone', async () => {
  const home = tempHome();
  const config = { ...loadConfig(), port: 0 };
  const proj = tempDir('rc-board-proj-');
  config.recentProjects = [proj];
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const { BoardShares } = await import('../src/boardshare.ts');
  const shares = new BoardShares({ tunnel: async (port) => ({ url: `http://127.0.0.1:${port}`, stop: () => {} }), page: () => '<p>page</p>' });
  const srv = await startServer({ config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'mac', tunnel: () => ({ url: null, healthy: false }), boardShares: shares });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const outside = await c.req('boardList', { cwd: '/' });
  assert.equal(outside.error.code, 'bad_request'); // only known projects
  const { board } = await c.req('boardCreate', { cwd: proj, title: 'Checkout' });
  const ap = await c.req('boardApply', { cwd: proj, boardId: board.id, ops: [{ op: 'addFrame', frame: { id: 'f1', title: 'Cart' } }] });
  assert.equal(ap.board.version, 2);
  await until(() => c.frames.some((f) => f.event?.kind === 'board_changed' && f.event.version === 2));
  const cm = await c.req('commentAdd', { cwd: proj, boardId: board.id, frameId: 'f1', anchor: { x: 0.5, y: 0.5 }, text: 'Bigger total' });
  assert.equal(cm.comment.author.role, 'owner');
  const dec = await c.req('frameDecision', { cwd: proj, boardId: board.id, frameId: 'f1', decision: 'approved' });
  assert.equal(dec.board.frames[0].status, 'approved');
  assert.match((await c.req('boardExport', { cwd: proj, boardId: board.id })).html, /Cart/);
  assert.match((await c.req('boardPage')).html, /RcBridge/);
  assert.match((await c.req('boardExportSite', { cwd: proj, boardId: board.id })).html, /window\.RC_STATIC = /);
  assert.equal((await c.req('boardAi', { cwd: proj, boardId: board.id, action: 'nope' })).error.code, 'bad_request');
  // client link
  const link = await c.req('boardShare', { cwd: proj, boardId: board.id, role: 'commenter' });
  assert.match(link.url, /\/b\/[0-9a-f]{64}\/$/);
  const v = new WebSocket(link.url.replace('http', 'ws') + 'ws');
  await new Promise((r) => v.once('open', r));
  const vframes: any[] = [];
  v.on('message', (d) => vframes.push(JSON.parse(String(d))));
  v.send(JSON.stringify({ id: 1, type: 'hello', name: 'Ana' }));
  await until(() => vframes.some((f) => f.replyTo === 1));
  v.send(JSON.stringify({ id: 2, type: 'commentAdd', frameId: 'f1', anchor: { x: 0.1, y: 0.1 }, text: 'Love it' }));
  await until(() => c.frames.some((f) => f.event?.kind === 'board_comment' && f.event.name === 'Ana'));
  assert.ok(c.frames.some((f) => f.event?.kind === 'notice' && f.event.topic === 'board_comment' && f.event.text === 'Love it'));
  assert.ok(c.frames.some((f) => f.event?.kind === 'board_visitor' && f.event.joined === true));
  // the owner's change reaches the client
  await c.req('boardApply', { cwd: proj, boardId: board.id, ops: [{ op: 'rename', title: 'Checkout v2' }] });
  await until(() => vframes.some((f) => f.event?.kind === 'board_changed'));
  const list = await c.req('boardShares', { cwd: proj });
  assert.equal(list.shares[0].visitors[0].name, 'Ana');
  assert.equal((await c.req('boardUnshare', { shareId: link.shareId })).ok, true);
  v.terminate();
  c.ws.terminate();
});

test('webhook over HTTP: signed call starts the schedule; bad signature, big body and unknown path are refused', async () => {
  const { srv, config } = await boot();
  const proj = tempDir('rc-hook-proj-');
  config.recentProjects = [proj];
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { schedule } = await c.req('saveSchedule', { schedule: { name: 'On push', cwd: proj, cli: 'fake', steps: [{ prompt: 'echo hook' }], rule: { kind: 'webhook' } } });
  const { createHmac } = await import('node:crypto');
  const body = '{"ref":"main"}';
  const sig = `sha256=${createHmac('sha256', schedule.rule.secret).update(body).digest('hex')}`;
  const url = `http://127.0.0.1:${srv.port}/hook/${schedule.id}`;
  const bad = await fetch(url, { method: 'POST', body, headers: { 'x-rc-signature': 'sha256=00' } });
  assert.equal(bad.status, 401);
  const big = await fetch(url, { method: 'POST', body: 'x'.repeat(70 * 1024), headers: { 'x-rc-signature': sig } }).catch(() => ({ status: 413 }));
  assert.equal(big.status, 413);
  const ok = await fetch(url, { method: 'POST', body, headers: { 'x-rc-signature': sig } });
  assert.equal(ok.status, 202);
  await until(() => c.frames.some((f) => f.event?.kind === 'schedule_run' && f.event.run.trigger === 'webhook' && f.event.state === 'done'), 10_000);
  assert.equal((await fetch(`http://127.0.0.1:${srv.port}/hook/nope`, { method: 'POST', body })).status, 404);
  const recap = await c.req('recap', { since: new Date(Date.now() - 60_000).toISOString() });
  assert.ok(recap.items.some((i: any) => i.title === 'On push' && i.prompts === 1));
  c.ws.terminate();
});

test('a schedules file from a newer rc does not stop the daemon; schedule requests explain why', async () => {
  const home = tempHome();
  writeFileSync(join(home, 'schedules.json'), JSON.stringify({ schema: 99, data: {} }));
  const config = { ...loadConfig(), port: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const srv = await startServer({ config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'mac', tunnel: () => ({ url: null, healthy: false }) });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  const c = await connect(srv.port);
  const h = await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.equal(h.ok, true);
  assert.ok(!h.machine.features.includes('schedules'));
  const r = await c.req('listSchedules');
  assert.equal(r.error.code, 'unsupported');
  assert.match(r.error.message, /newer version/);
  assert.equal(JSON.parse(readFileSync(join(home, 'schedules.json'), 'utf8')).schema, 99); // untouched
  c.ws.terminate();
});

test('designs and boards can be listed across every known project at once', async () => {
  const home = tempHome();
  const config = { ...loadConfig(), port: 0 };
  const a = tempDir('rc-all-a-');
  const b = tempDir('rc-all-b-');
  config.recentProjects = [a, b];
  for (const [cwd, id] of [[a, 'home-page'], [b, 'pricing']]) {
    const dir = join(cwd, '.rc', 'artifacts', id);
    mkdirSync(join(dir, 'v1'), { recursive: true });
    writeFileSync(join(dir, 'meta.json'), JSON.stringify({ id, title: id, kind: 'screen', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z', versions: [1] }));
    writeFileSync(join(dir, 'v1', 'index.html'), '<p>x</p>');
  }
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const srv = await startServer({ config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'mac', tunnel: () => ({ url: null, healthy: false }) });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  const c = await connect(srv.port);
  const hello = await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.ok(hello.machine.features.includes('globalLists'));
  await c.req('boardCreate', { cwd: a, title: 'Checkout' });
  await c.req('boardCreate', { cwd: b, title: 'Onboarding' });

  const boards = (await c.req('boardList', { all: true })).boards;
  assert.deepEqual(boards.map((x: any) => x.title).sort(), ['Checkout', 'Onboarding']);
  assert.equal(boards.find((x: any) => x.title === 'Checkout').cwd, realpathSync(a));
  const designs = (await c.req('designList', { all: true })).artifacts;
  assert.deepEqual(designs.map((x: any) => x.id).sort(), ['home-page', 'pricing']);
  assert.equal(designs.find((x: any) => x.id === 'pricing').cwd, realpathSync(b));
  // One project still works as before
  assert.deepEqual((await c.req('designList', { cwd: a })).artifacts.map((x: any) => x.id), ['home-page']);
  c.ws.terminate();
});

test('knowledge: settings round trip, add-session refused while off, graph and job requests', async () => {
  const { srv, config, sessions } = await boot();
  const c = await connect(srv.port);
  const h = await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.ok(h.machine.features.includes('knowledge'));
  const st = await c.req('knowledgeSettings');
  assert.equal(st.ok, true);
  assert.equal(st.settings.enabled, false);
  assert.equal(st.settings.update, 'manual');
  const { session } = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'echo hi' });
  await until(() => sessions.get(session.id)?.state === 'done');
  const off = await c.req('knowledgeAddSession', { sessionId: session.id });
  assert.equal(off.ok, false);
  assert.equal(off.error.code, 'bad_request');
  assert.equal(off.error.message, 'Turn on the knowledge graph in Settings first');
  assert.equal((await c.req('knowledgeRebuild')).error.code, 'bad_request');
  assert.equal((await c.req('knowledgeSetSettings', { patch: { vault: { path: '/etc/rc' } } })).error.code, 'bad_request');
  assert.equal((await c.req('knowledgeSetSettings', { patch: { update: 'hourly' } })).error.code, 'bad_request');
  const on = await c.req('knowledgeSetSettings', { patch: { enabled: true, chats: false } });
  assert.equal(on.settings.enabled, true);
  const add = await c.req('knowledgeAddSession', { sessionId: session.id });
  assert.equal(add.ok, true, JSON.stringify(add));
  let job: any;
  for (let i = 0; i < 100 && (job = await c.req('knowledgeJob', { jobId: add.jobId })).state === 'running'; i++) await new Promise((r) => setTimeout(r, 20));
  assert.equal(job.state, 'ready', JSON.stringify(job));
  assert.equal(job.steps.length, 4);
  assert.equal(job.steps[2].label, 'Skipped ideas: chats are turned off in Settings');
  const counts = await c.req('knowledgeCommit', { jobId: add.jobId });
  assert.equal(counts.ok, true);
  assert.ok(counts.newNodes >= 1);
  const g = await c.req('knowledgeGraph', {});
  assert.ok(g.nodes.some((n: any) => n.type === 'chat' && n.sessionId === session.savedId));
  assert.ok(g.builtAt);
  assert.equal((await c.req('knowledgeGraph', { project: 'no-such-project' })).nodes.length, 0);
  assert.equal((await c.req('knowledgeJob', { jobId: 'nope' })).error.code, 'not_found');
  assert.equal((await c.req('knowledgeAddSession', { sessionId: 'nope' })).error.code, 'not_found');
  assert.equal((await c.req('knowledgeDiscard', { jobId: add.jobId })).error.code, 'conflict');
  assert.equal((await c.req('knowledgeDelete')).ok, true);
  assert.equal((await c.req('knowledgeGraph')).nodes.length, 0);
  c.ws.terminate();
  await srv.close();
});

test('notes: requests are refused while off; create project, save, graph, rename, read, delete round trip', async () => {
  const { srv, config } = await boot();
  const c = await connect(srv.port);
  const h = await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.ok(h.machine.features.includes('notes'));
  const off = 'Turn on the knowledge graph in Settings first';
  for (const [type, body] of [['notesProjects', {}], ['notesCreateProject', { name: 'X' }], ['noteRead', { noteId: 'written:X/a.md' }], ['noteSave', { project: 'X', title: 'a', body: '' }],
    ['noteRename', { noteId: 'written:X/a.md', title: 'b' }], ['noteDelete', { noteId: 'written:X/a.md' }], ['noteKeep', { nodeId: 'decision:x', project: 'X' }], ['noteDraft', { project: 'X', title: 'a', body: '', prompt: 'p' }]] as const) {
    const r = await c.req(type, body);
    assert.equal(r.error.code, 'bad_request', type);
    assert.equal(r.error.message, off, type);
  }
  await c.req('knowledgeSetSettings', { patch: { enabled: true } });
  assert.deepEqual((await c.req('notesCreateProject', { name: 'Diary' })).name, 'Diary');
  assert.equal((await c.req('notesCreateProject', { name: 'diary' })).error.code, 'bad_request');
  const projects = (await c.req('notesProjects')).projects;
  assert.deepEqual(projects.find((p: any) => p.name === 'Diary'), { name: 'Diary', personal: true, notes: 0 });
  const saved = await c.req('noteSave', { project: 'Diary', title: 'Kotlin', body: 'See [[Flows]]' });
  assert.equal(saved.id, 'written:Diary/Kotlin.md');
  assert.equal(saved.conflict, false);
  assert.equal((await c.req('noteSave', { project: 'Diary', title: 'Kotlin', body: 'again' })).error.code, 'bad_request');
  const again = await c.req('noteSave', { project: 'Diary', title: 'Kotlin', body: 'See [[Flows]] twice', noteId: saved.id, baseHash: 'stale' });
  assert.equal(again.id, saved.id);
  assert.equal(again.conflict, true, 'a stale base saves anyway and reports the conflict');
  const plain = await c.req('knowledgeGraph', {});
  assert.equal(plain.nodes.length, 0, 'no note nodes unless asked for');
  const g = await c.req('knowledgeGraph', { notes: true });
  assert.ok(g.nodes.some((n: any) => n.id === saved.id && n.personal === true));
  assert.ok(g.edges.some((e: any) => e.kind === 'links'));
  const renamed = await c.req('noteRename', { noteId: saved.id, title: 'Coroutines' });
  assert.deepEqual(renamed, { ...renamed, id: 'written:Diary/Coroutines.md', relinked: 0 });
  const read = await c.req('noteRead', { noteId: renamed.id });
  assert.equal(read.title, 'Coroutines');
  assert.match(read.body, /See \[\[Flows\]\]/);
  assert.equal(read.personal, true);
  assert.equal(typeof read.mtime, 'number');
  assert.equal((await c.req('noteDelete', { noteId: renamed.id })).ok, true);
  assert.equal((await c.req('noteRead', { noteId: renamed.id })).error.code, 'bad_request');
  assert.equal((await c.req('noteKeep', { nodeId: 'topic:none', project: 'Diary' })).error.code, 'bad_request');
  c.ws.terminate();
  await srv.close();
});

test("project memory: a new session's first prompt gets the notes, the chat shows only the prompt and one memory line", async () => {
  const home = tempHome();
  const T = '2026-12-11T10:00:00.000Z';
  writeStore(join(home, 'knowledge', 'settings.json'), 1, { enabled: true, chats: true, code: true, designs: true, projectNotes: false, update: 'manual', memory: true, vault: { enabled: false, path: '~/rc-knowledge' } });
  writeStore(join(home, 'knowledge', 'graph.json'), 1, { nodes: [{ id: 'decision:abc', type: 'decision', label: 'Stop by sending count 0', summary: 'Stop by sending count 0 — LiveService always calls startForeground first.', createdAt: T, updatedAt: T }], edges: [] });
  const config = { ...loadConfig(), port: 0 };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(home, 'sessions') });
  const kHome = realpathSync(tempDir('rc-srv-home-'));
  const srv = await startServer({ config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'mac', tunnel: () => ({ url: '', healthy: false }), knowledge: { home: kHome, claudeRoot: join(kHome, 'none') } });
  cleanups.push(() => sessions.endAll(), () => srv.close());
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { session } = await c.req('newSession', { cwd: repo(), cli: 'fake', askBefore: 'risky', prompt: 'Why does LiveService crash on stop?' });
  assert.equal(session.title, 'New session', 'the title is neither the prompt nor the injected notes');
  await until(() => sessions.get(session.id)?.state === 'done');
  const evs = sessions.log(session.id).all().map((e) => e.event);
  assert.deepEqual(evs.filter((e: any) => e.kind === 'user').map((e: any) => e.text), ['Why does LiveService crash on stop?']);
  const reply = evs.filter((e: any) => e.kind === 'acp' && e.update?.sessionUpdate === 'agent_message_chunk').map((e: any) => e.update.content.text).join('');
  assert.match(reply, /^What rc remembers about this project [^\n]*\n- Decision: Stop by sending count 0 — LiveService always calls startForeground first\.\n\nWhy does LiveService crash on stop\?$/);
  assert.deepEqual(evs.filter((e: any) => e.kind === 'memory'), [{ kind: 'memory', count: 1, items: [{ title: 'Stop by sending count 0 — LiveService always calls startForeground first.', from: 'decision' }] }]);
  assert.ok(evs.findIndex((e: any) => e.kind === 'memory') < evs.findIndex((e: any) => e.kind === 'user'), 'the line sits at the top of the chat');
  // later prompts get nothing extra
  await sessions.prompt(session.id, 'echo again');
  assert.equal(sessions.get(session.id)?.state, 'done');
  c.ws.terminate();
  await srv.close();
});

test('rc tools: /mcp needs the session secret; code and board tools always, note tools once the knowledge graph is on', async () => {
  const { srv, config, sessions } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const mcp = (sessions as any).mcp;
  const cwd = tempDir('rc-srv-mcp-');
  const list = async (e: any) => (await fetch(e.url, {
    method: 'POST', body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/list' }),
    headers: { 'content-type': 'application/json', accept: 'application/json, text/event-stream', authorization: e.headers[0].value },
  })).text();
  const [codeOnly] = mcp.serverFor('x', cwd, { boardTools: false });
  const codeTools = await list(codeOnly);
  assert.match(codeTools, /code_overview/, 'off and no board tools: the code map tools still');
  assert.doesNotMatch(codeTools, /design_add|note_create/);
  const [offEntry] = mcp.serverFor('x', cwd);
  const offTools = await list(offEntry);
  assert.match(offTools, /design_add/);
  assert.doesNotMatch(offTools, /note_create/);
  await c.req('knowledgeSetSettings', { patch: { enabled: true } });
  const [entry] = mcp.serverFor('x', cwd);
  assert.equal(entry.url, `http://127.0.0.1:${srv.port}/mcp`);
  const post = (auth?: string) => fetch(entry.url, {
    method: 'POST', body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/list' }),
    headers: { 'content-type': 'application/json', accept: 'application/json, text/event-stream', ...(auth ? { authorization: auth } : {}) },
  });
  assert.equal((await post()).status, 401);
  assert.equal((await post('Bearer ' + 'a'.repeat(64))).status, 401);
  const ok = await post(entry.headers[0].value);
  assert.equal(ok.status, 200);
  const onTools = await ok.text();
  assert.match(onTools, /note_create/);
  assert.match(onTools, /board_create/);
  c.ws.terminate();
  await srv.close();
});

test('code map: a session start indexes its folder; knowledgeGraph {repos} adds repo nodes and repo edges; the session is told about the map', async () => {
  const cmHome = realpathSync(tempDir('rc-srv-home-'));
  const ws = join(cmHome, 'shop');
  const mk = (name: string, files: Record<string, string>) => {
    const d = join(ws, name);
    for (const [rel, body] of Object.entries(files)) { mkdirSync(dirname(join(d, rel)), { recursive: true }); writeFileSync(join(d, rel), body); }
    execFileSync('git', ['init', '-q'], { cwd: d });
    return d;
  };
  const lib = mk('lib', { 'package.json': '{"name":"@shop/lib"}', 'src/index.ts': 'export const one = 1;\n' });
  const app = mk('app', { 'package.json': '{"name":"app","dependencies":{"@shop/lib":"1"}}', 'src/main.ts': "import { one } from '@shop/lib';\nexport const two = one + 1;\n" });
  const { srv, config, sessions } = await boot({ codeMap: { home: cmHome, dir: join(cmHome, '.rc-codemap') } });
  config.recentProjects = [ws];
  const c = await connect(srv.port);
  const h = await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  assert.ok(h.machine.features.includes('codeMap'));
  const mem = (sessions as any).memory;
  assert.doesNotMatch(mem({ cwd: ws, cli: 'claude', prompt: 'x', tools: true }).text, /code map/, 'not indexed yet: nothing said');
  await until(() => existsSync(join(cmHome, '.rc-codemap', 'workspaces.json')) && readdirSync(join(cmHome, '.rc-codemap')).length === 3, 10_000);
  await new Promise((r) => setTimeout(r, 200));
  assert.match(mem({ cwd: ws, cli: 'claude', prompt: 'x', tools: true }).text, /This project has an rc code map \(2 repos\)/);
  assert.doesNotMatch(mem({ cwd: ws, cli: 'kiro', prompt: 'x', tools: false }).text, /code map/, 'no tools, no pointer to them');
  await c.req('knowledgeSetSettings', { patch: { enabled: true } });
  assert.equal((await c.req('knowledgeGraph', {})).nodes.length, 0, 'older apps never get repo nodes');
  const g = await c.req('knowledgeGraph', { repos: true });
  assert.deepEqual(g.nodes.map((n: any) => [n.type, n.label, n.project]).sort(), [['repo', 'app', 'shop'], ['repo', 'lib', 'shop']]);
  assert.deepEqual(g.edges, [{ from: `repo:${app}`, to: `repo:${lib}`, kind: 'depends' }]);
  assert.equal((await c.req('knowledgeGraph', { repos: true, project: 'other' })).nodes.length, 0);
  c.ws.terminate();
  await srv.close();
});

test('note tools: wrong /mcp secrets from one IP lock it out like the other routes, even with the right secret', async () => {
  const { srv, config, sessions } = await boot();
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  await c.req('knowledgeSetSettings', { patch: { enabled: true } });
  const [entry] = (sessions as any).mcp.serverFor('x', tempDir('rc-srv-mcp-'));
  const post = (auth: string, ip: string) => fetch(entry.url, {
    method: 'POST', body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/list' }),
    headers: { 'content-type': 'application/json', accept: 'application/json, text/event-stream', authorization: auth, 'CF-Connecting-IP': ip },
  });
  for (let i = 0; i < 5; i++) assert.equal((await post('Bearer ' + 'b'.repeat(64), '203.0.113.7')).status, 401);
  assert.equal((await post(entry.headers[0].value, '203.0.113.7')).status, 429);
  assert.equal((await post(entry.headers[0].value, '198.51.100.5')).status, 200);
  c.ws.terminate();
  await srv.close();
});

test('boards stay listed and openable after their folder drops out of recent projects', async () => {
  const { srv, config } = await boot();
  const proj = tempDir('rc-board-proj-');
  config.recentProjects = [proj];
  const c = await connect(srv.port);
  await c.req('hello', { token: config.token, protocol: 2, lastSeq: {} });
  const { board } = await c.req('boardCreate', { cwd: proj, title: 'Kept' });
  config.recentProjects = [];
  const boards = (await c.req('boardList', { all: true })).boards;
  assert.deepEqual(boards.map((x: any) => x.title), ['Kept']);
  assert.equal(boards[0].cwd, realpathSync(proj));
  const got = await c.req('boardGet', { cwd: proj, boardId: board.id });
  assert.equal(got.ok, true);
  assert.equal(got.board.title, 'Kept');
  // only board requests gain the folder: terminals still need a known project
  const term = await c.req('termOpen', { cwd: proj, cols: 80, rows: 24 });
  assert.equal(term.ok, false);
  c.ws.terminate();
});
