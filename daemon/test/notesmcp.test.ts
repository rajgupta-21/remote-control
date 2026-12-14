import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, readdirSync, realpathSync, symlinkSync, writeFileSync } from 'node:fs';
import { createServer, type Server } from 'node:http';
import { dirname, join } from 'node:path';
import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import { StreamableHTTPClientTransport } from '@modelcontextprotocol/sdk/client/streamableHttp.js';
import { Knowledge } from '../src/knowledge.ts';
import { MCP_MAX_BODY, NotesMcp, boardHome, sessionProject } from '../src/notesmcp.ts';
import { DESIGN_HTML_MAX } from '../src/constants/index.ts';
import { tempDir } from './helpers.ts';

const servers: Server[] = [];
const clients: Client[] = [];
after(async () => {
  for (const c of clients) await c.close().catch(() => {});
  for (const s of servers) { s.closeAllConnections(); s.close(); }
});

async function setup(enabled = true) {
  const home = realpathSync(tempDir('rc-mcp-home-'));
  const k = new Knowledge({ dir: join(home, 'kdir'), home, sessionsDir: join(home, 'sessions'), live: () => [], projects: () => [], ai: null, log: () => {} });
  if (enabled) k.setSettings({ enabled: true });
  const vault = join(home, 'rc-knowledge');
  const cwd = join(realpathSync(tempDir('rc-mcp-cwd-')), 'app');
  mkdirSync(cwd);
  let port = 0;
  const mcp = new NotesMcp(k, () => port);
  const http = createServer((req, res) => { mcp.handle(req, res).then((ok) => { if (!ok) res.writeHead(404).end(); }, () => res.writeHead(500).end()); });
  servers.push(http);
  await new Promise<void>((r) => http.listen(0, '127.0.0.1', () => r()));
  port = (http.address() as any).port;
  return { k, vault, cwd, mcp, port };
}

async function connect(mcp: NotesMcp, key: string, cwd: string) {
  const [entry] = mcp.serverFor(key, cwd) as any[];
  const client = new Client({ name: 'test', version: '0.0.0' });
  clients.push(client);
  await client.connect(new StreamableHTTPClientTransport(new URL(entry.url), { requestInit: { headers: { authorization: entry.headers[0].value } } }));
  return client;
}

const text = (r: any) => r.content.map((c: any) => c.text).join('\n');
const put = (vault: string, rel: string, body: string) => { mkdirSync(join(vault, rel, '..'), { recursive: true }); writeFileSync(join(vault, rel), body); };

test('serverFor: no server while there would be no tools (knowledge off, no board tools); otherwise one http entry with a fresh bearer secret', async () => {
  const off = await setup(false);
  assert.deepEqual(off.mcp.serverFor('s1', off.cwd), []);
  off.k.setSettings({ enabled: true });
  const [old] = off.mcp.serverFor('s1', off.cwd) as any[];
  off.k.setSettings({ enabled: false });
  assert.deepEqual(off.mcp.serverFor('s1', off.cwd), []);
  off.k.setSettings({ enabled: true });
  const r = await fetch(old.url, { method: 'POST', headers: { 'content-type': 'application/json', accept: 'application/json, text/event-stream', authorization: old.headers[0].value }, body: '{}' });
  assert.equal(r.status, 401, 'a revive while off drops the earlier secret');
  const { mcp, cwd, port } = await setup();
  const [a] = mcp.serverFor('s1', cwd) as any[];
  assert.equal(a.type, 'http');
  assert.equal(a.name, 'rc-notes');
  assert.equal(a.url, `http://127.0.0.1:${port}/mcp`);
  assert.equal(a.headers.length, 1);
  assert.equal(a.headers[0].name, 'authorization');
  assert.match(a.headers[0].value, /^Bearer [0-9a-f]{64}$/);
  const [b] = mcp.serverFor('s2', cwd) as any[];
  assert.notEqual(a.headers[0].value, b.headers[0].value);
});

test('listTools returns exactly the five note tools, with the guidance in their descriptions', async () => {
  const { mcp, cwd } = await setup();
  const c = await connect(mcp, 's1', cwd);
  const { tools } = await c.listTools();
  assert.deepEqual(tools.map((t) => t.name).sort(), ['note_append', 'note_create', 'note_read', 'note_update', 'notes_search']);
  for (const t of tools) assert.match(t.description ?? '', /use when the user asks to note\/remember something, or when you learn something worth keeping for future sessions/i);
});

test('wrong, missing or forgotten bearer → HTTP 401; other paths are not handled', async () => {
  const { mcp, cwd, port } = await setup();
  const url = `http://127.0.0.1:${port}/mcp`;
  const body = JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/list' });
  const headers = { 'content-type': 'application/json', accept: 'application/json, text/event-stream' };
  const [entry] = mcp.serverFor('s1', cwd) as any[];
  const good = entry.headers[0].value as string;
  const bad = good.slice(0, -1) + (good.endsWith('0') ? '1' : '0');
  assert.equal((await fetch(url, { method: 'POST', headers: { ...headers, authorization: bad }, body })).status, 401);
  assert.equal((await fetch(url, { method: 'POST', headers, body })).status, 401);
  assert.equal((await fetch(url, { method: 'POST', headers: { ...headers, authorization: good.slice(7) }, body })).status, 401);
  assert.notEqual((await fetch(url, { method: 'POST', headers: { ...headers, authorization: good }, body })).status, 401);
  mcp.forget('s1');
  assert.equal((await fetch(url, { method: 'POST', headers: { ...headers, authorization: good }, body })).status, 401);
  assert.equal((await fetch(`http://127.0.0.1:${port}/other`, { method: 'POST', headers, body })).status, 404);
});

test('a new serverFor for the same session replaces its old secret', async () => {
  const { mcp, cwd, port } = await setup();
  const [a] = mcp.serverFor('s1', cwd) as any[];
  mcp.serverFor('s1', cwd);
  const r = await fetch(`http://127.0.0.1:${port}/mcp`, { method: 'POST', headers: { 'content-type': 'application/json', accept: 'application/json, text/event-stream', authorization: a.headers[0].value }, body: '{}' });
  assert.equal(r.status, 401);
});

test('note_create writes in the session project; refused for a personal project and for other projects', async () => {
  const { k, vault, mcp, cwd } = await setup();
  k.notes.createProject('My learning');
  const c = await connect(mcp, 's1', cwd);
  const ok: any = await c.callTool({ name: 'note_create', arguments: { title: 'Build steps', body: 'Run the gradle build twice.' } });
  assert.ok(!ok.isError, text(ok));
  assert.match(readFileSync(join(vault, 'app', 'Build steps.md'), 'utf8'), /Run the gradle build twice\./);
  const same: any = await c.callTool({ name: 'note_create', arguments: { title: 'Other', body: 'x', project: 'app' } });
  assert.ok(!same.isError, text(same));

  const personal: any = await c.callTool({ name: 'note_create', arguments: { title: 'Hack', body: 'x', project: 'My learning' } });
  assert.equal(personal.isError, true);
  assert.equal(text(personal), `"My learning" is the user's personal notes project; you can read it but not change it.`);
  assert.deepEqual(readdirSync(join(vault, 'My learning')), ['.rcproject.json']);

  const other: any = await c.callTool({ name: 'note_create', arguments: { title: 'Hack', body: 'x', project: 'elsewhere' } });
  assert.equal(other.isError, true);
  assert.equal(text(other), 'You can only write notes in "app" from this session.');
  assert.ok(!existsSync(join(vault, 'elsewhere')));

  const dup: any = await c.callTool({ name: 'note_create', arguments: { title: 'build STEPS', body: 'again' } });
  assert.equal(dup.isError, true);
});

test('a session whose own project is personal cannot write either', async () => {
  const { k, mcp, cwd } = await setup();
  k.notes.createProject('app');
  const c = await connect(mcp, 's1', cwd);
  const r: any = await c.callTool({ name: 'note_append', arguments: { title: 'x', text: 'y' } });
  assert.equal(r.isError, true);
  assert.equal(text(r), `"app" is the user's personal notes project; you can read it but not change it.`);
});

test('note_read reads any project (personal too) with links and backlinks; notes_search finds by body word', async () => {
  const { k, vault, mcp, cwd } = await setup();
  k.notes.createProject('My learning');
  put(vault, 'My learning/Coroutines.md', 'Coroutines run on [[Dispatchers]]. Remember structured concurrency.');
  put(vault, 'My learning/Dispatchers.md', 'Main and IO.');
  put(vault, 'app/Setup.md', 'See [[Coroutines]].');
  const c = await connect(mcp, 's1', cwd);
  const r: any = await c.callTool({ name: 'note_read', arguments: { title: 'coroutines' } });
  assert.ok(!r.isError, text(r));
  const t = text(r);
  assert.match(t, /Coroutines run on \[\[Dispatchers\]\]\. Remember structured concurrency\./);
  assert.match(t, /My learning/);
  assert.match(t, /Links:.*Dispatchers/);
  assert.match(t, /Backlinks:.*Setup \(app\)/);

  const missing: any = await c.callTool({ name: 'note_read', arguments: { title: 'Nope' } });
  assert.equal(missing.isError, true);

  const s: any = await c.callTool({ name: 'notes_search', arguments: { query: 'structured concurrency' } });
  assert.ok(!s.isError, text(s));
  assert.match(text(s), /Coroutines \(My learning\)/);
  const none: any = await c.callTool({ name: 'notes_search', arguments: { query: 'zebra' } });
  assert.match(text(none), /No notes match/);
});

test('note_read prefers the given project, then the session project, then any', async () => {
  const { vault, mcp, cwd } = await setup();
  put(vault, 'app/Setup.md', 'app setup');
  put(vault, 'other/Setup.md', 'other setup');
  put(vault, 'other/Only.md', 'only here');
  const c = await connect(mcp, 's1', cwd);
  assert.match(text(await c.callTool({ name: 'note_read', arguments: { title: 'Setup' } })), /app setup/);
  assert.match(text(await c.callTool({ name: 'note_read', arguments: { title: 'Setup', project: 'other' } })), /other setup/);
  assert.match(text(await c.callTool({ name: 'note_read', arguments: { title: 'only' } })), /only here/);
});

test('note_update replaces the body (keeps front matter) and passes the hash of its own read', async () => {
  const { k, vault, mcp, cwd } = await setup();
  const fm = '---\ncreated: 2026-01-01T00:00:00.000Z\ntags: [a]\n---\n';
  put(vault, 'app/Plan.md', `${fm}Old body.`);
  put(vault, 'other/Plan.md', 'not mine');
  const before = readFileSync(join(vault, 'app', 'Plan.md'), 'utf8');
  const seen: any[] = [];
  const orig = k.notes.save;
  (k.notes as any).save = (o: any, by: any) => { seen.push({ o, by }); return orig(o, by); };
  const c = await connect(mcp, 's1', cwd);
  const r: any = await c.callTool({ name: 'note_update', arguments: { title: 'plan', body: 'New body.' } });
  assert.ok(!r.isError, text(r));
  const after = readFileSync(join(vault, 'app', 'Plan.md'), 'utf8');
  assert.match(after, /^---\ncreated: 2026-01-01T00:00:00\.000Z\ntags: \[a\]\nupdated: .+\n---\nNew body\.$/);
  assert.equal(seen.length, 1);
  assert.equal(seen[0].by, 'ai');
  assert.equal(seen[0].o.id, 'written:app/Plan.md');
  assert.equal(seen[0].o.baseHash, createHash('sha256').update(before).digest('hex'));
  assert.equal(readFileSync(join(vault, 'other', 'Plan.md'), 'utf8'), 'not mine');

  const missing: any = await c.callTool({ name: 'note_update', arguments: { title: 'Nope', body: 'x' } });
  assert.equal(missing.isError, true);
  const other: any = await c.callTool({ name: 'note_update', arguments: { title: 'Plan', body: 'x', project: 'other' } });
  assert.equal(text(other), 'You can only write notes in "app" from this session.');
});

test('note_append adds to the end with its own hash, and creates the note when missing', async () => {
  const { k, vault, mcp, cwd } = await setup();
  put(vault, 'app/Log.md', 'First line.\n');
  const before = readFileSync(join(vault, 'app', 'Log.md'), 'utf8');
  const seen: any[] = [];
  const orig = k.notes.save;
  (k.notes as any).save = (o: any, by: any) => { seen.push({ o, by }); return orig(o, by); };
  const c = await connect(mcp, 's1', cwd);
  const r: any = await c.callTool({ name: 'note_append', arguments: { title: 'log', text: 'Second line.' } });
  assert.ok(!r.isError, text(r));
  assert.equal(readFileSync(join(vault, 'app', 'Log.md'), 'utf8'), 'First line.\n\nSecond line.\n');
  assert.equal(seen[0].o.baseHash, createHash('sha256').update(before).digest('hex'));
  assert.equal(seen[0].by, 'ai');

  const made: any = await c.callTool({ name: 'note_append', arguments: { title: 'Fresh', text: 'Hello.' } });
  assert.ok(!made.isError, text(made));
  assert.match(readFileSync(join(vault, 'app', 'Fresh.md'), 'utf8'), /Hello\.\n?$/);

  for (const blank of ['', '  \n\t ']) {
    const r2: any = await c.callTool({ name: 'note_append', arguments: { title: 'Empty', text: blank } });
    assert.equal(r2.isError, true);
    assert.equal(text(r2), 'Nothing to append.');
  }
  assert.ok(!existsSync(join(vault, 'app', 'Empty.md')));
  const same: any = await c.callTool({ name: 'note_append', arguments: { title: 'log', text: ' ' } });
  assert.equal(same.isError, true);
  assert.equal(readFileSync(join(vault, 'app', 'Log.md'), 'utf8'), 'First line.\n\nSecond line.\n');
});

test('a request body over the size limit is refused and writes nothing', async () => {
  const { vault, mcp, cwd } = await setup();
  const c = await connect(mcp, 's1', cwd);
  await assert.rejects(c.callTool({ name: 'note_create', arguments: { title: 'Huge', body: 'x'.repeat(MCP_MAX_BODY) } }), /413|too large/i);
  assert.ok(!existsSync(join(vault, 'app', 'Huge.md')));
  const fits: any = await c.callTool({ name: 'note_create', arguments: { title: 'Big', body: 'y'.repeat(200 * 1024) } });
  assert.ok(!fits.isError, text(fits));
});

test('note tools are gone once the knowledge graph is turned off', async () => {
  const { k, mcp, cwd } = await setup();
  const c = await connect(mcp, 's1', cwd);
  k.setSettings({ enabled: false });
  const r: any = await c.callTool({ name: 'notes_search', arguments: { query: 'x' } }).catch((e) => ({ isError: true, content: [{ text: String(e) }] }));
  assert.equal(r.isError, true);
  assert.match(text(r), /not found|notes_search/i);
});

test('sessionProject: basename, except rc worktrees map back to the main repo', () => {
  const root = realpathSync(tempDir('rc-mcp-git-'));
  const repo = join(root, 'repo');
  mkdirSync(repo);
  const git = (cwd: string, ...args: string[]) => execFileSync('git', ['-c', 'user.email=t@t', '-c', 'user.name=t', ...args], { cwd, stdio: 'ignore' });
  git(repo, 'init', '-q');
  writeFileSync(join(repo, 'a.txt'), 'a');
  git(repo, 'add', '.');
  git(repo, 'commit', '-qm', 'init');
  git(repo, 'worktree', 'add', '-q', '../.rc-worktrees/repo-x');
  assert.equal(sessionProject(repo), 'repo');
  assert.equal(sessionProject(join(root, '.rc-worktrees', 'repo-x')), 'repo');
  const plain = join(root, '.rc-worktrees', 'not-git');
  mkdirSync(plain);
  assert.equal(sessionProject(plain), 'not-git');
  assert.equal(boardHome(join(root, '.rc-worktrees', 'repo-x')), repo, 'boards of a worktree session live in the main repo');
  assert.equal(boardHome(repo), repo);
  assert.equal(boardHome(plain), plain);
});

test('MCP_MAX_BODY fits a 2 MB design even after JSON escaping', () => {
  assert.ok(MCP_MAX_BODY >= 2 * DESIGN_HTML_MAX);
});

test('personalDirs: real paths of personal folders only; empty while off or without a vault', async () => {
  const t = await setup(false);
  assert.deepEqual(t.k.personalDirs(), []);
  t.k.setSettings({ enabled: true });
  assert.deepEqual(t.k.personalDirs(), []);
  put(t.vault, 'Me/.rcproject.json', '{"personal": true}');
  put(t.vault, 'app/.rcproject.json', '{"personal": false}');
  put(t.vault, 'Plain/a.md', 'x');
  assert.deepEqual(t.k.personalDirs(), [join(realpathSync(t.vault), 'Me')]);
  t.k.setSettings({ enabled: false });
  assert.deepEqual(t.k.personalDirs(), []);
});

test('personalDirs: a vault behind a symlink gives both the configured and the real path', async () => {
  const t = await setup(false);
  const home = dirname(t.vault);
  const realVault = join(home, 'real-vault');
  put(realVault, 'Me/.rcproject.json', '{"personal": true}');
  symlinkSync(realVault, t.vault);
  t.k.setSettings({ enabled: true });
  assert.deepEqual(t.k.personalDirs().sort(), [join(t.vault, 'Me'), join(realVault, 'Me')].sort());
});
