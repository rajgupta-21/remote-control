import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, readFileSync, statSync, utimesSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import type { KGraph, KNode } from '../src/knowledge.ts';
import { NoteScanner, filterWithNotes, isPersonal, mergeNotes, parseNote, type WrittenNote } from '../src/knowledgenotes.ts';
import { KNOWLEDGE_NOTE_BYTES } from '../src/constants/index.ts';
import { tempDir } from './helpers.ts';

const T = '2026-12-11T10:00:00.000Z';
const node = (id: string, type: KNode['type'], label: string, extra: Partial<KNode> = {}): KNode => ({ id, type, label, createdAt: T, updatedAt: T, ...extra });
const vault = () => tempDir('rc-notes-');
const put = (v: string, rel: string, text: string) => { const p = join(v, rel); mkdirSync(dirname(p), { recursive: true }); writeFileSync(p, text); return p; };
const wn = (project: string, title: string, links: string[] = [], extra: Partial<WrittenNote> = {}): WrittenNote => ({
  id: `written:${project}/${title}.md`, title, project, rel: `${project}/${title}.md`, abs: `/v/${project}/${title}.md`, body: '', mtimeMs: 1, size: 1,
  personal: false, links, summary: '', createdAt: T, updatedAt: T, frontMatter: '', ...extra,
});

test('parseNote keeps front matter, finds links and cleans the summary', () => {
  const text = '---\ntitle: x\ncreated: "2026-01-02T03:04:05.000Z"\ncustom: 1\n---\n# Head\nSee [[A]] and [[B|alias]] and **bold** [site](http://x.y).\n';
  const p = parseNote(text);
  assert.equal(p.frontMatter, '---\ntitle: x\ncreated: "2026-01-02T03:04:05.000Z"\ncustom: 1\n---\n');
  assert.equal(p.frontMatter + p.body, text);
  assert.deepEqual(p.links, ['A', 'B']);
  assert.equal(p.summary, 'Head See A and alias and bold site.');
  assert.equal(p.created, '2026-01-02T03:04:05.000Z');
  assert.equal(p.updated, undefined);
  assert.equal(parseNote('x'.repeat(500)).summary.length, 200);
  assert.equal(parseNote('no front matter [[Z#h]]').frontMatter, '');
  assert.deepEqual(parseNote('no front matter [[Z#h]]').links, ['Z']);
});

test('scan finds notes, skips rc folders and the root, and flags personal projects', () => {
  const v = vault();
  put(v, 'P/a.md', 'a');
  put(v, 'P/sub/x.md', 'x [[a]]');
  put(v, '_rc/Chats/c.md', 'no');
  put(v, '.rc-trash/P/t.md', 'no');
  put(v, '.obsidian/n.md', 'no');
  put(v, 'P/.hidden/h.md', 'no');
  put(v, 'P/readme.txt', 'no');
  put(v, 'root.md', 'no');
  put(v, 'Me/.rcproject.json', '{"personal": true}');
  put(v, 'Me/m.md', 'm');
  const notes = new NoteScanner(() => v).scan();
  assert.deepEqual(notes.map((n) => n.id), ['written:Me/m.md', 'written:P/a.md', 'written:P/sub/x.md']);
  const x = notes[2];
  assert.equal(x.project, 'P');
  assert.equal(x.title, 'x');
  assert.equal(x.abs, join(v, 'P/sub/x.md'));
  assert.deepEqual(x.links, ['a']);
  assert.deepEqual(notes.map((n) => n.personal), [true, false, false]);
  assert.equal(isPersonal(v, 'Me'), true);
  assert.equal(isPersonal(v, 'P'), false);
});

test('a file over the size limit is a note without links', () => {
  const v = vault();
  put(v, 'P/big.md', `[[A]] ${'x'.repeat(KNOWLEDGE_NOTE_BYTES)}`);
  const [n] = new NoteScanner(() => v).scan();
  assert.deepEqual(n.links, []);
  assert.equal(n.title, 'big');
});

test('the cache re-reads a file whose size changed but whose mtime did not', () => {
  const v = vault();
  const p = put(v, 'P/a.md', 'one');
  const s = new NoteScanner(() => v);
  utimesSync(p, 1_700_000_000, 1_700_000_000);
  assert.equal(s.scan()[0].body, 'one');
  const before = statSync(p);
  writeFileSync(p, 'three');
  utimesSync(p, 1_700_000_000, 1_700_000_000);
  assert.equal(statSync(p).mtimeMs, before.mtimeMs);
  assert.equal(s.scan()[0].body, 'three');
});

test('a missing or unset vault gives no notes and creates nothing', () => {
  const v = join(vault(), 'nope');
  assert.deepEqual(new NoteScanner(() => v).scan(), []);
  assert.equal(existsSync(v), false);
  assert.deepEqual(new NoteScanner(() => null).scan(), []);
});

test('mergeNotes resolves links in the same project first and makes ghosts', () => {
  const g: KGraph = { nodes: [], edges: [] };
  const m = mergeNotes(g, [wn('A', 'Start', ['Setup', 'missing', 'Other']), wn('A', 'Setup'), wn('B', 'Setup'), wn('B', 'Other')]);
  const links = m.edges.filter((e) => e.kind === 'links').map((e) => `${e.from}>${e.to}`);
  assert.deepEqual(links, ['written:A/Start.md>written:A/Setup.md', 'written:A/Start.md>ghost:A/missing', 'written:A/Start.md>written:B/Other.md']);
  const ghost = m.nodes.find((n) => n.id === 'ghost:A/missing')!;
  assert.equal(ghost.ghost, true);
  assert.equal(ghost.type, 'note');
  assert.equal(ghost.project, 'A');
  assert.equal(ghost.path, undefined);
  assert.equal(g.nodes.length, 0, 'the input graph is not changed');
});

test('a link falls back to an extracted node with that label, same project first', () => {
  const g: KGraph = { nodes: [node('code:1', 'code', 'Parser', { project: 'B' }), node('code:2', 'code', 'parser', { project: 'A' })], edges: [] };
  const m = mergeNotes(g, [wn('A', 'N', ['Parser'])]);
  assert.deepEqual(m.edges, [{ from: 'written:A/N.md', to: 'code:2', kind: 'links' }]);
});

test('a note replaces a same-titled decision in its project and keeps its edges', () => {
  const g: KGraph = {
    nodes: [node('chat:1', 'chat', 'Chat', { project: 'rc' }), node('decision:1', 'decision', 'use wal', { project: 'rc' }), node('decision:2', 'decision', 'Use WAL', { project: 'other' })],
    edges: [{ from: 'chat:1', to: 'decision:1', kind: 'decided' }],
  };
  const m = mergeNotes(g, [wn('rc', 'Use WAL')]);
  assert.equal(m.nodes.some((n) => n.id === 'decision:1'), false);
  assert.equal(m.nodes.some((n) => n.id === 'decision:2'), true, 'other project keeps its decision');
  assert.deepEqual(m.edges, [{ from: 'chat:1', to: 'written:rc/Use WAL.md', kind: 'decided' }]);
});

test('a note with a topic title keeps the topic and links to it', () => {
  const g: KGraph = { nodes: [node('topic:wal', 'topic', 'WAL')], edges: [] };
  const m = mergeNotes(g, [wn('rc', 'wal')]);
  assert.equal(m.nodes.some((n) => n.id === 'topic:wal'), true);
  assert.deepEqual(m.edges, [{ from: 'written:rc/wal.md', to: 'topic:wal', kind: 'links' }]);
});

test('filterWithNotes adds a project notes, ghosts and linked notes of other projects', () => {
  const m = mergeNotes({ nodes: [], edges: [] }, [wn('A', 'One', ['Two', 'gone']), wn('B', 'Two', ['Back']), wn('B', 'Back'), wn('B', 'Unrelated', ['nowhere']), wn('C', 'Pointer', ['One'])]);
  const f = filterWithNotes(m, 'A');
  assert.deepEqual(f.nodes.map((n) => n.id).sort(), ['ghost:A/gone', 'written:A/One.md', 'written:B/Two.md', 'written:C/Pointer.md']);
  assert.equal(f.edges.every((e) => f.nodes.some((n) => n.id === e.from) && f.nodes.some((n) => n.id === e.to)), true);
  assert.equal(filterWithNotes(m).nodes.length, m.nodes.length);
});

test('embeds of non-note files are not links, and .md, #heading and ^block are stripped', () => {
  const p = parseNote('![[diagram.png]] ![[Other.md]] [[Setup.md]] [[A#h]] [[B^blk]] [[C#h|shown]] [[A]]');
  assert.deepEqual(p.links, ['Other', 'Setup', 'A', 'B', 'C']);
  assert.equal(p.summary, 'Other Setup A B shown A');
});

test('filterWithNotes keeps an overriding note reached by another project through a decided edge', () => {
  const g: KGraph = {
    nodes: [node('chat:a', 'chat', 'Chat', { project: 'other' }), node('decision:x', 'decision', 'Use WAL', { project: 'rc' })],
    edges: [{ from: 'chat:a', to: 'decision:x', kind: 'decided' }],
  };
  const m = mergeNotes(g, [wn('rc', 'Use WAL')]);
  assert.deepEqual(filterWithNotes(m, 'other').nodes.map((n) => n.id).sort(), ['chat:a', 'written:rc/Use WAL.md']);
});

test('filterWithNotes does not pull in another project note through a shared global topic', () => {
  const g: KGraph = { nodes: [node('chat:p', 'chat', 'Chat', { project: 'P' }), node('topic:wal', 'topic', 'WAL')], edges: [{ from: 'chat:p', to: 'topic:wal', kind: 'about' }] };
  const m = mergeNotes(g, [wn('My learning', 'Journal', ['WAL'])]);
  assert.equal(m.edges.some((e) => e.from === 'written:My learning/Journal.md' && e.to === 'topic:wal'), true);
  assert.deepEqual(filterWithNotes(m, 'P').nodes.map((n) => n.id).sort(), ['chat:p', 'topic:wal']);
});

test('a kept note overrides a decision whose label is not a safe file name', () => {
  const label = 'Use A/B: what? ' + 'x'.repeat(120);
  const g: KGraph = { nodes: [node('decision:1', 'decision', label, { project: 'rc' })], edges: [] };
  const m = mergeNotes(g, [wn('rc', label.replace(/[/:?]/g, '-').slice(0, 100).trim().toUpperCase())]);
  assert.equal(m.nodes.some((n) => n.id === 'decision:1'), false);
});
