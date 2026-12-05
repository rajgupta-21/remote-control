import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { until } from './helpers.ts';
import { supervise } from '../src/supervise.ts';

function fakeSpawn() {
  const kids: any[] = [];
  const spawn = ((cmd: string, args: string[]) => {
    const p: any = new EventEmitter();
    p.args = [cmd, ...args];
    p.at = Date.now();
    p.killed = false;
    p.kill = () => { p.killed = true; p.emit('exit', null); };
    kids.push(p);
    return p;
  }) as any;
  return { kids, spawn };
}

test('starts every child and restarts one that exits, backing off on quick repeats', async () => {
  const { kids, spawn } = fakeSpawn();
  const s = supervise([{ name: 'daemon', args: ['start'] }, { name: 'tunnel', args: ['tunnel'] }], spawn, { backoff: [20, 80, 200], stableMs: 10_000, node: '/n', rc: '/rc.ts' });
  assert.deepEqual(kids.map((k) => k.args), [['/n', '/rc.ts', 'start'], ['/n', '/rc.ts', 'tunnel']]);
  const t0 = Date.now();
  kids[1].emit('exit', 1);
  await until(() => kids.length === 3);
  assert.ok(Date.now() - t0 >= 15);
  assert.deepEqual(kids[2].args, ['/n', '/rc.ts', 'tunnel']);
  const t1 = Date.now();
  kids[2].emit('exit', 1);
  await until(() => kids.length === 4);
  assert.ok(Date.now() - t1 >= 70, 'second quick exit waits the second backoff step');
  s.stop();
});

test('stop kills children and does not restart them', async () => {
  const { kids, spawn } = fakeSpawn();
  const s = supervise([{ name: 'daemon', args: ['start'] }], spawn, { backoff: [10], stableMs: 1000, node: '/n', rc: '/rc.ts' });
  s.stop();
  assert.equal(kids[0].killed, true);
  await new Promise((r) => setTimeout(r, 40));
  assert.equal(kids.length, 1);
});
