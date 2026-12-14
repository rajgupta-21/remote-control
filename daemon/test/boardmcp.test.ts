import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, readdirSync, realpathSync, writeFileSync } from 'node:fs';
import { createServer, type Server } from 'node:http';
import { join } from 'node:path';
import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import { StreamableHTTPClientTransport } from '@modelcontextprotocol/sdk/client/streamableHttp.js';
import { Knowledge } from '../src/knowledge.ts';
import { NotesMcp } from '../src/notesmcp.ts';
import { Boards } from '../src/boards.ts';
import { resolveFolder } from '../src/boardmcp.ts';
import { DESIGN_HTML_MAX } from '../src/constants/index.ts';
import { tempDir } from './helpers.ts';

const servers: Server[] = [];
const clients: Client[] = [];
after(async () => {
  for (const c of clients) await c.close().catch(() => {});
  for (const s of servers) { s.closeAllConnections(); s.close(); }
});

async function setup(o: { knowledge?: boolean; folders?: string[] } = {}) {
  const home = realpathSync(tempDir('rc-mcp-home-'));
  const k = new Knowledge({ dir: join(home, 'kdir'), home, sessionsDir: join(home, 'sessions'), live: () => [], projects: () => [], ai: null, log: () => {} });
  if (o.knowledge) k.setSettings({ enabled: true });
  const cwd = join(realpathSync(tempDir('rc-mcp-cwd-')), 'app');
  mkdirSync(cwd);
  const changed: [string, string, number | undefined][] = [];
  const added: string[] = [];
  let port = 0;
  const mcp = new NotesMcp(k, () => port, {
    folders: () => o.folders ?? [], changed: (c, b, v) => changed.push([c, b, v]), added: (c) => added.push(c), agentOf: () => 'claude',
  });
  const http = createServer((req, res) => { mcp.handle(req, res).then((ok) => { if (!ok) res.writeHead(404).end(); }, () => res.writeHead(500).end()); });
  servers.push(http);
  await new Promise<void>((r) => http.listen(0, '127.0.0.1', () => r()));
  port = (http.address() as any).port;
  return { mcp, cwd, changed, added };
}

async function connect(mcp: NotesMcp, cwd: string, key = 's1', opts: { boardTools?: boolean } = {}) {
  const [entry] = mcp.serverFor(key, cwd, opts) as any[];
  const client = new Client({ name: 'test', version: '0.0.0' });
  clients.push(client);
  await client.connect(new StreamableHTTPClientTransport(new URL(entry.url), { requestInit: { headers: { authorization: entry.headers[0].value } } }));
  return client;
}

const text = (r: any) => r.content.map((c: any) => c.text).join('\n');
const call = async (c: Client, name: string, args: object) => (await c.callTool({ name, arguments: args as any })) as any;
const idIn = (t: string, key: string) => new RegExp(`${key}: ([a-z0-9-]+)`).exec(t)![1]!;

test('board tools are offered with the knowledge graph off; note tools only when on; none for boardTools: false', async () => {
  const { mcp, cwd } = await setup();
  const c = await connect(mcp, cwd);
  assert.deepEqual((await c.listTools()).tools.map((t) => t.name).sort(), ['board_create', 'board_link', 'board_list', 'board_read', 'design_add']);
  for (const t of (await c.listTools()).tools) assert.match(t.description ?? '', /never write \.rc\/boards/);
  assert.deepEqual(mcp.serverFor('s2', cwd, { boardTools: false }), [], 'knowledge off and no board tools: no server');
  const on = await setup({ knowledge: true });
  const c2 = await connect(on.mcp, on.cwd, 's3', { boardTools: false });
  assert.ok(!(await c2.listTools()).tools.some((t) => t.name.startsWith('board') || t.name === 'design_add'));
});

test('board_create then board_list shows it with its folder; the folder is remembered and phones are told', async () => {
  const { mcp, cwd, changed, added } = await setup();
  const c = await connect(mcp, cwd);
  const r = await call(c, 'board_create', { title: 'Checkout – design' });
  assert.ok(!r.isError, text(r));
  const id = idIn(text(r), 'id');
  assert.deepEqual(added, [cwd]);
  assert.deepEqual(changed[0]!.slice(0, 2), [cwd, id]);
  const list = text(await call(c, 'board_list', {}));
  assert.match(list, new RegExp(`Checkout – design \\(id: ${id}\\) · 0 screen\\(s\\) · 0 open comment\\(s\\) · ${cwd.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}`));
});

test('design_add adds an html frame in review, placed right of the last; the design files are saved through artifacts', async () => {
  const { mcp, cwd, changed } = await setup();
  const c = await connect(mcp, cwd);
  const id = idIn(text(await call(c, 'board_create', { title: 'B' })), 'id');
  const r1 = await call(c, 'design_add', { boardId: id, title: '1 Home', html: '<h1>Home</h1>' });
  assert.ok(!r1.isError, text(r1));
  await call(c, 'design_add', { boardId: id, title: '2 List', html: '<h1>List</h1>' });
  const { board } = new Boards(cwd).get(id);
  assert.deepEqual(board.frames.map((f) => [f.title, f.x, f.y, f.status, f.device]), [['1 Home', 0, 0, 'in_review', 'phone'], ['2 List', 520, 0, 'in_review', 'phone']]);
  const src = board.frames[1]!.source as any;
  assert.equal(readFileSync(join(cwd, '.rc', 'artifacts', src.artifactId, `v${src.version}`, 'index.html'), 'utf8'), '<h1>List</h1>');
  assert.equal(JSON.parse(readFileSync(join(cwd, '.rc', 'artifacts', src.artifactId, 'meta.json'), 'utf8')).agent, 'claude');
  assert.equal(changed.at(-1)![2], board.version);
});

test('design_add with frameId saves the next version of the same design, marks its open comments sent, back in review', async () => {
  const { mcp, cwd } = await setup();
  const c = await connect(mcp, cwd);
  const id = idIn(text(await call(c, 'board_create', { title: 'B' })), 'id');
  const frameId = idIn(text(await call(c, 'design_add', { boardId: id, title: 'Home', html: '<p>v1</p>' })), 'frameId');
  const b = new Boards(cwd);
  b.decide(id, frameId, 'changes_requested', 'Raj');
  b.addComment(id, { frameId, anchor: { x: 0.5, y: 0.5 }, text: 'Make the button bigger', author: { name: 'Raj', role: 'owner' } });
  const before = text(await call(c, 'board_read', { boardId: id }));
  assert.match(before, /Open comment from Raj: Make the button bigger/);
  const r = await call(c, 'design_add', { boardId: id, frameId, title: 'Home', html: '<p>v2</p>' });
  assert.ok(!r.isError, text(r));
  const { board, comments } = b.get(id);
  const f = board.frames.find((x) => x.id === frameId)! as any;
  assert.equal(f.source.version, 2);
  assert.equal(f.status, 'in_review');
  assert.equal(board.frames.length, 1);
  assert.ok(comments[0]!.sentAt);
  assert.equal(readFileSync(join(cwd, '.rc', 'artifacts', f.source.artifactId, 'v2', 'index.html'), 'utf8'), '<p>v2</p>');
  const after = text(await call(c, 'board_read', { boardId: id }));
  assert.match(after, /1 comment\(s\) already handled/);
  assert.doesNotMatch(after, /Open comment from/);
});

test('bad frameId: unknown or not an html design → error, and no design version is left behind', async () => {
  const { mcp, cwd } = await setup();
  const c = await connect(mcp, cwd);
  const id = idIn(text(await call(c, 'board_create', { title: 'B' })), 'id');
  new Boards(cwd).apply(id, [{ op: 'addFrame', frame: { id: 'wire', title: 'Sketch', source: { kind: 'wireframe', nodes: [] } } }]);
  const unknown = await call(c, 'design_add', { boardId: id, frameId: 'nope', title: 'x', html: '<p>x</p>' });
  assert.equal(unknown.isError, true);
  assert.match(text(unknown), /no screen with frameId "nope"/);
  const wire = await call(c, 'design_add', { boardId: id, frameId: 'wire', title: 'x', html: '<p>x</p>' });
  assert.equal(wire.isError, true);
  assert.match(text(wire), /not an HTML design/);
  assert.ok(!existsSync(join(cwd, '.rc', 'artifacts')) || readdirSync(join(cwd, '.rc', 'artifacts')).length === 0);
});

test('size limit: over 2 MB of UTF-8 (multi-byte text) is refused by the tool with a clear message; empty HTML too', async () => {
  const { mcp, cwd } = await setup();
  const c = await connect(mcp, cwd);
  const id = idIn(text(await call(c, 'board_create', { title: 'B' })), 'id');
  const big = await call(c, 'design_add', { boardId: id, title: 'Big', html: 'é'.repeat(DESIGN_HTML_MAX / 2 + 1) });
  assert.equal(big.isError, true);
  assert.match(text(big), /at most 2 MB/);
  const empty = await call(c, 'design_add', { boardId: id, title: 'E', html: '  ' });
  assert.equal(empty.isError, true);
  assert.match(text(empty), /empty/);
  assert.equal(new Boards(cwd).get(id).board.frames.length, 0);
});

test('board_link adds an arrow; an unknown frame is refused', async () => {
  const { mcp, cwd } = await setup();
  const c = await connect(mcp, cwd);
  const id = idIn(text(await call(c, 'board_create', { title: 'B' })), 'id');
  const a = idIn(text(await call(c, 'design_add', { boardId: id, title: 'A', html: '<p>a</p>' })), 'frameId');
  const b = idIn(text(await call(c, 'design_add', { boardId: id, title: 'B', html: '<p>b</p>' })), 'frameId');
  assert.ok(!(await call(c, 'board_link', { boardId: id, from: a, to: b, label: 'tap Next' })).isError);
  assert.deepEqual(new Boards(cwd).get(id).board.links.map((l) => [l.from, l.to, l.label]), [[a, b, 'tap Next']]);
  assert.match(text(await call(c, 'board_read', { boardId: id })), /A → B \("tap Next"\)/);
  assert.equal((await call(c, 'board_link', { boardId: id, from: a, to: 'ghost' })).isError, true);
});

test('project name ambiguity: two folders named app → error with both paths; the full path works; writes stay home', async () => {
  const other1 = join(realpathSync(tempDir('rc-mcp-cwd-')), 'app');
  const other2 = join(realpathSync(tempDir('rc-mcp-cwd-')), 'shop');
  mkdirSync(other1); mkdirSync(other2);
  const { mcp, cwd } = await setup({ folders: [other1, other2] });
  const theirs = new Boards(other2).create('Theirs');
  const c = await connect(mcp, cwd);
  const amb = await call(c, 'board_list', { project: 'app' });
  assert.equal(amb.isError, true);
  assert.ok(text(amb).includes(cwd) && text(amb).includes(other1));
  assert.match(text(await call(c, 'board_list', { project: other2 })), /Theirs/);
  assert.match(text(await call(c, 'board_list', { project: 'shop' })), /Theirs/);
  assert.match(text(await call(c, 'board_read', { boardId: theirs.id, project: 'shop' })), /# Theirs/);
  const write = await call(c, 'design_add', { boardId: theirs.id, title: 'X', html: '<p>x</p>' });
  assert.equal(write.isError, true);
  assert.match(text(write), /can be read with board_read but not changed from here/);
  assert.throws(() => resolveFolder('/nowhere', cwd, []), /doesn't know a boards folder/);
});

test('a worktree session creates boards in the main repo folder', async () => {
  const { mcp } = await setup();
  const root = realpathSync(tempDir('rc-mcp-git-'));
  const repo = join(root, 'repo');
  mkdirSync(repo);
  const git = (cwd: string, ...args: string[]) => execFileSync('git', ['-c', 'user.email=t@t', '-c', 'user.name=t', ...args], { cwd, stdio: 'ignore' });
  git(repo, 'init', '-q');
  writeFileSync(join(repo, 'a.txt'), 'a');
  git(repo, 'add', '.');
  git(repo, 'commit', '-qm', 'init');
  git(repo, 'worktree', 'add', '-q', '../.rc-worktrees/repo-x');
  const c = await connect(mcp, join(root, '.rc-worktrees', 'repo-x'), 'wt');
  const r = text(await call(c, 'board_create', { title: 'From worktree' }));
  assert.ok(r.includes(repo), r);
  assert.deepEqual(new Boards(repo).list().map((b) => b.title), ['From worktree']);
});
