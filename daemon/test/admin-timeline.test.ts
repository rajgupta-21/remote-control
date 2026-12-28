import test from 'node:test';
import assert from 'node:assert/strict';

import { tempDir } from './helpers.ts';
import { Timeline } from '../src/admin/timeline.ts';

const S = (o: object = {}) => ({ cpu: 10, mem: 40, up: 1 as const, ph: 0, ...o });
const MIN = 60_000, HOUR = 60 * MIN;

test('cells: reachable, tunnel down, and no samples (rc did not run)', () => {
  let t = 100 * HOUR;
  const tl = new Timeline(tempDir('rc-adm-'), () => t);
  t = 100 * HOUR - 3 * HOUR; tl.record(S());
  t = 100 * HOUR - 2 * HOUR; tl.record(S({ up: 0 }));
  t = 100 * HOUR - 1 * HOUR; tl.record(S({ up: 0 })); tl.record(S({ up: 1 }));
  t = 100 * HOUR - 1;
  const c = tl.cells();
  assert.equal(c.length, 48);
  assert.ok(c.includes('m') && c.includes('x') && c.includes('z'));
  assert.equal(c[0], 'z');
});

test('a gap longer than 2.5 minutes is a pause, newest first', () => {
  let t = 1_000_000;
  const tl = new Timeline(tempDir('rc-adm-'), () => t);
  tl.record(S()); t += MIN; tl.record(S()); t += 55 * MIN; tl.record(S()); t += MIN; tl.record(S()); t += 10 * MIN; tl.record(S());
  const p = tl.pauses();
  assert.equal(p.length, 2);
  assert.ok(p[0]!.from > p[1]!.from);
  assert.equal(p[1]!.to - p[1]!.from, 55 * MIN);
});

test('samples older than 24 hours are dropped', () => {
  let t = 0;
  const tl = new Timeline(tempDir('rc-adm-'), () => t);
  tl.record(S());
  t = 25 * HOUR; tl.record(S());
  assert.equal(tl.size(), 1);
});

test('series averages a field per bucket and leaves null where nothing was sampled', () => {
  let t = 24 * HOUR;
  const tl = new Timeline(tempDir('rc-adm-'), () => t);
  t = 24 * HOUR - 30 * MIN; tl.record(S({ cpu: 10 })); tl.record(S({ cpu: 30 }));
  t = 24 * HOUR - 1;
  const s = tl.series('cpu', 24);
  assert.equal(s.length, 24);
  assert.equal(s[23], 20);
  assert.equal(s[0], null);
});

test('it survives a restart, so a stopped rc shows as a gap', () => {
  const home = tempDir('rc-adm-');
  let t = 5 * HOUR;
  const a = new Timeline(home, () => t);
  a.record(S()); a.save();
  t = 8 * HOUR;
  const b = new Timeline(home, () => t);
  b.record(S());
  assert.equal(b.size(), 2);
  assert.equal(b.pauses().length, 1);
});

test('start samples at once and stop saves; the timer never keeps the process alive', () => {
  const tl = new Timeline(tempDir('rc-adm-'));
  let n = 0;
  tl.start(() => { n++; return S(); }, 1_000_000);
  assert.equal(n, 1);
  tl.stop();
  tl.stop();
});
