import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fuzzyScore, grep, listProjectFiles, searchFiles } from '../src/search.ts';
import { whichBin } from '../src/tunnel.ts';

function project(): string {
  const d = mkdtempSync(join(tmpdir(), 'rc-search-'));
  execFileSync('git', ['init', '-q', '-b', 'main'], { cwd: d });
  mkdirSync(join(d, 'src/lib'), { recursive: true });
  mkdirSync(join(d, 'dist'));
  mkdirSync(join(d, 'node_modules/x'), { recursive: true });
  writeFileSync(join(d, '.gitignore'), 'dist/\nnode_modules/\n');
  writeFileSync(join(d, 'src/lib/cart.ts'), 'export function calcTotal() {}\n');
  writeFileSync(join(d, 'src/checkout.ts'), 'import { calcTotal } from "./lib/cart";\ncalcTotal();\n');
  writeFileSync(join(d, 'dist/bundle.js'), 'calcTotal()\n');
  writeFileSync(join(d, 'node_modules/x/i.js'), 'calcTotal()\n');
  writeFileSync(join(d, 'logo.png'), Buffer.from([0x89, 0x50, 0, 0, 0x63, 0x61, 0x6c, 0x63]));
  writeFileSync(join(d, 'big.txt'), 'calcTotal\n'.repeat(220_000));
  return d;
}

test('project files respect .gitignore', async () => {
  const files = await listProjectFiles(project());
  assert.ok(files.includes('src/lib/cart.ts'));
  assert.ok(!files.some((f) => f.startsWith('dist/') || f.startsWith('node_modules/')));
});

test('fuzzy score prefers basename matches and shorter paths', () => {
  assert.ok(fuzzyScore('src/lib/cart.ts', 'cart')! > fuzzyScore('src/cartography/x.ts', 'cart')!);
  assert.equal(fuzzyScore('src/lib/cart.ts', 'zzz'), null);
  assert.ok(fuzzyScore('src/lib/cart.ts', 'slc') !== null);
});

test('searchFiles returns the best matches first', async () => {
  const r = await searchFiles(project(), 'cart');
  assert.equal(r[0].path, 'src/lib/cart.ts');
});

for (const mode of ['rg', 'node'] as const) {
  test(`grep (${mode}) finds matches with line numbers, skips ignored, binary and huge files`, async (t) => {
    const rg = mode === 'rg' ? whichBin('rg') : null;
    if (mode === 'rg' && !rg) return t.skip('rg not installed');
    const r = await grep(project(), 'calcTotal', {}, rg);
    const where = r.matches.map((m) => `${m.path}:${m.line}`).sort();
    assert.deepEqual(where, ['src/checkout.ts:1', 'src/checkout.ts:2', 'src/lib/cart.ts:1']);
    assert.equal(r.truncated, false);
  });

  test(`grep (${mode}) stops at 200 matches`, async (t) => {
    const rg = mode === 'rg' ? whichBin('rg') : null;
    if (mode === 'rg' && !rg) return t.skip('rg not installed');
    const d = project();
    for (let i = 0; i < 30; i++) writeFileSync(join(d, `src/m${i}.ts`), 'hit\n'.repeat(10));
    const r = await grep(d, 'hit', {}, rg);
    assert.equal(r.matches.length, 200);
    assert.equal(r.truncated, true);
  });
}

test('a broken regex is a bad request, not a crash', async () => {
  await assert.rejects(grep(project(), '([', { regex: true }, null), /not a valid regular expression/);
});

test('the built-in grep keeps the daemon responsive while it scans', async () => {
  const d = mkdtempSync(join(tmpdir(), 'rc-grep-busy-'));
  const body = 'nothing to see here, just a long line of filler text\n'.repeat(15000);
  for (let i = 0; i < 100; i++) writeFileSync(join(d, `f${i}.txt`), body);
  let fired = false;
  setTimeout(() => { fired = true; }, 20);
  await grep(d, 'needle', {}, null);
  assert.ok(fired, 'a 20 ms timer could not run while the scan was going: the event loop was blocked');
});
