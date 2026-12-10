import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { daemonVersion, readVersion } from '../src/version.ts';
import { FEATURE, FEATURES } from '../src/constants/index.ts';

test('daemonVersion reports the package version and the git short sha of this checkout', () => {
  const v = daemonVersion();
  assert.equal(v.package, '0.1.0');
  assert.match(v.commit ?? '', /^[0-9a-f]{7,40}$/);
  assert.equal(daemonVersion(), v); // computed once, not per machine() call
});

test('outside a git checkout the commit is left out, not an error', () => {
  const dir = mkdtempSync(join(tmpdir(), 'rc-ver-'));
  writeFileSync(join(dir, 'package.json'), JSON.stringify({ version: '9.9.9' }));
  assert.deepEqual(readVersion(dir), { package: '9.9.9' });
});

test('a missing or broken package.json gives "unknown"', () => {
  const dir = mkdtempSync(join(tmpdir(), 'rc-ver-'));
  assert.equal(readVersion(dir).package, 'unknown');
});

test('feature names for later phases exist but are not announced until built', () => {
  assert.equal(FEATURE.update, 'update');
  assert.equal(FEATURE.schedules, 'schedules');
  assert.equal(FEATURE.boards, 'boards');
  assert.equal(FEATURE.boardShare, 'boardShare');
  for (const f of FEATURES) assert.ok((Object.values(FEATURE) as string[]).includes(f), f);
});

function gitRepo(): string {
  const root = mkdtempSync(join(tmpdir(), 'rc-ver-git-'));
  const git = (...a: string[]) => execFileSync('git', a, { cwd: root, stdio: 'ignore' });
  git('init', '-q');
  mkdirSync(join(root, 'daemon'));
  writeFileSync(join(root, 'daemon', 'package.json'), JSON.stringify({ version: '1.2.3' }));
  git('add', '.');
  git('-c', 'user.name=t', '-c', 'user.email=t@t', 'commit', '-qm', 'x');
  return root;
}

test('the commit is taken only when the daemon folder sits directly in the repo root', () => {
  const root = gitRepo();
  assert.match(readVersion(join(root, 'daemon')).commit ?? '', /^[0-9a-f]{7,40}$/);
});

test('a daemon folder nested inside some other repo (e.g. a dotfiles home) reports no commit', () => {
  const root = gitRepo();
  const nested = join(root, 'copies', 'rc', 'daemon');
  mkdirSync(nested, { recursive: true });
  writeFileSync(join(nested, 'package.json'), JSON.stringify({ version: '1.2.3' }));
  assert.deepEqual(readVersion(nested), { package: '1.2.3' });
});
