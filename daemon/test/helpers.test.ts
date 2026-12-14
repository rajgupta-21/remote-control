import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, readdirSync, readFileSync, utimesSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { cleanupTempDirs, sweepStaleTempDirs, tempDir, TEMP_PREFIXES } from './helpers.ts';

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

const HELPERS = join(import.meta.dirname, 'helpers.ts');
const old = (base: string, name: string) => { const d = join(base, name); mkdirSync(d); const t = new Date(Date.now() - 3 * 3600_000); utimesSync(d, t, t); return d; };

test('sweepStaleTempDirs removes old test folders only, never rc-update-*', () => {
  const base = tempDir('rc-s-');
  const stale = old(base, 'rc-test-abc'), staleSrv = old(base, 'rc-srv-home-x'), update = old(base, 'rc-update-abc'), other = old(base, 'unrelated-abc');
  const fresh = join(base, 'rc-wts-fresh'); mkdirSync(fresh);
  sweepStaleTempDirs(base);
  assert.equal(existsSync(stale), false);
  assert.equal(existsSync(staleSrv), false);
  for (const keep of [update, other, fresh]) assert.equal(existsSync(keep), true);
  assert.doesNotThrow(() => sweepStaleTempDirs(join(base, 'missing')));
});

test('importing helpers sweeps old folders in the temp dir; a killed process still cleans up its own', () => {
  const base = tempDir('rc-s-');
  const stale = old(base, 'rc-vault-zzz');
  const code = `import { tempDir } from ${JSON.stringify(HELPERS)}; console.log(tempDir('rc-s-')); process.kill(process.pid, 'SIGTERM'); setTimeout(() => {}, 5000);`;
  const r = spawnSync(process.execPath, ['--input-type=module', '-e', code], { env: { ...process.env, TMPDIR: base }, encoding: 'utf8' });
  assert.equal(r.signal, 'SIGTERM');
  assert.equal(existsSync(stale), false, 'startup sweep ran');
  assert.equal(existsSync(r.stdout.trim()), false, 'the child folder was removed on SIGTERM');
});

test('TEMP_PREFIXES covers every tempDir prefix used by the tests', () => {
  const dir = import.meta.dirname;
  const used = new Set<string>();
  for (const f of readdirSync(dir).filter((x) => x.endsWith('.ts'))) {
    for (const m of readFileSync(join(dir, f), 'utf8').matchAll(/tempDir\('([^']+)'/g)) used.add(m[1]!);
  }
  assert.deepEqual([...used].filter((p) => !TEMP_PREFIXES.includes(p)), []);
});
