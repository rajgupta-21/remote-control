import { test } from 'node:test';
import assert from 'node:assert/strict';
import { TerminalManager, type PtyFactory } from '../src/terminals.ts';

type Fake = { data: (s: string) => void; exit: (c: number) => void; written: string[]; killed: boolean; size: number[] };
function fakeFactory() {
  const made: Fake[] = [];
  const f: PtyFactory = (_file, _args, o) => {
    let onD: (s: string) => void = () => {}; let onE: (e: { exitCode: number }) => void = () => {};
    const fk: Fake = { data: (s) => onD(s), exit: (c) => onE({ exitCode: c }), written: [], killed: false, size: [o.cols, o.rows] };
    made.push(fk);
    return {
      pid: 1000 + made.length,
      onData: (cb) => { onD = cb; }, onExit: (cb) => { onE = cb; },
      write: (s) => { fk.written.push(s); }, resize: (c, r) => { fk.size = [c, r]; }, kill: () => { fk.killed = true; fk.exit(130); },
    };
  };
  return { f, made };
}

test('output gets increasing offsets and replays from any offset', () => {
  const { f, made } = fakeFactory();
  const m = new TerminalManager({ spawnPty: f });
  const seen: [number, string][] = [];
  m.on('data', (_id: string, off: number, d: string) => seen.push([off, d]));
  const t = m.open({ cwd: '/p', cols: 80, rows: 24 });
  made[0].data('hello '); made[0].data('world');
  assert.deepEqual(seen, [[6, 'hello '], [11, 'world']]);
  assert.deepEqual(m.replay(t.termId, 6), { offset: 11, data: 'world', dropped: false });
  assert.deepEqual(m.replay(t.termId, 11), { offset: 11, data: '', dropped: false });
});

test('the ring keeps the last 256 KB and replay says when earlier output was dropped', () => {
  const { f, made } = fakeFactory();
  const m = new TerminalManager({ spawnPty: f });
  const t = m.open({ cwd: '/p', cols: 80, rows: 24 });
  const chunk = 'x'.repeat(100 * 1024);
  made[0].data(chunk); made[0].data(chunk); made[0].data(chunk);
  const r = m.replay(t.termId, 0);
  assert.equal(r.dropped, true); assert.equal(r.data.length, 256 * 1024); assert.equal(r.offset, 300 * 1024);
});

test('input, resize, kill and exit', () => {
  const { f, made } = fakeFactory();
  const m = new TerminalManager({ spawnPty: f });
  const exits: [string, number][] = [];
  m.on('exit', (id: string, c: number) => exits.push([id, c]));
  const t = m.open({ cwd: '/p', cmd: 'npm run dev', cols: 80, rows: 24 });
  m.input(t.termId, 'q\r'); m.resize(t.termId, 100, 30);
  assert.deepEqual(made[0].written, ['q\r']); assert.deepEqual(made[0].size, [100, 30]);
  assert.equal(m.list()[0].title, 'npm run dev');
  m.kill(t.termId);
  assert.equal(made[0].killed, true);
  assert.deepEqual(exits, [[t.termId, 130]]);
  assert.equal(m.list()[0].running, false);
});

test('a long-running command keeps running with nobody watching, up to 8 terminals', () => {
  const { f } = fakeFactory();
  const m = new TerminalManager({ spawnPty: f });
  for (let i = 0; i < 8; i++) m.open({ cwd: '/p', cols: 80, rows: 24 });
  assert.throws(() => m.open({ cwd: '/p', cols: 80, rows: 24 }), (e: any) => e.name === 'ConflictError');
  assert.equal(m.list().filter((t) => t.running).length, 8);
});

test('idle terminals are killed after 24 h without output', () => {
  const { f, made } = fakeFactory();
  let now = 0;
  const m = new TerminalManager({ spawnPty: f, now: () => now });
  m.open({ cwd: '/p', cols: 80, rows: 24 });
  const t2 = m.open({ cwd: '/p', cols: 80, rows: 24 });
  now = 23 * 3600_000; made[1].data('still alive');
  now = 25 * 3600_000; m.sweep();
  assert.equal(made[0].killed, true); assert.equal(made[1].killed, false);
  assert.equal(m.list().find((t) => t.termId === t2.termId)?.running, true);
});

test('real PTY smoke test', async (t) => {
  let real: any;
  try { real = await import('@lydell/node-pty'); } catch { return t.skip('node-pty not installed'); }
  void real;
  const m = new TerminalManager();
  const info = m.open({ cwd: process.cwd(), cmd: 'echo rc-hi', cols: 80, rows: 24 });
  await new Promise<void>((res) => m.on('exit', () => res()));
  assert.match(m.replay(info.termId, 0).data, /rc-hi/);
  assert.equal(info.basic, false);
});

test('fix: only the 5 newest exited terminals are kept', () => {
  const { f, made } = fakeFactory();
  const m = new TerminalManager({ spawnPty: f });
  const ids = Array.from({ length: 7 }, () => m.open({ cwd: '/p', cols: 80, rows: 24 }).termId);
  made.forEach((x) => x.exit(0));
  assert.deepEqual(m.list().map((t) => t.termId), ids.slice(2));
});

test('fix: basic (pipe) mode stops the whole process group', async () => {
  const { pipeFactory } = await import('../src/terminals.ts');
  const { execFileSync } = await import('node:child_process');
  const m = new TerminalManager({ spawnPty: pipeFactory });
  const t = m.open({ cwd: process.cwd(), cmd: 'sleep 987; echo after', cols: 80, rows: 24 });
  await new Promise((r) => setTimeout(r, 300));
  const exited = new Promise<void>((r) => m.on('exit', () => r()));
  m.kill(t.termId);
  await exited;
  await new Promise((r) => setTimeout(r, 200));
  let left = '';
  try { left = String(execFileSync('pgrep', ['-f', 'sleep 987'])); } catch { /* none */ }
  assert.equal(left.trim(), '');
});
