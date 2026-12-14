import { test } from 'node:test';
import { FILE_READ_CAP } from '../src/constants/index.ts';
import assert from 'node:assert/strict';
import { mkdirSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { safeResolve, listFiles, readText, listDirs } from '../src/files.ts';
import { tempDir } from './helpers.ts';

function root() {
  const r = tempDir('rc-files-');
  mkdirSync(join(r, 'src'));
  mkdirSync(join(r, '.git'));
  writeFileSync(join(r, 'src', 'a.ts'), 'x');
  writeFileSync(join(r, 'README.md'), 'hi');
  return r;
}

test('safeResolve rejects escapes', () => {
  const r = root();
  symlinkSync(tmpdir(), join(r, 'out'));
  assert.throws(() => safeResolve(r, '../x'), { name: 'BadRequest' });
  assert.throws(() => safeResolve(r, '/etc/passwd'), { name: 'BadRequest' });
  assert.throws(() => safeResolve(r, 'out'), { name: 'BadRequest' });
  assert.throws(() => safeResolve(r, 'out/anything'), { name: 'BadRequest' });
  assert.equal(safeResolve(r, 'src/a.ts').endsWith(join('src', 'a.ts')), true);
  assert.equal(safeResolve(r, '').length > 0, true);
});

test('listFiles lists folders first, skips .git', () => {
  const r = root();
  const e = listFiles(r, '');
  assert.deepEqual(e.map((x) => x.name), ['src', 'README.md']);
  assert.equal(e[0].dir, true);
  assert.equal(e[1].path, 'README.md');
  assert.equal(e[1].size, 2);
  assert.deepEqual(listFiles(r, 'src').map((x) => x.path), ['src/a.ts']);
});

test('readText truncates at 256 KB and flags binary', () => {
  const r = root();
  writeFileSync(join(r, 'big.txt'), 'a'.repeat(300 * 1024));
  const big = readText(r, 'big.txt');
  assert.equal(big.truncated, true);
  assert.equal(big.text.length, FILE_READ_CAP);
  writeFileSync(join(r, 'bin'), Buffer.from([1, 2, 0, 3]));
  assert.equal(readText(r, 'bin').binary, true);
  assert.deepEqual(readText(r, 'README.md'), { text: 'hi', truncated: false });
});

test('listDirs returns only visible subfolders', () => {
  const r = root();
  assert.deepEqual(listDirs(r).map((d) => d.name), ['src']);
});

test('readText refuses directories and special files', () => {
  const r = root();
  assert.throws(() => readText(r, 'src'), { name: 'BadRequest' });
});
