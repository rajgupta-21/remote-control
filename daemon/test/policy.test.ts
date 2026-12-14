import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, realpathSync, symlinkSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { tempDir } from './helpers.ts';
import { decide, ruleFor, touchesPersonal } from '../src/policy.ts';

test('risky auto-allows read-ish kinds', () => {
  for (const k of ['read', 'search', 'fetch', 'think']) assert.equal(decide('risky', k, 'x', []), 'allow', k);
});
test('risky asks for write/exec kinds', () => {
  for (const k of ['edit', 'execute', 'delete', 'move', 'other']) assert.equal(decide('risky', k, 'x', []), 'ask', k);
});
test('everything asks even for read', () => assert.equal(decide('everything', 'read', 'x', []), 'ask'));
test('nothing allows execute', () => assert.equal(decide('nothing', 'execute', 'rm -rf x', []), 'allow'));
test('a session rule allows a matching command', () => {
  assert.equal(decide('risky', 'execute', 'npm test', ['execute:npm']), 'allow');
  assert.equal(decide('risky', 'execute', 'rm x', ['execute:npm']), 'ask');
});
test('ruleFor uses kind and first word', () => {
  assert.equal(ruleFor('execute', 'npm test -- a'), 'execute:npm');
  assert.equal(ruleFor('edit', '  src/a.ts'), 'edit:src/a.ts');
});

// ---- touchesPersonal ----

const base = realpathSync(tempDir('rc-pol-'));
const p = join(base, 'My learning');
mkdirSync(p);
const personal = [p];

test('touchesPersonal blocks file tools by path, locations and notebook_path', () => {
  assert.equal(touchesPersonal('edit', { file_path: join(p, 'x.md') }, [], personal), true);
  assert.equal(touchesPersonal('edit', {}, [join(p, 'sub', 'new.md')], personal), true);
  assert.equal(touchesPersonal('delete', { path: join(p, 'x.md') }, [], personal), true);
  assert.equal(touchesPersonal('move', { notebook_path: join(p, 'n.ipynb') }, [], personal), true);
  assert.equal(touchesPersonal('edit', { file_path: 'x.md' }, [], personal, p), true);
});
test('touchesPersonal follows symlinks and ~ spellings', () => {
  const link = join(base, 'alias');
  symlinkSync(p, link);
  assert.equal(touchesPersonal('edit', { file_path: join(link, 'x.md') }, [], personal), true);
  assert.equal(touchesPersonal('edit', { file_path: join(base, 'My learning', '..', 'My learning', 'x.md') }, [], personal), true);
  const home = homedir();
  assert.equal(touchesPersonal('edit', { file_path: '~/rc-knowledge/My learning/x.md' }, [], [join(home, 'rc-knowledge', 'My learning')]), true);
});
test('touchesPersonal allows reads, other folders, and sibling names sharing a prefix', () => {
  assert.equal(touchesPersonal('read', { file_path: join(p, 'x.md') }, [join(p, 'x.md')], personal), false);
  assert.equal(touchesPersonal('edit', { file_path: join(base, 'other', 'x.md') }, [], personal), false);
  assert.equal(touchesPersonal('edit', { file_path: join(base, 'My learning 2', 'x.md') }, [], personal), false);
  assert.equal(touchesPersonal('edit', { file_path: join(p, 'x.md') }, [], []), false);
});
test('touchesPersonal for shell commands needs the folder path and a write-looking command', () => {
  assert.equal(touchesPersonal('execute', { command: `echo hi > ${p}/x.md` }, [], personal), true);
  assert.equal(touchesPersonal('execute', { command: `rm "${p}/x.md"` }, [], personal), true);
  assert.equal(touchesPersonal('execute', { command: `sed -i s/a/b/ ${p}/x.md` }, [], personal), true);
  assert.equal(touchesPersonal('execute', { command: `cat ${p}/x.md` }, [], personal), false);
  assert.equal(touchesPersonal('execute', { command: `rm ${base}/other/x.md` }, [], personal), false);
  const home = homedir();
  const hp = [join(home, 'rc-knowledge', 'My learning')];
  assert.equal(touchesPersonal('execute', { command: 'rm ~/rc-knowledge/My learning/x.md' }, [], hp), true);
  assert.equal(touchesPersonal('execute', { command: 'mv $HOME/rc-knowledge/My learning/x.md /tmp/y' }, [], hp), true);
  assert.equal(touchesPersonal('execute', { command: 'cat ~/rc-knowledge/My learning/x.md' }, [], hp), false);
});
test('touchesPersonal shell check matches whole folder names only', () => {
  const hp = [join(homedir(), 'rc-knowledge', 'Me')];
  assert.equal(touchesPersonal('execute', { command: 'rm ~/rc-knowledge/Meetings/x.md' }, [], hp), false);
  assert.equal(touchesPersonal('execute', { command: 'rm ~/rc-knowledge/Me/x.md' }, [], hp), true);
  assert.equal(touchesPersonal('execute', { command: 'rm -r "$HOME/rc-knowledge/Me"' }, [], hp), true);
  assert.equal(touchesPersonal('execute', { command: 'rm -r ~/rc-knowledge/Me' }, [], hp), true);
});
test('touchesPersonal shell check sees escaped spaces and globs', () => {
  const hp = [join(homedir(), 'rc-knowledge', 'My learning'), join(homedir(), 'rc-knowledge', 'Me')];
  assert.equal(touchesPersonal('execute', { command: 'rm ~/rc-knowledge/My\\ learning/x.md' }, [], hp.slice(0, 1)), true);
  assert.equal(touchesPersonal('execute', { command: 'rm -r ~/rc-knowledge/Me*' }, [], hp.slice(1)), true);
  assert.equal(touchesPersonal('execute', { command: 'rm ~/rc-knowledge/Me?/x' }, [], hp.slice(1)), true);
  assert.equal(touchesPersonal('execute', { command: 'rm ~/rc-knowledge/Meetings/x.md' }, [], hp.slice(1)), false);
});
test('touchesPersonal shell check ignores stderr redirects but not real ones', () => {
  assert.equal(touchesPersonal('execute', { command: `cat "${p}/x.md" 2>/dev/null` }, [], personal), false);
  assert.equal(touchesPersonal('execute', { command: `cat ${p}/x.md 2>&1 | head` }, [], personal), false);
  assert.equal(touchesPersonal('execute', { command: `echo hi > ${p}/x.md` }, [], personal), true);
  assert.equal(touchesPersonal('execute', { command: `echo hi 2>/dev/null >> ${p}/x.md` }, [], personal), true);
});
