import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { tmpdir, homedir } from 'node:os';
import { join } from 'node:path';
import WebSocket from 'ws';
import { tempHome, fakeAdapter, until, tempDir } from './helpers.ts';
import { loadConfig } from '../src/config.ts';
import { SessionManager } from '../src/sessions.ts';
import { Awake } from '../src/awake.ts';
import { startServer } from '../src/server.ts';
import { TerminalManager, type PtyFactory } from '../src/terminals.ts';
import type { DockerRun, DockerStream } from '../src/containers.ts';

// The server wiring of the containers feature, with a fake docker CLI (nothing here calls real docker).
const cleanups: (() => unknown)[] = [];
after(async () => { for (const c of cleanups) await c(); });

const ID = 'abcdefabcdef0123456789';
const calls: string[][] = [];
const run: DockerRun = async (args) => {
  calls.push(args);
  const line = args.join(' ');
  if (line.startsWith('version')) return { code: 0, stdout: JSON.stringify({ Server: { Version: '27.3.1' } }), stderr: '' };
  if (line.startsWith('compose version')) return { code: 0, stdout: '2.30', stderr: '' };
  if (line.startsWith('ps -a')) return { code: 0, stdout: JSON.stringify({ ID, Names: 'pg', Image: 'postgres:17', State: 'running', Status: 'Up 1 hour', Labels: '' }), stderr: '' };
  if (line.startsWith('inspect') || line.startsWith('container inspect pg')) return { code: 0, stdout: JSON.stringify([{ Id: ID, Name: '/pg', Config: { Image: 'postgres:17', Env: [] }, State: { Status: 'running' } }]), stderr: '' };
  if (line.startsWith('compose ls')) return { code: 0, stdout: '[]', stderr: '' };
  return { code: 1, stdout: '', stderr: 'Error: No such container: x' };
};
const streams: { args: string[]; stopped: boolean; onLine: (l: string, e: boolean) => void }[] = [];
const stream: DockerStream = (args, o) => { const s = { args, stopped: false, onLine: o.onLine }; streams.push(s); return { stop: () => { s.stopped = true; } }; };
const opened: { file: string; args: string[]; cwd: string }[] = [];
const pty: PtyFactory = (file, args, o) => { opened.push({ file, args, cwd: o.cwd }); return { pid: 1, onData: () => {}, onExit: () => {}, write: () => {}, resize: () => {}, kill: () => {} }; };

async function boot() {
  tempHome();
  const project = tempDir('rc-proj-');
  const config = { ...loadConfig(), port: 0, recentProjects: [project] };
  const sessions = new SessionManager({ adapters: [fakeAdapter], dir: join(tempDir('rc-s-'), 'sessions') });
  const srv = await startServer({ config, sessions, awake: new Awake(null), adapters: [fakeAdapter], os: 'linux', tunnel: () => ({ url: null, healthy: true }), terminals: new TerminalManager({ spawnPty: pty }), docker: { run, stream, portFree: async () => true } });
  cleanups.push(() => srv.close());
  const phone = async () => {
    const ws = new WebSocket(`ws://127.0.0.1:${srv.port}/v1`);
    const frames: any[] = [];
    let id = 0;
    ws.on('message', (d) => frames.push(JSON.parse(String(d))));
    await new Promise((r) => ws.on('open', r));
    cleanups.unshift(() => ws.terminate());
    const req = async (type: string, body: object = {}) => {
      const i = ++id; ws.send(JSON.stringify({ id: i, type, ...body }));
      await until(() => frames.some((f) => f.replyTo === i));
      return frames.find((f) => f.replyTo === i);
    };
    const hello = await req('hello', { token: config.token, protocol: 2, lastSeq: {} });
    return { ws, req, frames, hello };
  };
  return { phone, project };
}

test('containers: feature listed, list, shell terminal in home, create limited to known projects', async () => {
  const { phone, project } = await boot();
  const a = await phone();
  assert.ok(a.hello.machine.features.includes('containers'));
  const l = await a.req('containerList');
  assert.equal(l.ok, true);
  assert.deepEqual([l.docker.state, l.containers[0].name, l.containers[0].kind], ['ok', 'pg', 'postgres']);
  const sh = await a.req('containerShell', { containerId: 'pg', cols: 100, rows: 30 });
  assert.equal(sh.ok, true, JSON.stringify(sh));
  assert.equal(sh.terminal.cwd, homedir());
  assert.match(sh.terminal.cmd, /^docker exec -it abcdefabcdef sh -c /);
  assert.equal((await a.req('containerShell', { containerId: 'pg;id' })).error.code, 'bad_request');
  assert.equal((await a.req('containerInspect', { containerId: 'x' })).error.code, 'not_found');
  const dry = await a.req('containerCreate', { template: 'redis', name: 'cache', hostPort: 6379, cwd: project, keepData: false, reachable: false, dryRun: true });
  assert.match(dry.command, /--label rc\.project=rc-proj-/);
  assert.equal((await a.req('containerCreate', { template: 'redis', name: 'cache', hostPort: 6379, cwd: tmpdir(), dryRun: true })).error.code, 'bad_request');
  assert.equal((await a.req('composeFiles', { cwd: tmpdir() })).error.code, 'bad_request');
  const start = await a.req('dockerStart', { cols: 80, rows: 24 });
  assert.equal(start.terminal.cmd, 'sudo systemctl start docker');
});

test('log events go only to the phone that asked, and stop when it disconnects', async () => {
  const { phone } = await boot();
  const a = await phone();
  const b = await phone();
  const r = await a.req('containerLogs', { containerId: 'pg' });
  assert.equal(r.ok, true, JSON.stringify(r));
  const s = streams.at(-1)!;
  s.onLine('2026-12-14T10:00:00Z hello', false);
  await until(() => a.frames.some((f) => f.event?.kind === 'container_logs'));
  assert.deepEqual(a.frames.find((f) => f.event?.kind === 'container_logs').event, { kind: 'container_logs', streamId: r.streamId, lines: [{ t: '2026-12-14T10:00:00Z', text: 'hello' }] });
  assert.ok(!b.frames.some((f) => f.event?.kind === 'container_logs'));
  a.ws.close();
  await until(() => s.stopped);
});
