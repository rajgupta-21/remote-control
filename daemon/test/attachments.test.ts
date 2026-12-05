import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { toContentBlocks } from '../src/attachments.ts';

const PNG = Buffer.from('89504e470d0a1a0a0000000d49484452', 'hex').toString('base64');

function repo(): string {
  const d = mkdtempSync(join(tmpdir(), 'rc-att-'));
  execFileSync('git', ['init', '-q', '-b', 'main'], { cwd: d });
  return d;
}

test('an image goes as an ACP image block when the agent accepts images', () => {
  const b = toContentBlocks('look', [{ kind: 'image', mime: 'image/png', dataB64: PNG }], { cwd: repo(), imageOk: true });
  assert.deepEqual(b, [{ type: 'text', text: 'look' }, { type: 'image', mimeType: 'image/png', data: PNG }]);
});

test('without image support the image is saved in the project, its path goes in the text, and git ignores it', () => {
  const cwd = repo();
  const b1 = toContentBlocks('look', [{ kind: 'image', mime: 'image/png', dataB64: PNG, name: 'shot.png' }], { cwd, imageOk: false });
  toContentBlocks('again', [{ kind: 'image', mime: 'image/jpeg', dataB64: PNG }], { cwd, imageOk: false });
  assert.equal(b1.length, 1);
  const m = (b1[0] as any).text.match(/\[Attached image: (\.remote-control\/attachments\/[^\]]+\.png)\]/);
  assert.ok(m, (b1[0] as any).text);
  assert.equal(readFileSync(join(cwd, m[1])).toString('base64'), PNG);
  assert.equal(readdirSync(join(cwd, '.remote-control', 'attachments')).length, 2);
  const exclude = readFileSync(join(cwd, '.git', 'info', 'exclude'), 'utf8');
  assert.equal(exclude.split('\n').filter((l) => l === '.remote-control/').length, 1);
  assert.equal(execFileSync('git', ['status', '--porcelain'], { cwd, encoding: 'utf8' }), '');
});

test('a project file becomes a resource link', () => {
  const cwd = repo();
  writeFileSync(join(cwd, 'a.ts'), 'x');
  const b = toContentBlocks('see', [{ kind: 'file', path: 'a.ts' }], { cwd, imageOk: true });
  assert.equal((b[1] as any).type, 'resource_link');
  assert.equal((b[1] as any).name, 'a.ts');
  assert.match((b[1] as any).uri, /^file:\/\/.*\/a\.ts$/);
});

test('too-big images, non-images and paths outside the project are refused', () => {
  const cwd = repo();
  const big = Buffer.alloc(5 * 1024 * 1024 + 1).toString('base64');
  assert.throws(() => toContentBlocks('x', [{ kind: 'image', mime: 'image/png', dataB64: big }], { cwd, imageOk: true }), /too big/);
  assert.throws(() => toContentBlocks('x', [{ kind: 'image', mime: 'text/html', dataB64: PNG }], { cwd, imageOk: true }), /image/);
  assert.throws(() => toContentBlocks('x', [{ kind: 'file', path: '../etc/passwd' }], { cwd, imageOk: true }), /outside/);
});
