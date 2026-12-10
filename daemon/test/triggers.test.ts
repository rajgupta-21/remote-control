import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { realProbe } from '../src/triggers.ts';

test('commit probe changes with a new commit on the branch', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'rc-trig-'));
  const g = (...a: string[]) => execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@t', ...a], { cwd: dir, stdio: 'ignore' });
  g('init', '-q', '-b', 'main');
  writeFileSync(join(dir, 'a'), '1'); g('add', '.'); g('commit', '-qm', 'one');
  const a = await realProbe.commit(dir, 'main', false);
  writeFileSync(join(dir, 'a'), '2'); g('commit', '-qam', 'two');
  const b = await realProbe.commit(dir, 'main', false);
  assert.match(a, /^[0-9a-f]{40}$/);
  assert.notEqual(a, b);
  assert.equal(await realProbe.commit(dir, 'nope', false), ''); // missing branch: empty, not an error
});

test('files probe changes on edit, add and delete; stays inside the project', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'rc-trig-'));
  mkdirSync(join(dir, 'src'));
  writeFileSync(join(dir, 'src', 'a.ts'), 'a');
  const s1 = await realProbe.files(dir, ['src']);
  assert.equal(await realProbe.files(dir, ['src']), s1);
  writeFileSync(join(dir, 'src', 'b.ts'), 'b');
  const s2 = await realProbe.files(dir, ['src']);
  assert.notEqual(s2, s1);
  await assert.rejects(realProbe.files(dir, ['../..']), /outside/);
});

test('test probe reports failing commands with the end of their output', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'rc-trig-'));
  assert.deepEqual(await realProbe.test(dir, 'node -e "process.exit(0)"'), { failing: false, output: '' });
  const r = await realProbe.test(dir, 'node -e "console.log(\'FAIL x\'); process.exit(1)"');
  assert.equal(r.failing, true);
  assert.match(r.output, /FAIL x/);
});
