import { test } from 'node:test';
import assert from 'node:assert/strict';
import { Once } from '../src/once.ts';
import { REQUEST_ID_KEEP_MS } from '../src/constants/index.ts';

test('a repeated id gets the first answer, also while it is still running', async () => {
  let runs = 0;
  const o = new Once(), act = async () => { runs++; await new Promise((r) => setTimeout(r, 5)); return { n: runs }; };
  const [a, b] = await Promise.all([o.run('x', act), o.run('x', act)]);
  assert.deepEqual([a, b, await o.run('x', act)], [{ n: 1 }, { n: 1 }, { n: 1 }]);
  await o.run('y', act);
  assert.equal(runs, 2);
});
test('no id always runs, a failure can be tried again, an old id is forgotten', async () => {
  let t = 0, runs = 0;
  const o = new Once(() => t), act = async () => ++runs;
  await o.run(undefined, act); await o.run(undefined, act);
  assert.equal(runs, 2);
  await assert.rejects(o.run('f', async () => { throw new Error('no'); }));
  assert.equal(await o.run('f', act), 3);
  t = REQUEST_ID_KEEP_MS + 1;
  assert.equal(await o.run('f', act), 4);
});
