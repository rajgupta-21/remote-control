import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync, mkdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { parseLsof, parseSs, parseWinNet, guessFramework, DevServerPoller } from '../src/ports.ts';

test('parseLsof dedupes IPv4/IPv6 rows per port', () => {
  const out = `COMMAND     PID  USER   FD   TYPE             DEVICE SIZE/OFF NODE NAME
node      4242 rahul   20u  IPv6 0xf3080d5332969d52      0t0  TCP *:3000 (LISTEN)
node      4242 rahul   21u  IPv4 0xb58be223969dcc7      0t0  TCP 127.0.0.1:3000 (LISTEN)
ControlCe  1177 rahul    9u  IPv4 0xe721fa250333d982      0t0  TCP *:7000 (LISTEN)
`;
  assert.deepEqual(parseLsof(out), [{ port: 3000, pid: 4242, process: 'node' }, { port: 7000, pid: 1177, process: 'ControlCe' }]);
});

test('parseSs reads users:(("name",pid=…))', () => {
  const out = `LISTEN 0      511          0.0.0.0:3000      0.0.0.0:*    users:(("next-server (v1",pid=1234,fd=20))
LISTEN 0      4096            [::]:5173         [::]:*    users:(("node",pid=99,fd=3))
LISTEN 0      4096       127.0.0.53%lo:53        0.0.0.0:*
`;
  assert.deepEqual(parseSs(out), [{ port: 3000, pid: 1234, process: 'next-server (v1' }, { port: 5173, pid: 99, process: 'node' }, { port: 53, pid: 0, process: '' }]);
});

test('parseWinNet takes the PowerShell JSON (object or array)', () => {
  assert.deepEqual(parseWinNet('[{"LocalPort":3000,"OwningProcess":10,"ProcessName":"node"},{"LocalPort":3000,"OwningProcess":10,"ProcessName":"node"}]'), [{ port: 3000, pid: 10, process: 'node' }]);
  assert.deepEqual(parseWinNet('{"LocalPort":8080,"OwningProcess":5,"ProcessName":"java"}'), [{ port: 8080, pid: 5, process: 'java' }]);
  assert.deepEqual(parseWinNet(''), []);
});

test('guessFramework reads dependencies', () => {
  const d = mkdtempSync(join(tmpdir(), 'rc-fw-'));
  writeFileSync(join(d, 'package.json'), JSON.stringify({ dependencies: { next: '15', react: '19' } }));
  assert.equal(guessFramework(d), 'next');
  mkdirSync(join(d, 'web'));
  writeFileSync(join(d, 'web', 'package.json'), JSON.stringify({ devDependencies: { vite: '6' } }));
  assert.equal(guessFramework(join(d, 'web')), 'vite');
  assert.equal(guessFramework(mkdtempSync(join(tmpdir(), 'rc-none-'))), undefined);
});

test('the poller keeps web servers in projects, servers started from our terminals, and dev runtimes that answer HTTP', async () => {
  const proj = mkdtempSync(join(tmpdir(), 'rc-proj-'));
  writeFileSync(join(proj, 'package.json'), JSON.stringify({ dependencies: { next: '15' } }));
  const cwds: Record<number, string> = { 1: proj, 2: '/elsewhere', 3: '/Applications', 4: '/tmp/x', 5: proj };
  const parents: Record<number, number> = { 2: 50, 50: 777 };
  const p = new DevServerPoller({
    list: async () => [{ port: 3000, pid: 1, process: 'node' }, { port: 5173, pid: 2, process: 'node' }, { port: 7000, pid: 3, process: 'ControlCe' }, { port: 9999, pid: 4, process: 'python3' }, { port: 5037, pid: 5, process: 'adb' }, { port: 7420, pid: process.pid, process: 'node' }],
    cwdOf: async (pid) => cwds[pid],
    parentOf: async (pid) => parents[pid],
    projects: () => [proj], terminalPids: () => [777],
    probe: async (port) => port === 3000 || port === 9999,
  });
  await p.poll();
  assert.deepEqual(p.current.map((s) => [s.port, s.framework ?? null, s.fromTerminal]), [[3000, 'next', false], [5173, null, true], [9999, null, false]]);
});

test('fix: DEV_RUNTIME needs a whole word (Google… is not go)', async () => {
  const p = new DevServerPoller({ list: async () => [{ port: 8888, pid: 9, process: 'GoogleUpdater' }], cwdOf: async () => '/x', parentOf: async () => undefined, projects: () => [], terminalPids: () => [], probe: async () => true });
  await p.poll();
  assert.deepEqual(p.current, []);
});

test('a broken lister yields no servers and logs once', async () => {
  const logs: string[] = [];
  const p = new DevServerPoller({ list: async () => { throw new Error('lsof: not found'); }, cwdOf: async () => undefined, parentOf: async () => undefined, projects: () => [], terminalPids: () => [], log: (m) => logs.push(m) });
  await p.poll(); await p.poll();
  assert.deepEqual(p.current, []);
  assert.equal(logs.length, 1);
});
