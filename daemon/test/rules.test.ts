import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, readFileSync, statSync, utimesSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { tempDir } from './helpers.ts';
import { claudeSlug } from '../src/memory.ts';
import { addRule, deleteMemory, readMemory, readRules, rulesList, writeRules, KIRO_MIRROR } from '../src/rules.ts';

function setup() {
  const home = tempDir('rc-rules-home-');
  const cwd = join(tempDir('rc-rules-proj-'), 'shop');
  mkdirSync(join(cwd, 'android'), { recursive: true });
  const mem = join(home, '.claude', 'projects', claudeSlug(cwd), 'memory');
  mkdirSync(mem, { recursive: true });
  writeFileSync(join(mem, 'never-restart.md'), '---\nname: Never restart rc\ndescription: cuts the phone off\nmetadata:\n  type: feedback\n---\nNever restart the daemon yourself.');
  writeFileSync(join(mem, 'MEMORY.md'), '- [Never restart rc](never-restart.md) — cuts you off\n- [Other](other.md) — stays\n');
  return { home, cwd, mem };
}

test('a project with no rules lists both scopes as missing, and the memories without the index', () => {
  const { home, cwd } = setup();
  const l = rulesList(cwd, home);
  assert.equal(l.global.exists, false);
  assert.equal(l.project.exists, false);
  assert.deepEqual(l.memories, [{ file: 'never-restart.md', name: 'Never restart rc', description: 'cuts the phone off', type: 'feedback' }]);
});

test('writing rules creates CLAUDE.md and the kiro mirror that is always included', () => {
  const { home, cwd } = setup();
  const r = writeRules('global', cwd, '# Mine\n## Style\n- be brief\n', undefined, home);
  assert.equal(readFileSync(join(home, '.claude', 'CLAUDE.md'), 'utf8'), '# Mine\n## Style\n- be brief\n');
  const mirror = readFileSync(join(home, '.kiro', 'steering', KIRO_MIRROR), 'utf8');
  assert.match(mirror, /^---\ninclusion: always\n---\n/);
  assert.match(mirror, /- be brief/);
  assert.equal(typeof r.mtime, 'number');
  assert.deepEqual(rulesList(cwd, home).global.sections, ['Mine', 'Style']);
  writeRules('project', cwd, '- use JDK 21\n', undefined, home);
  assert.ok(existsSync(join(cwd, 'CLAUDE.md')));
  assert.ok(existsSync(join(cwd, '.kiro', 'steering', KIRO_MIRROR)));
});

test('a stale version is refused instead of overwriting an edit made on the computer', () => {
  const { home, cwd } = setup();
  const first = writeRules('global', cwd, 'one\n', undefined, home);
  const p = join(home, '.claude', 'CLAUDE.md');
  writeFileSync(p, 'edited on the laptop\n');
  const later = new Date(Date.now() + 5_000);
  utimesSync(p, later, later);
  assert.throws(() => writeRules('global', cwd, 'two\n', first.mtime, home), { name: 'ConflictError' });
  assert.equal(readFileSync(p, 'utf8'), 'edited on the laptop\n');
  assert.equal(readRules('global', cwd, home).mtime, statSync(p).mtimeMs);
});

test('a rule added from the phone goes under one heading, created once', () => {
  const { home, cwd } = setup();
  writeRules('global', cwd, '# Mine\n- be brief\n', undefined, home);
  assert.deepEqual(addRule(cwd, 'never restart the daemon', home).scope, 'global');
  addRule(cwd, 'explain like a mentor', home);
  const text = readFileSync(join(home, '.claude', 'CLAUDE.md'), 'utf8');
  assert.equal(text.match(/## Rules added from the phone/g)?.length, 1);
  assert.match(text, /## Rules added from the phone\n- never restart the daemon\n- explain like a mentor\n/);
  assert.match(readFileSync(join(home, '.kiro', 'steering', KIRO_MIRROR), 'utf8'), /explain like a mentor/);
});

test('a rule naming something in the project belongs to the project', () => {
  const { home, cwd } = setup();
  assert.equal(addRule(cwd, 'in android/ use JDK 21', home).scope, 'project');
  assert.equal(addRule(cwd, 'the shop app uses pnpm', home).scope, 'project'); // names the project folder
  assert.match(readFileSync(join(cwd, 'CLAUDE.md'), 'utf8'), /- in android\/ use JDK 21/);
});

test('deleting a memory removes the file and its index line, nothing else', () => {
  const { home, cwd, mem } = setup();
  assert.equal(readMemory(cwd, 'never-restart.md', home).text, 'Never restart the daemon yourself.');
  deleteMemory(cwd, 'never-restart.md', home);
  assert.equal(existsSync(join(mem, 'never-restart.md')), false);
  assert.equal(readFileSync(join(mem, 'MEMORY.md'), 'utf8'), '- [Other](other.md) — stays\n');
});

test('memory names are checked: no paths, never the index', () => {
  const { home, cwd } = setup();
  for (const bad of ['../x.md', 'MEMORY.md', 'a/b.md', 'x.txt', '']) assert.throws(() => deleteMemory(cwd, bad, home), { name: 'BadRequest' }, bad);
  assert.throws(() => readMemory(cwd, 'nope.md', home), { name: 'NotFound' });
});

test('a project must be an existing absolute folder, and text has a size limit', () => {
  const { home, cwd } = setup();
  assert.throws(() => rulesList('relative/dir', home), { name: 'BadRequest' });
  assert.throws(() => rulesList(join(cwd, 'missing'), home), { name: 'BadRequest' });
  assert.throws(() => writeRules('global', cwd, 'x'.repeat(64 * 1024 + 1), undefined, home), { name: 'BadRequest' });
  assert.throws(() => writeRules('other' as 'global', cwd, 'x', undefined, home), { name: 'BadRequest' });
});
