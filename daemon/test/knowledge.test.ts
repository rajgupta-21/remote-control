import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, readFileSync, readdirSync, realpathSync, symlinkSync, writeFileSync } from 'node:fs';
import { basename, join } from 'node:path';
import { tempHome, tempDir } from './helpers.ts';
import {
  DEFAULT_SETTINGS, Knowledge, applySettings, countChanges, filterGraph, ids, memoryBlock, mergeGraph, vaultDir,
  type KGraph, type KNode, type KnowledgeDeps,
} from '../src/knowledge.ts';
import { loadTs, parseTsAst, resolveImports, scanCode } from '../src/knowledgecode.ts';
import { compactTranscript, parseExtraction, transcriptFromClaude, transcriptFromEvents, type Transcript } from '../src/knowledgechat.ts';
import { writeVault } from '../src/knowledgevault.ts';
import { KNOWLEDGE_MEMORY_MAX, KNOWLEDGE_TRANSCRIPT_MAX, KNOWLEDGE_VAULT_MANIFEST } from '../src/constants/index.ts';
import { BadRequest } from '../src/errors.ts';

const T = '2026-12-11T10:00:00.000Z';
const node = (id: string, type: KNode['type'], label: string, extra: Partial<KNode> = {}): KNode => ({ id, type, label, createdAt: T, updatedAt: T, ...extra });

// ---- settings ----

test('settings: defaults, validation, and the vault must stay inside home', () => {
  const home = realpathSync(tempDir('rc-kh-'));
  assert.deepEqual(DEFAULT_SETTINGS, { enabled: false, chats: true, code: true, designs: true, projectNotes: false, update: 'manual', memory: false, vault: { enabled: false, path: '~/rc-knowledge' } });
  const s = applySettings(DEFAULT_SETTINGS, { enabled: true, update: 'daily', vault: { enabled: true, path: '~/notes/rc' }, unknown: 1 }, home);
  assert.equal(s.enabled, true);
  assert.equal(s.update, 'daily');
  assert.deepEqual(s.vault, { enabled: true, path: '~/notes/rc' });
  assert.equal(s.chats, true, 'untouched fields keep their value');
  assert.equal(vaultDir('~/notes/rc', home), join(home, 'notes', 'rc'));
  assert.throws(() => applySettings(DEFAULT_SETTINGS, { update: 'hourly' }, home), BadRequest);
  assert.throws(() => applySettings(DEFAULT_SETTINGS, { memory: 'yes' }, home), BadRequest);
  assert.throws(() => applySettings(DEFAULT_SETTINGS, null, home), BadRequest);
  for (const bad of ['/etc/rc', '~/../elsewhere', 'relative/dir', '~', home, `${home}/../x`, '~other/x', '']) {
    assert.throws(() => applySettings(DEFAULT_SETTINGS, { vault: { path: bad } }, home), BadRequest, bad);
  }
  // a symlink inside home that points outside is refused too
  const outside = tempDir('rc-out-');
  symlinkSync(outside, join(home, 'link'));
  assert.throws(() => applySettings(DEFAULT_SETTINGS, { vault: { path: '~/link/vault' } }, home), BadRequest);
  assert.equal(vaultDir(join(home, 'v'), home), join(home, 'v'));
});

test('settings persist; knowledgeAddSession is refused while the graph is off', async () => {
  const k = fixture().make();
  assert.equal(k.settings().enabled, false);
  await assert.rejects(k.addSession('rc-1'), (e: Error) => e instanceof BadRequest && /Turn on the knowledge graph/.test(e.message));
  assert.throws(() => k.rebuild(), BadRequest);
  k.setSettings({ enabled: true, memory: true });
  assert.equal(fixture.last!.make().settings().memory, true, 'a new instance reads the saved settings');
});

// ---- ids, merge, filter ----

test('ids are deterministic; merging the same notes twice adds nothing', () => {
  assert.equal(ids.topic('Live Service'), ids.topic('live  service!'));
  assert.equal(ids.decision('Stop by sending count 0.'), ids.decision('stop by sending COUNT 0'));
  assert.notEqual(ids.decision('a b c'), ids.decision('a b d'));
  assert.equal(ids.chat('abc'), 'chat:abc');
  assert.equal(ids.design('/p', 'x'), 'design:/p#x');
  assert.equal(ids.board('/p', 'b'), 'board:/p#b');
  const g: KGraph = { nodes: [], edges: [] };
  const p = { nodes: [node('a', 'chat', 'A'), node('b', 'topic', 'B'), node('b', 'topic', 'B')], edges: [{ from: 'a', to: 'b', kind: 'about' as const }, { from: 'b', to: 'a', kind: 'about' as const }, { from: 'a', to: 'missing', kind: 'related' as const }, { from: 'a', to: 'a', kind: 'related' as const }] };
  assert.deepEqual(countChanges(g, p), { newNodes: 2, newEdges: 1, updatedNodes: 0 });
  assert.deepEqual(mergeGraph(g, p), { newNodes: 2, newEdges: 1, updatedNodes: 0 });
  assert.equal(g.nodes.length, 2);
  assert.equal(g.edges.length, 1);
  assert.deepEqual(mergeGraph(g, p), { newNodes: 0, newEdges: 0, updatedNodes: 0 });
  // a different kind between the same pair is a separate link; a changed summary is an update
  const c = mergeGraph(g, { nodes: [node('b', 'topic', 'B', { summary: 'new' })], edges: [{ from: 'a', to: 'b', kind: 'related' }] }, '2026-12-12T00:00:00.000Z');
  assert.deepEqual(c, { newNodes: 0, newEdges: 1, updatedNodes: 1 });
  const b = g.nodes.find((n) => n.id === 'b')!;
  assert.equal(b.summary, 'new');
  assert.equal(b.createdAt, T);
  assert.equal(b.updatedAt, '2026-12-12T00:00:00.000Z');
});

test('graph filter: one project plus the topics and decisions linked to it', () => {
  const g: KGraph = {
    nodes: [node('c1', 'chat', 'x', { project: 'rc' }), node('c2', 'chat', 'y', { project: 'other' }), node('t1', 'topic', 't'), node('t2', 'topic', 'u'), node('d1', 'decision', 'd')],
    edges: [{ from: 'c1', to: 't1', kind: 'about' }, { from: 'c2', to: 't2', kind: 'about' }, { from: 'd1', to: 'c1', kind: 'decided' }],
  };
  const f = filterGraph(g, 'rc');
  assert.deepEqual(f.nodes.map((n) => n.id).sort(), ['c1', 'd1', 't1']);
  assert.equal(f.edges.length, 2);
  assert.equal(filterGraph(g).nodes.length, 5);
});

// ---- code ----

test('scanner: Kotlin, Java, Python and Go imports and top-level declarations', () => {
  const kt = scanCode('kotlin', `package dev.rc.app
import dev.rc.app.net.Client
import kotlinx.coroutines.flow.*
// fun commented() {}
val greeting = "class NotAClass { fun nope() }"
data class Note(val id: String)
object Registry { fun inner() {} }
sealed interface Shape
private fun helper(x: Int): Int { if (x > 0) { return 1 }; return 0 }
fun String.ext() = this
class Outer {
  fun method() {}
  class Nested
}
`);
  assert.equal(kt.pkg, 'dev.rc.app');
  assert.deepEqual(kt.imports, ['dev.rc.app.net.Client', 'kotlinx.coroutines.flow']);
  assert.deepEqual(kt.symbols, ['greeting', 'Note', 'Registry', 'Shape', 'helper', 'ext', 'Outer']);
  const java = scanCode('java', 'package a.b;\nimport java.util.List;\nimport static a.b.Util.go;\n/* class Hidden {} */\npublic final class Main {\n  class Inner {}\n  void run() {}\n}\nenum Color { RED }\nrecord P(int x) {}\n');
  assert.deepEqual(java.imports, ['java.util.List', 'a.b.Util.go']);
  assert.deepEqual(java.symbols, ['Main', 'Color', 'P']);
  const py = scanCode('python', 'import os, sys\nfrom .models import User\nfrom pkg.sub import thing\n"""\ndef in_docstring(): pass\n"""\nMAX_ITEMS = 5\n# def commented(): pass\nclass Repo:\n    def method(self): pass\nasync def main():\n    pass\n');
  assert.deepEqual(py.imports, ['os', 'sys', '.models', 'pkg.sub']);
  assert.deepEqual(py.symbols, ['MAX_ITEMS', 'Repo', 'main']);
  const go = scanCode('go', 'package main\n\nimport (\n\t"fmt"\n\t"example.com/app/store"\n)\nimport "os"\n\ntype Server struct{ x int }\nfunc (s *Server) Start() error { return nil }\nfunc main() {\n\tfunc() {}()\n}\n');
  assert.equal(go.pkg, 'main');
  assert.deepEqual(go.imports, ['fmt', 'example.com/app/store', 'os']);
  assert.deepEqual(go.symbols, ['Server', 'Server.Start', 'main']);
});

const TS_SRC = `import { a } from './a.ts';
import type { B } from "./b";
export * from './c.js';
import 'side-effect';
// export function commented() {}
export function go(x: number) { function inner() {} return x; }
export default class Thing {}
export const one = 1, two = 2;
interface Shape { kind: string }
type Id = string;
enum Mode { A }
const s = "export function notReal() {}";
`;

test('TypeScript: the compiler API and the fallback scanner agree on a small file', async () => {
  const ts = await loadTs();
  assert.ok(ts, 'typescript is a devDependency and loads in tests');
  const ast = parseTsAst(ts!, 'x.ts', TS_SRC);
  assert.equal(ast.parser, 'ast');
  assert.deepEqual(ast.imports, ['./a.ts', './b', './c.js', 'side-effect']);
  assert.deepEqual(ast.symbols, ['go', 'Thing', 'one', 'two', 'Shape', 'Id', 'Mode', 's']);
  const scan = scanCode('ts', TS_SRC);
  assert.equal(scan.parser, 'scanner');
  assert.deepEqual(scan.imports, ['./a.ts', './b', './c.js', 'side-effect']);
  assert.deepEqual(scan.symbols, ['go', 'Thing', 'one', 'Shape', 'Id', 'Mode', 's']);
});

test('imports resolve to files inside the project (TS relative, Kotlin by package)', () => {
  const root = tempDir('rc-kc-');
  mkdirSync(join(root, 'src'));
  writeFileSync(join(root, 'src', 'a.ts'), '');
  writeFileSync(join(root, 'src', 'b.ts'), '');
  const f = join(root, 'src', 'main.ts');
  assert.deepEqual(resolveImports(root, f, { lang: 'ts', imports: ['./a.ts', './b.js', 'node:fs', '../../outside'], symbols: [], parser: 'ast' }), [join(root, 'src', 'a.ts'), join(root, 'src', 'b.ts')]);
  const kroot = join(root, 'app', 'src', 'main', 'java', 'dev', 'rc');
  mkdirSync(join(kroot, 'net'), { recursive: true });
  writeFileSync(join(kroot, 'net', 'Client.kt'), '');
  const kf = join(kroot, 'Main.kt');
  assert.deepEqual(resolveImports(root, kf, { lang: 'kotlin', pkg: 'dev.rc', imports: ['dev.rc.net.Client', 'dev.rc.net.Client.Companion', 'kotlin.io.println'], symbols: [], parser: 'scanner' }), [join(kroot, 'net', 'Client.kt')]);
});

// ---- transcripts ----

test('transcript compaction keeps prompts and final replies, the first turn and the latest, under the cap', () => {
  const t: Transcript = { sessionId: 's', rcIds: [], title: 'Big chat', cwd: '/p/rc', updatedAt: T, touched: ['/p/rc/src/a.ts'], turns: [] };
  for (let i = 0; i < 100; i++) t.turns.push({ user: `prompt ${i} ${'u'.repeat(600)}`, reply: `reply ${i} ${'r'.repeat(5_000)}` });
  const out = compactTranscript(t);
  assert.ok(out.length <= KNOWLEDGE_TRANSCRIPT_MAX, String(out.length));
  assert.match(out, /^Chat: "Big chat" in project rc\nFiles changed: src\/a\.ts/);
  assert.match(out, /User: prompt 0 /);
  assert.match(out, /User: prompt 99 /);
  assert.match(out, /earlier turn\(s\) left out/);
  assert.ok(!out.includes('r'.repeat(2_500)), 'each reply is cut');
  const small = compactTranscript({ ...t, turns: t.turns.slice(0, 2).map((x) => ({ user: 'hi', reply: 'ok' })) });
  assert.ok(!small.includes('left out'));
});

test('transcripts from rc event logs and Claude Code files: final reply only, touched files', () => {
  const t = transcriptFromEvents('rc1', [
    { kind: 'state', summary: { title: 'Fix crash', cwd: '/p', savedId: 'sv1' } },
    { kind: 'user', text: 'fix it' },
    { kind: 'acp', update: { sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Looking…' } } },
    { kind: 'acp', update: { sessionUpdate: 'tool_call', toolCallId: 't1', kind: 'edit', locations: [{ path: '/p/a.ts' }] } },
    { kind: 'acp', update: { sessionUpdate: 'tool_call_update', toolCallId: 't1', content: [{ type: 'diff', path: 'b.ts' }] } },
    { kind: 'acp', update: { sessionUpdate: 'tool_call', toolCallId: 't2', kind: 'read', locations: [{ path: '/p/c.ts' }] } },
    { kind: 'acp', update: { sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Fixed.' } } },
  ]);
  assert.equal(t.sessionId, 'sv1');
  assert.deepEqual(t.turns, [{ user: 'fix it', reply: 'Fixed.' }]);
  assert.deepEqual(t.touched.sort(), ['/p/a.ts', '/p/b.ts']);
  const raw = [
    { type: 'user', cwd: '/q', message: { content: 'add a test' } },
    { type: 'assistant', message: { content: [{ type: 'text', text: 'Sure' }, { type: 'tool_use', name: 'Write', input: { file_path: '/q/t.test.ts' } }] } },
    { type: 'user', message: { content: [{ type: 'tool_result', content: 'ok' }] } },
    { type: 'assistant', message: { content: [{ type: 'text', text: 'Added.' }] } },
    { type: 'user', isMeta: true, message: { content: 'meta' } },
  ].map((x) => JSON.stringify(x)).join('\n');
  const c = transcriptFromClaude('sv2', raw);
  assert.equal(c.cwd, '/q');
  assert.deepEqual(c.turns, [{ user: 'add a test', reply: 'Added.' }]);
  assert.deepEqual(c.touched, ['/q/t.test.ts']);
});

test('extraction answers are checked strictly', () => {
  const e = parseExtraction('Here you go:\n{"summary":"S","topics":[{"label":"Live service","summary":"x"},{"label":""}],"decisions":[{"text":"Use count 0","topics":["Live service"]}]}');
  assert.deepEqual(e, { summary: 'S', topics: [{ label: 'Live service', summary: 'x' }], decisions: [{ text: 'Use count 0', topics: ['Live service'] }] });
  assert.throws(() => parseExtraction('no json'), /not JSON/);
  assert.throws(() => parseExtraction('{"topics": 3}'), /topics/);
});

// ---- memory ----

test('memory: relevant notes, decisions first, same project preferred, at most 2,000 characters', () => {
  const g: KGraph = {
    nodes: [
      node('chat:1', 'chat', 'Fix LiveService crash', { project: 'rc', summary: 'Crash when stopping the LiveService' }),
      node(ids.decision('d'), 'decision', 'Stop by sending count 0', { project: 'rc', summary: 'Stop by sending count 0 — LiveService always calls startForeground first.' }),
      node('topic:cooking', 'topic', 'Cooking recipes'),
    ],
    edges: [{ from: 'chat:1', to: ids.decision('d'), kind: 'decided' }],
  };
  const m = memoryBlock(g, 'Why does the LiveService crash when I stop it?', '/home/u/rc');
  const lines = m.split('\n');
  assert.equal(lines[0], "Notes from earlier work (from the user's knowledge graph; may be out of date):");
  assert.equal(lines[1], '- Decision: Stop by sending count 0 — LiveService always calls startForeground first. (chat "Fix LiveService crash")');
  assert.match(lines[2]!, /^- Chat: Fix LiveService crash/);
  assert.ok(!m.includes('Cooking'));
  assert.equal(memoryBlock(g, 'unrelated words entirely', '/x'), '');
  // many long matching notes: capped at 8 notes and 2,000 characters
  for (let i = 0; i < 40; i++) g.nodes.push(node(`decision:${i}`, 'decision', `LiveService rule ${i}`, { summary: `LiveService rule ${i} ${'x'.repeat(280)}` }));
  const big = memoryBlock(g, 'LiveService', '/home/u/rc');
  assert.ok(big.length <= KNOWLEDGE_MEMORY_MAX, String(big.length));
  assert.ok(big.split('\n').length - 1 <= 8);
});

// ---- vault ----

test('vault: Markdown with front matter and links; only files rc wrote are updated or removed', () => {
  const dir = tempDir('rc-vault-');
  mkdirSync(join(dir, 'Topics'));
  writeFileSync(join(dir, 'Topics', 'Mine.md'), 'my own note');
  writeFileSync(join(dir, 'Unrelated.md'), 'keep me');
  const g: KGraph = {
    nodes: [node('topic:mine', 'topic', 'Mine', { summary: 'From rc' }), node('chat:1', 'chat', 'A/B: chat?', { project: 'rc' })],
    edges: [{ from: 'chat:1', to: 'topic:mine', kind: 'about' }],
  };
  writeVault(dir, g);
  assert.equal(readFileSync(join(dir, 'Topics', 'Mine.md'), 'utf8'), 'my own note', "the user's file is never overwritten");
  const topic = readFileSync(join(dir, 'Topics', 'Mine (2).md'), 'utf8');
  assert.match(topic, /^---\ntype: topic\nupdated: "2026-12-11T10:00:00.000Z"\nid: "topic:mine"\n---\n/);
  assert.match(topic, /From rc/);
  assert.match(topic, /## Links\n\n- \[\[A-B- chat\]\] \(about\)/);
  const chat = readFileSync(join(dir, 'Chats', 'A-B- chat.md'), 'utf8');
  assert.match(chat, /project: "rc"/);
  assert.match(chat, /\[\[Mine \(2\)\]\]/);
  const manifest = JSON.parse(readFileSync(join(dir, KNOWLEDGE_VAULT_MANIFEST), 'utf8'));
  assert.deepEqual(manifest.files, ['Chats/A-B- chat.md', 'Topics/Mine (2).md']);
  // the note is gone from the graph: rc removes its own file only
  writeVault(dir, { nodes: [g.nodes[1]!], edges: [] });
  assert.ok(!existsSync(join(dir, 'Topics', 'Mine (2).md')));
  assert.ok(existsSync(join(dir, 'Topics', 'Mine.md')));
  assert.ok(existsSync(join(dir, 'Unrelated.md')));
});

// ---- jobs: propose, commit, discard ----

type Fx = { make: (o?: Partial<KnowledgeDeps>) => Knowledge; cwd: string; sessionsDir: string; home: string; calls: string[] };
function fixture(): Fx {
  const rcHome = tempHome();
  const home = realpathSync(tempDir('rc-khome-'));
  const cwd = realpathSync(tempDir('rc-kproj-'));
  mkdirSync(join(cwd, 'src'));
  writeFileSync(join(cwd, 'src', 'live.ts'), "import { stop } from './stop.ts';\nexport class LiveService {}\nexport function start() {}\n");
  writeFileSync(join(cwd, 'src', 'stop.ts'), 'export function stop() {}\n');
  // a design this session made
  const art = join(cwd, '.rc', 'artifacts', 'login-abc123');
  mkdirSync(join(art, 'v1'), { recursive: true });
  writeFileSync(join(art, 'meta.json'), JSON.stringify({ id: 'login-abc123', title: 'Login screen', kind: 'screen', createdAt: T, updatedAt: T, versions: [1], sessionId: 'rc-1' }));
  const sessionsDir = join(rcHome, 'sessions');
  mkdirSync(sessionsDir);
  const events = [
    { kind: 'state', state: 'starting', summary: { id: 'rc-1', title: 'Fix LiveService crash', cwd, savedId: 'saved-1', updatedAt: T } },
    { kind: 'user', text: 'The LiveService crashes when stopping' },
    { kind: 'acp', update: { sessionUpdate: 'tool_call', toolCallId: 't1', kind: 'edit', locations: [{ path: join(cwd, 'src', 'live.ts') }] } },
    { kind: 'acp', update: { sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'Fixed: stop sends count 0.' } } },
    { kind: 'turn_end', stopReason: 'end_turn' },
  ];
  writeFileSync(join(sessionsDir, 'rc-1.jsonl'), events.map((event, i) => JSON.stringify({ seq: i + 1, ts: 0, event })).join('\n') + '\n');
  const calls: string[] = [];
  const fx: Fx = {
    cwd, sessionsDir, home, calls,
    make: (o = {}) => new Knowledge({
      dir: join(rcHome, 'knowledge'), home, sessionsDir, live: () => [], projects: () => [cwd], claudeRoot: join(home, '.claude', 'projects'),
      ai: async (prompt) => { calls.push(prompt); return JSON.stringify({ summary: 'Fixed the LiveService crash on stop.', topics: [{ label: 'Live service', summary: 'The foreground service' }], decisions: [{ text: 'Stop by sending count 0 — LiveService always calls startForeground first.', topics: ['Live service'] }] }); },
      log: () => {},
      ...o,
    }),
  };
  fixture.last = fx;
  return fx;
}
fixture.last = undefined as Fx | undefined;

test('a chat becomes a proposal (chat, code, ideas, design); commit merges it; adding again changes nothing', async () => {
  const fx = fixture();
  const k = fx.make();
  k.setSettings({ enabled: true });
  const jobId = await k.addSession('rc-1');
  await k.idle();
  const j = k.job(jobId);
  assert.equal(j.state, 'ready');
  assert.deepEqual(j.steps.map((s) => [s.label, s.state]), [
    ['Read 2 messages', 'done'], ['Parsed 2 code files (AST)', 'done'], ['Found 2 ideas', 'done'], ['Linking to your 0 existing notes', 'done'],
  ]);
  const p = j.proposal!;
  const byId = new Map(p.nodes.map((n) => [n.id, n]));
  const chat = byId.get('chat:saved-1')!;
  assert.equal(chat.type, 'chat');
  assert.equal(chat.sessionId, 'saved-1');
  assert.equal(chat.summary, 'Fixed the LiveService crash on stop.');
  assert.deepEqual(byId.get(ids.code(join(fx.cwd, 'src', 'live.ts')))?.symbols, ['LiveService', 'start']);
  assert.ok(byId.has(ids.code(join(fx.cwd, 'src', 'stop.ts'))), 'direct imports are parsed too');
  assert.ok(byId.has('topic:live-service'));
  assert.ok(byId.has(ids.design(fx.cwd, 'login-abc123')));
  const has = (from: string, to: string, kind: string) => p.edges.some((e) => e.from === from && e.to === to && e.kind === kind);
  assert.ok(has('chat:saved-1', ids.code(join(fx.cwd, 'src', 'live.ts')), 'touched'));
  assert.ok(has(ids.code(join(fx.cwd, 'src', 'live.ts')), ids.code(join(fx.cwd, 'src', 'stop.ts')), 'imports'));
  assert.ok(has('chat:saved-1', ids.design(fx.cwd, 'login-abc123'), 'made'));
  assert.ok(p.edges.some((e) => e.kind === 'decided'));
  assert.equal(p.newNodes, p.nodes.length);
  assert.equal(fx.calls.length, 1);
  assert.match(fx.calls[0]!, /The LiveService crashes when stopping/);
  assert.deepEqual(k.graph().nodes, [], 'nothing is added before commit');

  const counts = k.commit(jobId);
  assert.equal(counts.newNodes, p.nodes.length);
  assert.equal(k.job(jobId).state, 'committed');
  assert.equal(k.graph().nodes.length, p.nodes.length);
  assert.ok(k.graph().builtAt);
  assert.throws(() => k.commit(jobId), /committed/);

  const again = await k.addSession('rc-1', true);
  await k.idle();
  const j2 = k.job(again);
  assert.equal(j2.state, 'committed');
  assert.equal(j2.proposal!.newNodes, 0);
  assert.equal(j2.proposal!.newEdges, 0);
  assert.equal(k.graph().nodes.length, p.nodes.length, 'no duplicates');

  // discard: the proposal is dropped and cannot be committed
  const third = await k.addSession('rc-1');
  await k.idle();
  k.discard(third);
  assert.equal(k.job(third).state, 'discarded');
  assert.throws(() => k.commit(third), /discarded/);
  await assert.rejects(k.addSession('nope'), /session not found/);
  assert.throws(() => k.job('missing'), /job not found/);

  // filtered by project and deleted
  assert.ok(k.graph(basename(fx.cwd)).nodes.length > 0);
  k.deleteGraph();
  assert.deepEqual(k.graph().nodes, []);
});

test('when Claude fails, the job still succeeds with chat and code notes', async () => {
  const fx = fixture();
  const k = fx.make({ ai: async () => { throw new Error('the agent took too long to answer'); } });
  k.setSettings({ enabled: true });
  const jobId = await k.addSession('rc-1');
  await k.idle();
  const j = k.job(jobId);
  assert.equal(j.state, 'ready');
  assert.deepEqual(j.steps[2], { label: 'Skipped ideas: the agent took too long to answer', state: 'failed' });
  const types = new Set(j.proposal!.nodes.map((n) => n.type));
  assert.ok(types.has('chat') && types.has('code'));
  assert.ok(!types.has('decision'));
  // a garbled answer counts as a failure too
  const k2 = fx.make({ ai: async () => 'sorry, no' });
  const j2 = await k2.addSession('rc-1');
  await k2.idle();
  assert.equal(k2.job(j2).steps[2]!.state, 'failed');
  assert.equal(k2.job(j2).state, 'ready');
});

test('Claude is never asked when chats are off; code off skips parsing', async () => {
  const fx = fixture();
  const k = fx.make();
  k.setSettings({ enabled: true, chats: false, code: false });
  const jobId = await k.addSession('rc-1');
  await k.idle();
  const j = k.job(jobId);
  assert.equal(fx.calls.length, 0);
  assert.deepEqual(j.steps[1]!.state, 'skipped');
  assert.deepEqual(j.steps[2], { label: 'Skipped ideas: chats are turned off in Settings', state: 'skipped' });
  assert.ok(!j.proposal!.nodes.some((n) => n.type === 'code'));
});

test('a saved Claude Code session can be added by its saved id', async () => {
  const fx = fixture();
  const dir = join(fx.home, '.claude', 'projects', '-proj');
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(dir, 'saved-9.jsonl'), [
    { type: 'user', cwd: fx.cwd, message: { content: 'Explain the stop flow' } },
    { type: 'assistant', message: { content: [{ type: 'text', text: 'It sends count 0.' }] } },
  ].map((x) => JSON.stringify(x)).join('\n'));
  const k = fx.make();
  k.setSettings({ enabled: true, chats: false });
  const jobId = await k.addSession('saved-9', true);
  await k.idle();
  assert.equal(k.job(jobId).state, 'committed');
  const chat = k.graph().nodes.find((n) => n.id === 'chat:saved-9')!;
  assert.equal(chat.label, 'Explain the stop flow');
  assert.equal(chat.cwd, fx.cwd);
});

test('rebuild adds designs, project notes and chats; memory comes from the graph only when turned on', async () => {
  const fx = fixture();
  writeFileSync(join(fx.cwd, 'README.md'), '# My app\n\nThe app keeps a LiveService running; see src/live.ts.\n');
  const k = fx.make();
  k.setSettings({ enabled: true, projectNotes: true });
  const jobId = k.rebuild();
  await k.idle();
  const j = k.job(jobId);
  assert.equal(j.state, 'committed', j.error);
  assert.ok(j.proposal!.newNodes > 0);
  const g = k.graph();
  const note = g.nodes.find((n) => n.id === ids.note(join(fx.cwd, 'README.md')))!;
  assert.equal(note.type, 'topic');
  assert.equal(note.label, 'My app');
  assert.ok(g.nodes.some((n) => n.id === ids.design(fx.cwd, 'login-abc123')));
  assert.ok(g.nodes.some((n) => n.id === 'chat:saved-1'));
  assert.ok(g.edges.some((e) => e.from === note.id && e.to === ids.code(join(fx.cwd, 'src', 'live.ts')) && e.kind === 'related'), 'the note links the code file it mentions');
  const project = basename(fx.cwd);
  const mine = k.memoryItems('LiveService stop', project);
  assert.ok(mine.some((m) => m.from === 'decision' && /count 0/.test(m.text)), "this project's decisions come by default");
  assert.ok(!k.memoryItems('LiveService stop crash', 'elsewhere').length, 'other projects only with the memory setting on');
  k.setSettings({ memory: true });
  assert.ok(k.memoryItems('LiveService stop crash', 'elsewhere').some((m) => m.from === 'decision' && /Stop by sending count 0/.test(m.text)));
  k.setSettings({ enabled: false });
  assert.deepEqual(k.memoryItems('LiveService stop crash', project), []);
});

test('after each chat: a turn that ended and stayed idle is added once (auto-commit)', async () => {
  const fx = fixture();
  const k = fx.make({ afterChatIdleMs: 20 });
  k.setSettings({ enabled: true, update: 'after_chat' });
  k.onSessionEvent('rc-1', { kind: 'turn_end' });
  k.onSessionEvent('rc-1', { kind: 'user', text: 'more' }); // a new prompt cancels the wait
  await new Promise((r) => setTimeout(r, 50));
  assert.equal(k.graph().nodes.length, 0);
  k.onSessionEvent('rc-1', { kind: 'turn_end' });
  await new Promise((r) => setTimeout(r, 50));
  await k.idle();
  assert.ok(k.graph().nodes.some((n) => n.id === 'chat:saved-1'));
  k.deleteGraph();
  k.onSessionEvent('rc-1', { kind: 'turn_end' }); // within 15 minutes: not again
  await new Promise((r) => setTimeout(r, 50));
  await k.idle();
  assert.equal(k.graph().nodes.length, 0);
  k.stop();
});

test('daily: the first check starts the clock, a day later new chats are added', async () => {
  const fx = fixture();
  let now = Date.now() - 3_600_000;
  const k = fx.make({ now: () => now });
  k.setSettings({ enabled: true, update: 'daily' });
  assert.equal(k.dailyTick(), undefined);
  now += 3_600_000;
  assert.equal(k.dailyTick(), undefined, 'not a day yet');
  now += 25 * 3_600_000; // the fixture log was written after the clock started
  const jobId = k.dailyTick();
  assert.ok(jobId);
  await k.idle();
  assert.equal(k.job(jobId!).state, 'committed');
});

// ---- written notes in the Knowledge class ----

function seedNotes(k: Knowledge, fx: { home: string; cwd: string }) {
  const vault = join(fx.home, 'rc-knowledge');
  const project = basename(fx.cwd);
  mkdirSync(join(vault, project), { recursive: true });
  mkdirSync(join(vault, 'Diary'), { recursive: true });
  writeFileSync(join(vault, 'Diary', '.rcproject.json'), '{"personal": true}');
  writeFileSync(join(vault, project, 'Stop rules.md'), 'Always stop the LiveService by sending count 0. See [[Missing page]].');
  writeFileSync(join(vault, 'Diary', 'Secret.md'), 'LiveService stop thoughts that are private');
  return { vault, project };
}

test('notes: graph(…, false) has no note nodes, graph(…, true) has them; rebuild and deleteGraph keep the files', async () => {
  const fx = fixture();
  const k = fx.make();
  k.setSettings({ enabled: true });
  const { vault, project } = seedNotes(k, fx);
  const file = join(vault, project, 'Stop rules.md');
  assert.equal(k.graph(undefined, false).nodes.filter((n) => n.type === 'note').length, 0);
  assert.equal(k.graph().nodes.filter((n) => n.type === 'note').length, 0);
  const g = k.graph(undefined, true);
  assert.ok(g.nodes.some((n) => n.id === `written:${project}/Stop rules.md`));
  assert.ok(g.nodes.some((n) => n.ghost), 'the unresolved link is a ghost');
  assert.ok(g.edges.some((e) => e.kind === 'links'));
  k.rebuild();
  await k.idle();
  k.deleteGraph();
  assert.ok(existsSync(file), 'notes are never touched by rebuild or delete');
  assert.ok(k.graph(undefined, true).nodes.some((n) => n.type === 'note'));
});

test('notes: the vault export lands in _rc and an old root manifest is cleaned up', async () => {
  const fx = fixture();
  const k = fx.make();
  const vault = join(fx.home, 'rc-knowledge');
  mkdirSync(join(vault, 'Chats'), { recursive: true });
  writeFileSync(join(vault, 'Chats', 'old.md'), 'old export');
  writeFileSync(join(vault, 'Keep.md'), 'not listed');
  writeFileSync(join(vault, KNOWLEDGE_VAULT_MANIFEST), JSON.stringify({ writtenBy: 'rc', files: ['Chats/old.md', '../escape.md'] }));
  writeFileSync(join(fx.home, 'escape.md'), 'outside the vault');
  k.setSettings({ enabled: true, vault: { enabled: true } });
  const id = await k.addSession('rc-1');
  await k.idle();
  k.commit(id);
  const chat = readdirSync(join(vault, '_rc', 'Chats'));
  assert.equal(chat.length, 1, 'export lands under _rc/Chats');
  assert.ok(!existsSync(join(vault, 'Chats')), 'the old folder is gone once empty');
  assert.ok(!existsSync(join(vault, KNOWLEDGE_VAULT_MANIFEST)), 'old manifest removed');
  assert.ok(existsSync(join(vault, 'Keep.md')));
  assert.ok(existsSync(join(fx.home, 'escape.md')), 'a tampered manifest cannot reach outside the vault');
  assert.ok(existsSync(join(vault, '_rc', KNOWLEDGE_VAULT_MANIFEST)));
  // written notes never end up in the export
  mkdirSync(join(vault, 'P'), { recursive: true });
  writeFileSync(join(vault, 'P', 'Mine.md'), 'x');
  k.setSettings({ vault: { enabled: false } });
  k.setSettings({ vault: { enabled: true } }); // a real export
  assert.ok(existsSync(join(vault, '_rc', KNOWLEDGE_VAULT_MANIFEST)));
  assert.ok(!existsSync(join(vault, '_rc', 'Notes')));
  assert.ok(!readdirSync(join(vault, '_rc')).includes('P'));
});

test('notes: start() removes an old root export even with the export off, and its files never show as notes', () => {
  const fx = fixture();
  const vault = join(fx.home, 'rc-knowledge');
  fx.make().setSettings({ enabled: true });
  mkdirSync(join(vault, 'Chats'), { recursive: true });
  writeFileSync(join(vault, 'Chats', 'old.md'), 'old export');
  writeFileSync(join(vault, KNOWLEDGE_VAULT_MANIFEST), JSON.stringify({ writtenBy: 'rc', files: ['Chats/old.md'] }));
  const k = fx.make();
  assert.ok(k.graph(undefined, true).nodes.some((n) => n.label === 'old'), 'before cleanup it would look like a note');
  k.start();
  k.stop();
  assert.ok(!existsSync(join(vault, 'Chats', 'old.md')));
  assert.ok(!existsSync(join(vault, KNOWLEDGE_VAULT_MANIFEST)));
  assert.ok(!k.graph(undefined, true).nodes.some((n) => n.label === 'old'));
  assert.deepEqual(k.searchNotes('old export'), []);
});

test("notes: memoryItems has the project's notes (best match first) and never a personal one", () => {
  const fx = fixture();
  const k = fx.make();
  k.setSettings({ enabled: true });
  const { vault, project } = seedNotes(k, fx);
  writeFileSync(join(vault, project, 'Colours.md'), 'Use the brand palette.');
  const m = k.memoryItems('stop the LiveService with count', project);
  assert.deepEqual(m.map((x) => x.title), ['Stop rules', 'Colours']);
  assert.equal(m[0]!.from, 'note');
  assert.ok(!/Secret|private/.test(JSON.stringify(m)));
  assert.ok(!JSON.stringify(k.memoryItems('LiveService stop thoughts', 'Diary')).includes('private'), 'personal projects never');
  assert.equal(memoryBlock({ nodes: [], edges: [] }, 'LiveService thoughts', '/x', [node('written:D/S.md', 'note', 'S', { summary: 'LiveService thoughts', personal: true })]), '');
});

test('notes: the AI cannot change a personal project; searchNotes reads it; keep, draft and disabled', async () => {
  const fx = fixture();
  const k = fx.make();
  assert.equal(k.notesVault(), null);
  assert.throws(() => k.notes.projects(), /Turn on the knowledge graph in Settings first/);
  k.setSettings({ enabled: true });
  const { vault, project } = seedNotes(k, fx);
  assert.equal(k.notesVault(), vault);
  assert.throws(() => k.notes.save({ project: 'Diary', title: 'New', body: 'x' }, 'ai'), /personal notes project/);
  assert.throws(() => k.notes.save({ project: 'Diary', title: 'Secret', body: 'x', id: 'written:Diary/Secret.md' }, 'ai'), /personal notes project/);
  assert.throws(() => k.notes.rename('written:Diary/Secret.md', 'Other', 'ai'), /personal notes project/);
  assert.throws(() => k.notes.delete('written:Diary/Secret.md', 'ai'), /personal notes project/);
  assert.ok(existsSync(join(vault, 'Diary', 'Secret.md')));
  assert.equal(k.notes.save({ project, title: 'By user', body: 'hello' }).id, `written:${project}/By user.md`);
  assert.deepEqual(k.searchNotes('private thoughts', undefined, 5).map((h) => h.id), ['written:Diary/Secret.md']);
  assert.equal(k.searchNotes('', undefined).length, 0);
  // keep: a decision uses its project; a topic needs one
  const id = await k.addSession('rc-1');
  await k.idle();
  k.commit(id);
  const g = k.graph();
  const dec = g.nodes.find((n) => n.type === 'decision')!;
  const top = g.nodes.find((n) => n.type === 'topic')!;
  const kept = k.notes.keep(dec.id);
  assert.equal(kept.id.startsWith(`written:${dec.project}/`), true);
  assert.throws(() => k.notes.keep(top.id), /Choose a project for this note/);
  assert.throws(() => k.notes.keep(top.id, 'Diary', 'ai'), /personal notes project/);
  const t = k.notes.keep(top.id, project);
  assert.match(k.notes.read(t.id).body, /^.*\n\n## Links\n\n- \[\[.+\]\]/s);
  // a decision with no project takes the given one (the phone asks), like a topic
  (k as any).graphNow().nodes.push(node('decision:loose', 'decision', 'Loose decision', { summary: 'no project' }));
  assert.throws(() => k.notes.keep('decision:loose'), /Choose a project for this note/);
  assert.equal(k.notes.keep('decision:loose', project).id, `written:${project}/Loose decision.md`);
  // draft
  const hits: string[] = [];
  const kd = fx.make({ ai: async (p: string) => { hits.push(p); return '  Drafted text \n'; } });
  assert.deepEqual(await kd.notes.draft({ project, title: 'Stop rules', body: 'old body', prompt: 'make it shorter' }), { body: 'Drafted text' });
  assert.match(hits[0]!, /Project: .*\n\nTitle: Stop rules[\s\S]*old body[\s\S]*make it shorter[\s\S]*Stop rules \(/);
  // front matter is kept out of the prompt and put back on the result
  const seen: string[] = [];
  const kf = fx.make({ ai: async (p: string) => { seen.push(p); return 'Brand new body'; } });
  const fm = '---\ntags: [a]\naliases: [Z]\ncreated: 2026-12-01T00:00:00.000Z\n---\n';
  assert.deepEqual(await kf.notes.draft({ project, title: 'FM', body: `${fm}old text`, prompt: 'rewrite' }), { body: `${fm}Brand new body` });
  assert.ok(!seen[0]!.includes('tags: [a]') && seen[0]!.includes('old text'));
  await assert.rejects(fx.make({ ai: null }).notes.draft({ project, title: 't', body: '', prompt: 'p' }), /Claude Code is not available on this computer/);
});

test('notes: findNote matches the title in any case, preferring the given projects in order, else any project', () => {
  const fx = fixture();
  const k = fx.make();
  assert.equal(k.findNote('Setup', ['A']), null, 'off: nothing');
  k.setSettings({ enabled: true });
  const vault = join(fx.home, 'rc-knowledge');
  for (const [p, t] of [['A', 'Setup'], ['B', 'setup'], ['B', 'Only B']]) {
    mkdirSync(join(vault, p), { recursive: true });
    writeFileSync(join(vault, p, `${t}.md`), t);
  }
  writeFileSync(join(vault, 'B', '.rcproject.json'), '{"personal": true}');
  assert.equal(k.findNote('SETUP', ['A'])?.id, 'written:A/Setup.md');
  assert.equal(k.findNote('setup', ['B', 'A'])?.id, 'written:B/setup.md');
  assert.equal(k.findNote('setup', [undefined, 'B'])?.id, 'written:B/setup.md');
  assert.deepEqual(k.findNote('only b', ['A']), { id: 'written:B/Only B.md', title: 'Only B', project: 'B', personal: true });
  assert.equal(k.findNote('missing', ['A']), null);
  assert.deepEqual(k.noteLinks('written:A/Setup.md'), { links: [], backlinks: [] });
});

test('notes: searchForAi finds written notes and extracted decisions and topics, notes first on a tie; off → []', async () => {
  const fx = fixture();
  const k = fx.make();
  assert.deepEqual(k.searchForAi('LiveService'), []);
  k.setSettings({ enabled: true });
  const { project } = seedNotes(k, fx);
  const id = await k.addSession('rc-1');
  await k.idle();
  k.commit(id);
  const hits = k.searchForAi('LiveService', project);
  assert.deepEqual(hits[0], { title: 'Stop rules', project, type: 'note', snippet: 'Always stop the LiveService by sending count 0. See Missing page.' });
  assert.ok(hits.some((h) => h.type === 'decision'));
  assert.ok(hits.some((h) => h.title === 'Secret' && h.project === 'Diary'), 'personal notes are searchable');
  assert.ok(k.searchForAi('live service').some((h) => h.type === 'topic' && h.title === 'Live service'));
  assert.ok(!k.searchForAi('live').some((h) => h.type === 'code'));
  assert.equal(k.searchForAi('LiveService', undefined, 1).length, 1);
});
