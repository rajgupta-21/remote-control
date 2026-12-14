import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { BoardFolders } from '../src/boardfolders.ts';
import { Boards } from '../src/boards.ts';
import { tempDir } from './helpers.ts';

function setup() {
  const home = tempDir('rc-board-');
  return { file: join(home, 'board-folders.json'), proj: () => realpathSync(tempDir('rc-board-proj-')) };
}

test('add then list returns the real path, saved across instances', () => {
  const { file, proj } = setup();
  const p = proj();
  new Boards(p).create('A');
  new BoardFolders(file).add(p);
  assert.deepEqual(new BoardFolders(file).list(), [p]);
  new BoardFolders(file).add(p);
  assert.deepEqual(new BoardFolders(file).list(), [p], 'no repeats');
});

test('list prunes gone folders and saves the shorter list', () => {
  const { file, proj } = setup();
  const p = proj();
  new Boards(p).create('A');
  const f = new BoardFolders(file);
  f.add(p);
  rmSync(p, { recursive: true, force: true });
  assert.deepEqual(f.list(), []);
  assert.deepEqual(JSON.parse(readFileSync(file, 'utf8')).data.folders, []);
});

test('list drops folders whose boards were all deleted', () => {
  const { file, proj } = setup();
  const p = proj();
  const b = new Boards(p).create('A');
  const f = new BoardFolders(file);
  f.add(p);
  new Boards(p).delete(b.id);
  assert.deepEqual(f.list(), []);
});

test('seed only adds folders that have boards', () => {
  const { file, proj } = setup();
  const withBoards = proj(), without = proj();
  new Boards(withBoards).create('A');
  const f = new BoardFolders(file);
  f.seed([withBoards, without, join(without, 'missing')]);
  assert.deepEqual(f.list(), [withBoards]);
});

test('a corrupt file reads as empty', () => {
  const { file, proj } = setup();
  mkdirSync(join(file, '..'), { recursive: true });
  writeFileSync(file, '{not json');
  const f = new BoardFolders(file);
  assert.deepEqual(f.list(), []);
  const p = proj();
  new Boards(p).create('A');
  f.add(p);
  assert.deepEqual(f.list(), [p]);
});
