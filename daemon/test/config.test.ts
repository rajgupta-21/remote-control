import { test } from 'node:test';
import assert from 'node:assert/strict';
import { statSync, existsSync } from 'node:fs';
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
