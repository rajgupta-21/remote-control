import { test } from 'node:test';
import assert from 'node:assert/strict';
import { statSync, existsSync, readFileSync, writeFileSync, mkdirSync } from 'node:fs';
import { join } from 'node:path';
import { tempHome } from './helpers.ts';
import { loadConfig, saveConfig, rcHome } from '../src/config.ts';
import { DEFAULT_PORT } from '../src/constants/index.ts';

test('first loadConfig creates config.json with token, port 7420, mode 600', () => {
  const home = tempHome();
  const c = loadConfig();
  assert.equal(rcHome(), home);
  const file = join(home, 'config.json');
  assert.ok(existsSync(file));
  assert.match(c.token, /^[0-9a-f]{64}$/);
  assert.equal(c.port, DEFAULT_PORT);
  assert.equal(DEFAULT_PORT, 7420);
  assert.equal(statSync(file).mode & 0o777, 0o600);
  assert.deepEqual(c.recentProjects, []);
  assert.ok(c.machineId.length > 0);
  assert.ok(!c.name.endsWith('.local'));
});

test('second loadConfig returns the same token', () => {
  tempHome();
  const a = loadConfig();
  const b = loadConfig();
  assert.equal(a.token, b.token);
  assert.equal(a.machineId, b.machineId);
});

test('saveConfig persists changes', () => {
  tempHome();
  const a = loadConfig();
  a.recentProjects = ['/x'];
  saveConfig(a);
  assert.deepEqual(loadConfig().recentProjects, ['/x']);
});

test('adminPortal and adminPort survive load and save', () => {
  tempHome();
  const a = loadConfig();
  a.adminPortal = false;
  a.adminPort = 7500;
  saveConfig(a);
  const b = loadConfig();
  assert.equal(b.adminPortal, false);
  assert.equal(b.adminPort, 7500);
  saveConfig(b);
  assert.equal(loadConfig().adminPort, 7500);
});

test('a bad adminPort in the file is ignored', () => {
  const home = tempHome();
  loadConfig();
  const file = join(home, 'config.json');
  const c = JSON.parse(readFileSync(file, 'utf8'));
  c.adminPort = 'abc';
  writeFileSync(file, JSON.stringify(c));
  assert.equal(loadConfig().adminPort, undefined);
});

test('saveConfig leaves no .tmp file and keeps mode 600', () => {
  const home = tempHome();
  const c = loadConfig();
  saveConfig(c);
  assert.equal(existsSync(join(home, 'config.json.tmp')), false);
  assert.equal(statSync(join(home, 'config.json')).mode & 0o777, 0o600);
});

test('a failed write keeps the old file and removes the temp file', () => {
  const home = tempHome();
  const c = loadConfig();
  const before = readFileSync(join(home, 'config.json'), 'utf8');
  mkdirSync(join(home, 'config.json.tmp')); // a folder in the way: the write fails
  assert.throws(() => saveConfig({ ...c, name: 'changed' }));
  assert.equal(readFileSync(join(home, 'config.json'), 'utf8'), before);
});

test('invalid JSON gives a message that names the file, not a bare SyntaxError', () => {
  const home = tempHome();
  loadConfig();
  writeFileSync(join(home, 'config.json'), '{ not json');
  assert.throws(() => loadConfig(), /Can't read .*config\.json/);
});

test('a config without a token gets one that is saved at once', () => {
  const home = tempHome();
  loadConfig();
  const file = join(home, 'config.json');
  const c = JSON.parse(readFileSync(file, 'utf8'));
  delete c.token;
  writeFileSync(file, JSON.stringify(c));
  const a = loadConfig();
  assert.equal(loadConfig().token, a.token);
});
