import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, readdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { tempHome } from './helpers.ts';
import { readStore, storePath, writeStore } from '../src/store.ts';
import { RcError } from '../src/errors.ts';

type Box = { items: string[] };
const empty = (): Box => ({ items: [] });

test('storePath lives under rcHome', () => {
  const home = tempHome();
  assert.equal(storePath('schedules.json'), join(home, 'schedules.json'));
});

test('missing file reads as empty; write then read round-trips with a schema field and mode 600', () => {
  tempHome();
  const file = storePath('a.json');
  assert.deepEqual(readStore(file, { schema: 1, empty }), { items: [] });
  writeStore(file, 1, { items: ['x'] });
  assert.deepEqual(JSON.parse(readFileSync(file, 'utf8')), { schema: 1, data: { items: ['x'] } });
  assert.deepEqual(readStore(file, { schema: 1, empty }), { items: ['x'] });
  if (process.platform !== 'win32') assert.equal(statSync(file).mode & 0o777, 0o600);
});

test('writeStore creates missing parent folders (project stores under <cwd>/.rc/...)', () => {
  const home = tempHome();
  const file = join(home, 'proj', '.rc', 'boards', 'b1', 'board.json');
  writeStore(file, 1, { items: [] });
  assert.ok(existsSync(file));
});

test('a write that fails half-way leaves the old file intact and no temp files behind', () => {
  const home = tempHome();
  const file = storePath('a.json');
  writeStore(file, 1, { items: ['old'] });
  assert.throws(() => writeStore(file, 1, { items: [1n as unknown as string] })); // BigInt cannot be serialized
  assert.deepEqual(readStore(file, { schema: 1, empty }), { items: ['old'] });
  assert.deepEqual(readdirSync(home).sort(), ['a.json']);
});

test('a process killed in the middle of writing never leaves a broken file', async () => {
  const home = tempHome();
  const file = storePath('a.json');
  writeStore(file, 1, { items: ['start'] });
  const script = `import { writeStore } from ${JSON.stringify(new URL('../src/store.ts', import.meta.url).href)};
    const big = { items: Array.from({ length: 20000 }, (_, i) => 'item-' + i + '-'.repeat(50)) };
    for (;;) writeStore(${JSON.stringify(file)}, 1, big);`;
  const child = spawn(process.execPath, ['--input-type=module', '-e', script], { stdio: 'ignore', env: { ...process.env, RC_HOME: home } });
  await new Promise((r) => setTimeout(r, 400));
  child.kill('SIGKILL');
  await new Promise((r) => child.once('exit', r));
  const got = readStore(file, { schema: 1, empty }); // must parse: either the old or a complete new copy
  assert.ok(got.items[0] === 'start' || got.items.length === 20000);
});

test('a leftover temp file from a crash is ignored', () => {
  const home = tempHome();
  const file = storePath('a.json');
  writeStore(file, 1, { items: ['ok'] });
  writeFileSync(join(home, '.a.json.123.tmp'), '{"schema":1,"data":{"ite');
  assert.deepEqual(readStore(file, { schema: 1, empty }), { items: ['ok'] });
});

test('an older schema is backed up once, then migrated and saved in the new format', () => {
  tempHome();
  const file = storePath('a.json');
  writeStore(file, 1, { names: ['a'] });
  const migrate = (old: unknown, from: number): Box => {
    assert.equal(from, 1);
    return { items: (old as { names: string[] }).names };
  };
  assert.deepEqual(readStore(file, { schema: 2, empty, migrate }), { items: ['a'] });
  assert.deepEqual(JSON.parse(readFileSync(`${file}.v1.bak`, 'utf8')), { schema: 1, data: { names: ['a'] } });
  assert.equal(JSON.parse(readFileSync(file, 'utf8')).schema, 2);
});

test('an older schema without a migrate function is refused, not rewritten', () => {
  tempHome();
  const file = storePath('a.json');
  writeStore(file, 1, { items: ['a'] });
  assert.throws(() => readStore(file, { schema: 2, empty }), (e) => e instanceof RcError && e.code === 'unsupported');
  assert.equal(JSON.parse(readFileSync(file, 'utf8')).schema, 1);
});

test('a file from a newer daemon (after a rollback) is refused and left untouched', () => {
  tempHome();
  const file = storePath('a.json');
  writeStore(file, 3, { items: ['future'] });
  const before = readFileSync(file, 'utf8');
  assert.throws(() => readStore(file, { schema: 2, empty }), (e) => e instanceof RcError && e.code === 'unsupported');
  assert.equal(readFileSync(file, 'utf8'), before);
});

test('a corrupt file is moved aside (kept, not deleted) and reads as empty', () => {
  const home = tempHome();
  const file = storePath('a.json');
  writeFileSync(file, 'not json{');
  assert.deepEqual(readStore(file, { schema: 1, empty }), { items: [] });
  assert.ok(!existsSync(file));
  const kept = readdirSync(home).filter((n) => n.startsWith('a.json.corrupt-'));
  assert.equal(kept.length, 1);
  assert.equal(readFileSync(join(home, kept[0]!), 'utf8'), 'not json{');
});

test('a file without the {schema, data} wrapper counts as corrupt', () => {
  const home = tempHome();
  const file = storePath('a.json');
  writeFileSync(file, JSON.stringify({ items: ['raw'] }));
  assert.deepEqual(readStore(file, { schema: 1, empty }), { items: [] });
  assert.equal(readdirSync(home).filter((n) => n.startsWith('a.json.corrupt-')).length, 1);
});

test('an I/O error while reading is thrown, and the file is NOT moved aside as corrupt', () => {
  const home = tempHome();
  const file = storePath('a.json');
  mkdirSync(file); // reading a folder fails with EISDIR, like EMFILE or EACCES would
  assert.throws(() => readStore(file, { schema: 1, empty }), (e: NodeJS.ErrnoException) => e.code === 'EISDIR');
  assert.deepEqual(readdirSync(home), ['a.json']);
});

test('writing undefined is refused (it would save a file that cannot be read back)', () => {
  tempHome();
  assert.throws(() => writeStore(storePath('a.json'), 1, undefined));
  assert.ok(!existsSync(storePath('a.json')));
});
