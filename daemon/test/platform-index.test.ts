import { test } from 'node:test';
import assert from 'node:assert/strict';
import { platform } from '../src/platform/index.ts';

test('each OS gets its keep-awake method', () => {
  assert.equal(platform('mac').awake()?.method, 'pmset');
  assert.equal(platform('linux').awake()?.method, 'systemd-inhibit');
  assert.equal(platform('wsl').awake()?.method, 'powercfg');
  assert.equal(platform('windows').awake()?.method, 'powercfg');
});

test('each OS gets its start-at-login mechanism', () => {
  assert.equal(platform('mac').service().kind, 'launchd');
  assert.match(platform('linux').service().kind, /^(systemd|autostart)$/);
  assert.equal(platform('wsl').service().kind, 'run-key');
  assert.equal(platform('windows').service().kind, 'run-key');
});
