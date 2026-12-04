import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { AcpAgent } from '../src/acp.ts';

const FAKE = join(import.meta.dirname, 'fake-agent.ts');
const start = () => AcpAgent.start(spawn(process.execPath, [FAKE], { stdio: ['pipe', 'pipe', 'inherit'] }));
const cwd = () => mkdtempSync(join(tmpdir(), 'rc-acp-'));

test('initialize reports capabilities', async () => {
  const a = await start();
  assert.equal(a.caps.loadSession, false);
  a.kill();
});

test('echo streams a message chunk then ends the turn', async () => {
  const a = await start();
  const id = await a.newSession(cwd());
  const updates: any[] = [];
  a.on('update', (sid, u) => sid === id && updates.push(u));
  const r = await a.prompt(id, 'echo hi');
  assert.equal(r.stopReason, 'end_turn');
  assert.equal(updates[0].sessionUpdate, 'agent_message_chunk');
  assert.equal(updates[0].content.text, 'hi');
  a.kill();
});

test('edit emits tool_call then tool_call_update in order and writes the file', async () => {
  const a = await start();
  const dir = cwd();
  const id = await a.newSession(dir);
  const kinds: string[] = [];
  a.on('update', (_s, u) => kinds.push(u.sessionUpdate));
  await a.prompt(id, 'edit f.txt');
  assert.deepEqual(kinds, ['tool_call', 'tool_call_update']);
  assert.ok(existsSync(join(dir, 'f.txt')));
  a.kill();
});

test('permission respond(optionId) is delivered to the agent', async () => {
  const a = await start();
  const id = await a.newSession(cwd());
  a.on('permission', (req, respond) => {
    assert.equal(req.sessionId, id);
    assert.equal(req.toolCall.kind, 'execute');
    respond('allow');
  });
  const texts: string[] = [];
  a.on('update', (_s, u) => u.sessionUpdate === 'agent_message_chunk' && texts.push(u.content.text));
  await a.prompt(id, 'run ls');
  assert.deepEqual(texts, ['chose:allow']);
  a.kill();
});

test('permission respond(null) cancels', async () => {
  const a = await start();
  const id = await a.newSession(cwd());
  a.on('permission', (_req, respond) => respond(null));
  const texts: string[] = [];
  a.on('update', (_s, u) => u.sessionUpdate === 'agent_message_chunk' && texts.push(u.content.text));
  await a.prompt(id, 'run ls');
  assert.deepEqual(texts, ['chose:cancelled']);
  a.kill();
});

test('cancel ends a slow turn with cancelled', async () => {
  const a = await start();
  const id = await a.newSession(cwd());
  const p = a.prompt(id, 'slow');
  setTimeout(() => a.cancel(id), 50);
  assert.equal((await p).stopReason, 'cancelled');
  a.kill();
});

test('crash emits exit(1) and rejects the pending prompt', async () => {
  const a = await start();
  const id = await a.newSession(cwd());
  const exited = new Promise<number | null>((r) => a.on('exit', r));
  await assert.rejects(a.prompt(id, 'crash'));
  assert.equal(await exited, 1);
});

test('setModel throws Unsupported when the agent advertises no model option', async () => {
  const a = await start();
  const id = await a.newSession(cwd());
  await assert.rejects(a.setModel(id, 'x'), { name: 'Unsupported' });
  a.kill();
});

test('a CLI that floods stderr does not freeze the turn', async () => {
  const a = await AcpAgent.start(spawn(process.execPath, [FAKE], { stdio: ['pipe', 'pipe', 'pipe'] }));
  const id = await a.newSession(cwd());
  const r = await Promise.race([a.prompt(id, 'noisy'), new Promise<any>((res) => setTimeout(() => res({ stopReason: 'HUNG' }), 3000))]);
  assert.equal(r.stopReason, 'end_turn');
  assert.ok(a.stderrTail().length > 0 && a.stderrTail().length <= 4096);
  a.kill();
});
