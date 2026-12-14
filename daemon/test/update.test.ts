import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, utimesSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { Updater, sweepStaleUpdateDirs, type UpdateDeps, type UpdateProgress } from '../src/update.ts';
import { RcError } from '../src/errors.ts';
import { tempDir } from './helpers.ts';

const g = (cwd: string, ...a: string[]) => execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@t', ...a], { cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();

/** origin (bare) + a clone that plays the installed rc checkout. `push` adds a commit upstream. */
function repos() {
  const base = tempDir('rc-upd-');
  const origin = join(base, 'origin.git');
  const seed = join(base, 'seed');
  const local = join(base, 'local');
  execFileSync('git', ['init', '-q', '--bare', '-b', 'main', origin]);
  execFileSync('git', ['clone', '-q', origin, seed], { stdio: 'ignore' });
  g(seed, 'checkout', '-q', '-b', 'main');
  mkdirSync(join(seed, 'daemon'));
  writeFileSync(join(seed, 'daemon', 'package.json'), '{"version":"0.1.0"}');
  writeFileSync(join(seed, 'daemon', 'package-lock.json'), '{"lock":1}');
  g(seed, 'add', '.');
  g(seed, 'commit', '-qm', 'first');
  g(seed, 'push', '-q', 'origin', 'main');
  execFileSync('git', ['clone', '-q', origin, local], { stdio: 'ignore' });
  let n = 0;
  const push = (subject: string, files: Record<string, string> = {}) => {
    n++;
    if (!Object.keys(files).length) files = { [`f${n}.txt`]: String(n) };
    for (const [p, c] of Object.entries(files)) writeFileSync(join(seed, p), c);
    g(seed, 'add', '.');
    g(seed, 'commit', '-qm', subject);
    g(seed, 'push', '-q', 'origin', 'main');
  };
  return { local, seed, push, head: () => g(local, 'rev-parse', '--short', 'HEAD') };
}

function deps(root: string, over: Partial<UpdateDeps> = {}) {
  const calls: string[] = [];
  const progress: UpdateProgress[] = [];
  const d: UpdateDeps = {
    root,
    busy: () => false,
    restartable: () => true,
    run: async (cmd, args) => { calls.push([cmd, ...args].join(' ')); },
    health: async () => { calls.push('health'); return true; },
    restart: () => { calls.push('restart'); },
    progress: (p) => progress.push(p),
    ...over,
  };
  return { d, calls, progress };
}

const done = (progress: UpdateProgress[]) => new Promise<UpdateProgress>((resolve) => {
  const t = setInterval(() => { const last = progress.at(-1); if (last && (last.step === 'done' || last.step === 'restart')) { clearInterval(t); resolve(last); } }, 5);
});

test('check: up to date', async () => {
  const r = repos();
  const info = await new Updater(deps(r.local).d).check();
  assert.equal(info.behind, 0);
  assert.equal(info.current, r.head());
  assert.equal(info.branch, 'main');
  assert.deepEqual(info.commits, []);
  assert.equal(info.dirty, false);
});

test('check: behind lists the new commits newest first', async () => {
  const r = repos();
  r.push('add login');
  r.push('fix crash');
  const info = await new Updater(deps(r.local).d).check();
  assert.equal(info.behind, 2);
  assert.deepEqual(info.commits.map((c) => c.subject), ['fix crash', 'add login']);
  assert.match(info.latest!, /^[0-9a-f]{7,}$/);
  assert.notEqual(info.latest, info.current);
});

test('check: local edits make it dirty; untracked files do not', async () => {
  const r = repos();
  writeFileSync(join(r.local, 'scratch.txt'), 'x');
  assert.equal((await new Updater(deps(r.local).d).check()).dirty, false);
  writeFileSync(join(r.local, 'daemon', 'package.json'), '{"version":"edited"}');
  assert.equal((await new Updater(deps(r.local).d).check()).dirty, true);
});

test('apply: fast-forwards, typechecks, health-checks, then restarts', async () => {
  const r = repos();
  const before = r.head();
  r.push('feature');
  const { d, calls, progress } = deps(r.local);
  const res = await new Updater(d).apply();
  assert.equal(res.from, before);
  const last = await done(progress);
  assert.equal(last.step, 'restart');
  assert.equal(last.ok, true);
  assert.equal(last.to, r.head());
  assert.notEqual(r.head(), before);
  assert.deepEqual(calls, ['npm run typecheck', 'health', 'restart']); // lockfile unchanged: no install
  assert.deepEqual(progress.map((p) => p.step), ['fetch', 'pull', 'typecheck', 'health', 'restart']);
});

test('apply: a changed lockfile runs npm ci before the typecheck', async () => {
  const r = repos();
  r.push('bump deps', { 'daemon/package-lock.json': '{"lock":2}' });
  const { d, calls, progress } = deps(r.local);
  await new Updater(d).apply();
  await done(progress);
  assert.deepEqual(calls, ['npm ci', 'npm run typecheck', 'health', 'restart']);
});

test('apply: a failed typecheck rolls back to the previous commit and reports why', async () => {
  const r = repos();
  const before = r.head();
  r.push('broken');
  const { d, calls, progress } = deps(r.local, { run: async (cmd, args) => { if (args.includes('typecheck')) throw new Error('src/x.ts(1,1): error TS2322'); } });
  await new Updater(d).apply();
  const last = await done(progress);
  assert.equal(last.step, 'done');
  assert.equal(last.ok, false);
  assert.match(last.message!, /TS2322/);
  assert.equal(r.head(), before);
  assert.ok(progress.some((p) => p.step === 'rollback' && p.ok === true));
  assert.ok(!calls.includes('restart'));
});

test('apply: a failed health check rolls back, and a changed lockfile is re-installed for the old code', async () => {
  const r = repos();
  const before = r.head();
  r.push('bad start', { 'daemon/package-lock.json': '{"lock":3}' });
  const { d, calls, progress } = deps(r.local, { health: async () => false });
  await new Updater(d).apply();
  const last = await done(progress);
  assert.equal(last.ok, false);
  assert.match(last.message!, /did not start/);
  assert.equal(r.head(), before);
  assert.deepEqual(calls, ['npm ci', 'npm run typecheck', 'npm ci']);
});

test('apply: refused with conflict when dirty, diverged, up to date, or an agent is working', async () => {
  const r = repos();
  await assert.rejects(new Updater(deps(r.local).d).apply(), (e) => e instanceof RcError && e.code === 'conflict' && /up to date/.test(e.message));
  r.push('new');
  await assert.rejects(new Updater(deps(r.local, { busy: () => true }).d).apply(), (e) => e instanceof RcError && e.code === 'conflict' && (e.extra as any).busy === true);
  writeFileSync(join(r.local, 'daemon', 'package.json'), '{"version":"edited"}');
  await assert.rejects(new Updater(deps(r.local).d).apply(), (e) => e instanceof RcError && e.code === 'conflict' && /local changes/.test(e.message));
  g(r.local, 'checkout', '--', '.');
  writeFileSync(join(r.local, 'mine.txt'), 'x');
  g(r.local, 'add', '.');
  g(r.local, 'commit', '-qm', 'local only');
  await assert.rejects(new Updater(deps(r.local).d).apply(), (e) => e instanceof RcError && e.code === 'conflict' && /not on/.test(e.message));
});

test('apply: force updates even while an agent is working', async () => {
  const r = repos();
  r.push('new');
  const { d, progress } = deps(r.local, { busy: () => true });
  await new Updater(d).apply({ force: true });
  assert.equal((await done(progress)).ok, true);
});

test('apply: a second apply while one runs is refused', async () => {
  const r = repos();
  r.push('new');
  let release!: () => void;
  const gate = new Promise<void>((res) => { release = res; });
  const { d, progress } = deps(r.local, { health: async () => { await gate; return true; } });
  const u = new Updater(d);
  await u.apply();
  await assert.rejects(u.apply(), (e) => e instanceof RcError && e.code === 'conflict' && /already/.test(e.message));
  release();
  await done(progress);
});

test('apply: not restartable (rc started by hand) finishes with "restart rc to finish"', async () => {
  const r = repos();
  r.push('new');
  const { d, calls, progress } = deps(r.local, { restartable: () => false });
  await new Updater(d).apply();
  const last = await done(progress);
  assert.equal(last.step, 'done');
  assert.equal(last.ok, true);
  assert.match(last.message!, /restart rc/);
  assert.ok(!calls.includes('restart'));
});

test('not a git checkout, or no tracked branch → unsupported', async () => {
  const plain = tempDir('rc-upd-plain-');
  await assert.rejects(new Updater(deps(plain).d).check(), (e) => e instanceof RcError && e.code === 'unsupported');
  const lone = tempDir('rc-upd-lone-');
  g(lone, 'init', '-q');
  writeFileSync(join(lone, 'a'), 'a');
  g(lone, 'add', '.');
  g(lone, 'commit', '-qm', 'x');
  await assert.rejects(new Updater(deps(lone).d).check(), (e) => e instanceof RcError && e.code === 'unsupported' && /tracked branch/.test(e.message));
});

test('watch notifies once per new latest commit', async () => {
  const r = repos();
  const seen: string[] = [];
  const u = new Updater(deps(r.local).d);
  await u.checkAndNotify((sha) => seen.push(sha));
  assert.equal(seen.length, 0);
  r.push('one');
  await u.checkAndNotify((sha) => seen.push(sha));
  await u.checkAndNotify((sha) => seen.push(sha));
  assert.equal(seen.length, 1);
  r.push('two');
  await u.checkAndNotify((sha) => seen.push(sha));
  assert.equal(seen.length, 2);
});

test('restartable: systemd parent, launchd with our label, or rc supervise as parent; not a shell', async () => {
  const { restartable } = await import('../src/update.ts');
  assert.equal(restartable({ INVOCATION_ID: 'x' }, () => 'systemd --user'), true);
  assert.equal(restartable({ XPC_SERVICE_NAME: 'dev.remote-control.daemon' }, () => ''), true);
  assert.equal(restartable({ XPC_SERVICE_NAME: 'com.apple.Terminal' }, () => ''), false);
  assert.equal(restartable({}, () => '/usr/bin/node /x/rc.ts supervise '), true);
  assert.equal(restartable({}, () => '-zsh'), false);
});

test('parseUpdateArgs', async () => {
  const { parseUpdateArgs } = await import('../src/updatecli.ts');
  assert.deepEqual(parseUpdateArgs([]), { check: false, force: false });
  assert.deepEqual(parseUpdateArgs(['--check']), { check: true, force: false });
  assert.deepEqual(parseUpdateArgs(['--force', '-y']), { check: false, force: true, yes: true });
  assert.throws(() => parseUpdateArgs(['--nope']), /unknown option/);
});

test('healthCheck really starts this code on a spare port with a throwaway home; broken code fails', async () => {
  const { healthCheck } = await import('../src/update.ts');
  const { DAEMON_DIR } = await import('../src/version.ts');
  assert.equal(await healthCheck(DAEMON_DIR, 20_000)(), true);
  const broken = tempDir('rc-upd-broken-');
  mkdirSync(join(broken, 'bin'));
  writeFileSync(join(broken, 'bin', 'rc.ts'), 'throw new Error("boom")');
  assert.equal(await healthCheck(broken, 3_000)(), false);
});

test('I9: a rollback whose npm ci fails is reported as a failed rollback', async () => {
  const r = repos();
  r.push('bad', { 'daemon/package-lock.json': '{"lock":9}' });
  let ci = 0;
  const { d, progress } = deps(r.local, { health: async () => false, run: async (cmd, args) => { if (args[0] === 'ci' && ++ci === 2) throw new Error('npm ci: network down'); } });
  await new Updater(d).apply();
  await done(progress);
  const rb = progress.filter((p) => p.step === 'rollback' && p.ok !== undefined);
  assert.equal(rb[0]!.ok, false);
  assert.match(rb[0]!.message!, /network down/);
});

test('I9: the health check gets copies of the real store files', async () => {
  const { storeCopies } = await import('../src/update.ts');
  const { tempHome } = await import('./helpers.ts');
  const home = tempHome();
  writeFileSync(join(home, 'schedules.json'), '{"schema":1,"data":{}}');
  writeFileSync(join(home, 'config.json'), '{"token":"secret"}');
  assert.deepEqual(storeCopies(home), ['schedules.json']); // existing store files only; never config.json (it holds the pairing token)
});

test('I10: INVOCATION_ID alone (a terminal started by systemd) is not enough', async () => {
  const { restartable } = await import('../src/update.ts');
  assert.equal(restartable({ INVOCATION_ID: 'x' }, () => '/usr/libexec/gnome-terminal-server'), false);
  assert.equal(restartable({ INVOCATION_ID: 'x' }, () => '/usr/lib/systemd/systemd --user'), true);
  assert.equal(restartable({ RC_SERVICE: '1' }, () => ''), true);
});

test('a background check while an update runs is skipped (no git lock fights)', async () => {
  const r = repos();
  r.push('x');
  let release!: () => void;
  const gate = new Promise<void>((res) => { release = res; });
  const { d, progress } = deps(r.local, { health: async () => { await gate; return true; } });
  const u = new Updater(d);
  await u.apply();
  const seen: string[] = [];
  await u.checkAndNotify((sha) => seen.push(sha));
  assert.deepEqual(seen, []);
  release();
  await done(progress);
});

test('sweepStaleUpdateDirs removes only old rc-update-* folders', () => {
  const base = tempDir('rc-upd-sweep-');
  const now = Date.now();
  const old = new Date(now - 2 * 3_600_000);
  for (const n of ['rc-update-old', 'rc-update-new', 'rc-other-old']) mkdirSync(join(base, n));
  utimesSync(join(base, 'rc-update-old'), old, old);
  utimesSync(join(base, 'rc-other-old'), old, old);
  assert.equal(sweepStaleUpdateDirs(base, now), 1);
  assert.equal(existsSync(join(base, 'rc-update-old')), false);
  assert.equal(existsSync(join(base, 'rc-update-new')), true);
  assert.equal(existsSync(join(base, 'rc-other-old')), true);
  assert.equal(sweepStaleUpdateDirs(join(base, 'missing'), now), 0);
});
