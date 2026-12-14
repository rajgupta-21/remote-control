import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, readFileSync, readdirSync, symlinkSync, utimesSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import {
  assertWritable, createProject, deleteNote, listProjects, noteFile, projectDir, pruneTrash, readNote, renameNote, saveNote, trashPath,
} from '../src/knowledgenotewrite.ts';
import { BadRequest } from '../src/errors.ts';
import { tempDir } from './helpers.ts';

const NOW = new Date('2026-12-12T10:00:00.000Z');
const vault = () => tempDir('rc-write-');
const put = (v: string, rel: string, text: string) => { const p = join(v, rel); mkdirSync(dirname(p), { recursive: true }); writeFileSync(p, text); return p; };
const trashed = (v: string, project: string) => { try { return readdirSync(join(v, '.rc-trash', project)); } catch { return []; } };

test('projectDir and noteFile refuse names that could escape', () => {
  const v = vault();
  assert.equal(projectDir(v, 'Work'), join(v, 'Work'));
  for (const bad of ['../x', 'a/b', '.rc-trash', '_rc', '_rcx', '/etc', '', '.', '..', 'a\\b']) assert.throws(() => projectDir(v, bad), BadRequest, bad);
  for (const bad of ['written:../../etc/passwd.md', 'written:_rc/Chats/x.md', 'written:.rc-trash/P/x.md', 'written:P/../../x.md', 'written:P/.hidden/x.md',
    'written:P/x.txt', 'written:x.md', 'written:/etc/x.md', 'written:P//x.md', 'file:P/x.md']) {
    assert.throws(() => noteFile(v, bad), BadRequest, bad);
  }
  assert.equal(noteFile(v, 'written:P/sub/x.md'), join(v, 'P', 'sub', 'x.md'));
});

test('symlinks out of the vault are refused', () => {
  const v = vault();
  const outside = vault();
  put(outside, 'secret.md', 'secret');
  symlinkSync(outside, join(v, 'Linked'));
  mkdirSync(join(v, 'Real'));
  symlinkSync(outside, join(v, 'Real', 'sub'));
  symlinkSync(join(outside, 'secret.md'), join(v, 'Real', 'leak.md'));
  symlinkSync(join(v, 'Nowhere'), join(v, 'Real', 'dangling.md'));
  assert.throws(() => projectDir(v, 'Linked'), BadRequest);
  assert.throws(() => readNote(v, 'written:Linked/secret.md'), BadRequest);
  assert.throws(() => saveNote(v, { project: 'Linked', title: 'x', body: 'y' }, NOW), BadRequest);
  assert.throws(() => readNote(v, 'written:Real/sub/secret.md'), BadRequest);
  assert.throws(() => saveNote(v, { project: 'Real', title: 'x', body: 'y', id: 'written:Real/sub/new.md' }, NOW), BadRequest);
  assert.throws(() => readNote(v, 'written:Real/leak.md'), BadRequest);
  assert.throws(() => deleteNote(v, 'written:Real/leak.md', NOW), BadRequest);
  assert.throws(() => readNote(v, 'written:Real/dangling.md'), BadRequest);
  assert.equal(readFileSync(join(outside, 'secret.md'), 'utf8'), 'secret');
  assert.deepEqual(readdirSync(outside), ['secret.md']);
  // a symlinked trash folder cannot be used to write outside
  mkdirSync(join(v, 'P'));
  put(v, 'P/a.md', 'a');
  symlinkSync(outside, join(v, '.rc-trash'));
  assert.throws(() => deleteNote(v, 'written:P/a.md', NOW), BadRequest);
  assert.ok(existsSync(join(v, 'P', 'a.md')));
  assert.deepEqual(readdirSync(outside), ['secret.md']);
});

test('createProject writes the personal marker and refuses an existing folder', () => {
  const v = vault();
  assert.equal(createProject(v, 'My learning'), 'My learning');
  assert.equal(readFileSync(join(v, 'My learning', '.rcproject.json'), 'utf8').trim(), '{"personal": true}');
  assert.throws(() => createProject(v, 'My learning'), BadRequest);
  assert.throws(() => createProject(v, 'my learning'), BadRequest);
  assert.throws(() => createProject(v, '../evil'), BadRequest);
});

test('listProjects merges folders and known names with counts and personal flag', () => {
  const v = vault();
  createProject(v, 'Mine');
  put(v, 'Mine/a.md', 'a');
  put(v, 'Mine/sub/b.md', 'b');
  put(v, 'Work/c.md', 'c');
  mkdirSync(join(v, '_rc'));
  mkdirSync(join(v, '.rc-trash'));
  assert.deepEqual(listProjects(v, ['/home/u/code/Zeta', 'Work', '..', '']), [
    { name: 'Mine', personal: true, notes: 2 }, { name: 'Work', personal: false, notes: 1 }, { name: 'Zeta', personal: false, notes: 0 },
  ]);
  assert.deepEqual(listProjects(join(v, 'missing'), ['K']), [{ name: 'K', personal: false, notes: 0 }]);
});

test('saveNote creates a note with front matter, reads it back and refuses a title taken in any case', () => {
  const v = vault();
  const r = saveNote(v, { project: 'P', title: 'Setup', body: 'hello [[X]]' }, NOW);
  assert.equal(r.id, 'written:P/Setup.md');
  assert.equal(r.conflict, false);
  const doc = readNote(v, r.id);
  assert.equal(doc.title, 'Setup');
  assert.equal(doc.project, 'P');
  assert.equal(doc.personal, false);
  assert.equal(doc.hash, r.hash);
  assert.equal(doc.mtime, r.mtime);
  assert.equal(doc.body, `---\ncreated: ${NOW.toISOString()}\nupdated: ${NOW.toISOString()}\n---\nhello [[X]]`);
  assert.throws(() => saveNote(v, { project: 'P', title: 'setup', body: 'x' }, NOW), /A note called "setup" already exists/);
  assert.throws(() => saveNote(v, { project: 'P', title: '  ', body: 'x' }, NOW), BadRequest);
  assert.throws(() => saveNote(v, { project: '../x', title: 'T', body: 'x' }, NOW), BadRequest);
  const odd = saveNote(v, { project: 'P', title: '../../evil', body: 'x' }, NOW);
  assert.equal(odd.id, 'written:P/evil.md');
});

test('saveNote on an existing note keeps its path, ignores a changed title and updates only the updated line', () => {
  const v = vault();
  put(v, 'P/sub/Deep.md', '---\ntitle: Deep\ncustom: 1\nupdated: 2020-01-01T00:00:00.000Z\n---\nold');
  const d = readNote(v, 'written:P/sub/Deep.md');
  const later = new Date('2026-12-13T00:00:00.000Z');
  const r = saveNote(v, { project: 'P', title: 'Other title', body: d.body.replace('old', 'new'), id: d.id, baseHash: d.hash }, later);
  assert.equal(r.id, 'written:P/sub/Deep.md');
  assert.equal(r.conflict, false);
  assert.equal(readFileSync(join(v, 'P/sub/Deep.md'), 'utf8'), `---\ntitle: Deep\ncustom: 1\nupdated: ${later.toISOString()}\n---\nnew`);
  assert.deepEqual(readdirSync(join(v, 'P', 'sub')), ['Deep.md']);
  // no front matter: none is added
  put(v, 'P/Plain.md', 'plain');
  saveNote(v, { project: 'P', title: 'Plain', body: 'plain 2', id: 'written:P/Plain.md' }, later);
  assert.equal(readFileSync(join(v, 'P/Plain.md'), 'utf8'), 'plain 2');
  // front matter without updated: the line is added
  put(v, 'P/Fm.md', '---\ntitle: x\n---\nb');
  saveNote(v, { project: 'P', title: 'Fm', body: '---\ntitle: x\n---\nb', id: 'written:P/Fm.md' }, later);
  assert.equal(readFileSync(join(v, 'P/Fm.md'), 'utf8'), `---\ntitle: x\nupdated: ${later.toISOString()}\n---\nb`);
});

test('saveNote conflict puts the disk version in the trash and returns conflict true', () => {
  const v = vault();
  const r = saveNote(v, { project: 'P', title: 'N', body: 'one' }, NOW);
  const base = readNote(v, r.id);
  put(v, 'P/N.md', 'edited on the computer');
  const s = saveNote(v, { project: 'P', title: 'N', body: 'phone version', id: r.id, baseHash: base.hash }, NOW);
  assert.equal(s.conflict, true);
  assert.deepEqual(trashed(v, 'P'), ['N 20261212-100000.md']);
  assert.equal(readFileSync(join(v, '.rc-trash/P/N 20261212-100000.md'), 'utf8'), 'edited on the computer');
  assert.match(readFileSync(join(v, 'P/N.md'), 'utf8'), /phone version/);
  // mtime only, when no hash is sent
  const m = readNote(v, r.id);
  const ok = saveNote(v, { project: 'P', title: 'N', body: 'x', id: r.id, baseMtime: m.mtime }, NOW);
  assert.equal(ok.conflict, false);
  const bad = saveNote(v, { project: 'P', title: 'N', body: 'y', id: r.id, baseMtime: 1 }, NOW);
  assert.equal(bad.conflict, true);
  assert.equal(trashed(v, 'P').length, 2);
});

test('renameNote moves the file and relinks plain, aliased and heading links in the same project only', () => {
  const v = vault();
  put(v, 'P/Old.md', 'self [[old]]');
  put(v, 'P/a.md', 'x [[Old]] y [[OLD|shown]] z [[Old#Part]] and [[Other]] ![[Old.md]] ![[Old.png]]');
  put(v, 'P/sub/b.md', '[[Old.md]]');
  put(v, 'Q/c.md', '[[Old]]');
  const r = renameNote(v, 'written:P/Old.md', 'New');
  assert.deepEqual(r, { id: 'written:P/New.md', relinked: 6 });
  assert.equal(existsSync(join(v, 'P/Old.md')), false);
  assert.equal(readFileSync(join(v, 'P/New.md'), 'utf8'), 'self [[New]]');
  assert.equal(readFileSync(join(v, 'P/a.md'), 'utf8'), 'x [[New]] y [[New|shown]] z [[New#Part]] and [[Other]] ![[New.md]] ![[Old.png]]');
  assert.equal(readFileSync(join(v, 'P/sub/b.md'), 'utf8'), '[[New.md]]');
  assert.equal(readFileSync(join(v, 'Q/c.md'), 'utf8'), '[[Old]]');
  // nested notes rename inside their folder
  assert.equal(renameNote(v, 'written:P/sub/b.md', 'Bee').id, 'written:P/sub/Bee.md');
});

test('renameNote onto a taken title is refused and changes nothing', () => {
  const v = vault();
  put(v, 'P/A.md', 'a [[B]]');
  put(v, 'P/B.md', 'b');
  assert.throws(() => renameNote(v, 'written:P/A.md', 'b'), /already exists/);
  assert.equal(readFileSync(join(v, 'P/A.md'), 'utf8'), 'a [[B]]');
  assert.equal(readFileSync(join(v, 'P/B.md'), 'utf8'), 'b');
  assert.throws(() => renameNote(v, 'written:P/A.md', ' '), BadRequest);
  assert.throws(() => renameNote(v, 'written:P/Missing.md', 'Z'), BadRequest);
  assert.deepEqual(renameNote(v, 'written:P/A.md', 'A'), { id: 'written:P/A.md', relinked: 0 });
  // changing only the case of its own name is allowed
  assert.equal(renameNote(v, 'written:P/A.md', 'a').id, 'written:P/a.md');
});

test('deleteNote moves the note to the trash with the stamped name', () => {
  const v = vault();
  put(v, 'P/Gone.md', 'bye');
  deleteNote(v, 'written:P/Gone.md', NOW);
  assert.equal(existsSync(join(v, 'P/Gone.md')), false);
  assert.equal(readFileSync(join(v, '.rc-trash/P/Gone 20261212-100000.md'), 'utf8'), 'bye');
  assert.throws(() => deleteNote(v, 'written:P/Gone.md', NOW), BadRequest);
  assert.equal(trashPath(v, 'P', 'Gone', NOW), join(v, '.rc-trash/P/Gone 20261212-100000 (2).md'));
});

test('pruneTrash removes files older than 30 days and keeps newer ones; a deleted old note is not pruned at once', () => {
  const v = vault();
  const old = put(v, '.rc-trash/P/old.md', 'o');
  const fresh = put(v, '.rc-trash/P/fresh.md', 'f');
  const day = 86_400_000;
  utimesSync(old, new Date(NOW.getTime() - 31 * day), new Date(NOW.getTime() - 31 * day));
  utimesSync(fresh, new Date(NOW.getTime() - 29 * day), new Date(NOW.getTime() - 29 * day));
  const ancient = put(v, 'P/Ancient.md', 'a');
  utimesSync(ancient, new Date(NOW.getTime() - 400 * day), new Date(NOW.getTime() - 400 * day));
  deleteNote(v, 'written:P/Ancient.md', NOW);
  assert.equal(pruneTrash(v, NOW), 1);
  assert.deepEqual(trashed(v, 'P').sort(), ['Ancient 20261212-100000.md', 'fresh.md']);
  assert.equal(pruneTrash(join(v, 'nothing'), NOW), 0);
});

test('assertWritable blocks the AI from personal projects only', () => {
  const v = vault();
  createProject(v, 'My learning');
  put(v, 'Work/a.md', 'a');
  assert.throws(() => assertWritable(v, 'My learning', 'ai'),
    { message: `"My learning" is the user's personal notes project; you can read it but not change it.` });
  assertWritable(v, 'My learning', 'user');
  assertWritable(v, 'Work', 'ai');
  assert.throws(() => assertWritable(v, '../x', 'ai'), BadRequest);
});

test('a title taken in a sub-folder blocks save and rename; saving a missing id is refused; trash links are confined', () => {
  const v = vault();
  put(v, 'P/sub/Other.md', 'o');
  put(v, 'P/Setup.md', 's');
  put(v, 'P/sub/B.md', 'b');
  assert.throws(() => saveNote(v, { project: 'P', title: 'other', body: 'x' }, NOW), /already exists/);
  assert.throws(() => renameNote(v, 'written:P/sub/B.md', 'setup'), /already exists/);
  assert.ok(existsSync(join(v, 'P/sub/B.md')));
  assert.equal(renameNote(v, 'written:P/sub/B.md', 'Bee').id, 'written:P/sub/Bee.md');
  assert.throws(() => saveNote(v, { project: 'P', title: 'x', body: 'y', id: 'written:P/setup2.md' }, NOW), /no longer exists/);
  assert.throws(() => saveNote(v, { project: 'P', title: 'x', body: 'y', id: 'written:P/a|b#c.md' }, NOW), /no longer exists/);
  assert.equal(existsSync(join(v, 'P/setup2.md')), false);
  // .rc-trash/P is a link to the real project folder
  mkdirSync(join(v, '.rc-trash'));
  symlinkSync(join(v, 'P'), join(v, '.rc-trash', 'P'));
  assert.throws(() => deleteNote(v, 'written:P/Setup.md', NOW), BadRequest);
  assert.ok(existsSync(join(v, 'P/Setup.md')));
});
