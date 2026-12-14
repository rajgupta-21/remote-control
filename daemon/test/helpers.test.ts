import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { cleanupTempDirs, tempDir } from './helpers.ts';

test('a process that used tempDir leaves nothing behind when it exits', () => {
  const helpers = join(import.meta.dirname, 'helpers.ts');
  const code = `import { tempDir } from ${JSON.stringify(helpers)}; const d = tempDir('rc-hyg-'); console.log(d);`;
  const out = execFileSync(process.execPath, ['--input-type=module', '-e', code], { encoding: 'utf8' }).trim();
  assert.match(out, /rc-hyg-/);
  assert.equal(existsSync(out), false);
});

test('cleanupTempDirs removes created folders right away', () => {
  const d = tempDir('rc-hyg-');
  writeFileSync(join(d, 'f'), 'x');
  assert.equal(existsSync(d), true);
  cleanupTempDirs();
  assert.equal(existsSync(d), false);
});
