import { test } from 'node:test';
import assert from 'node:assert/strict';
import { detectOs } from '../src/platform/os.ts';

const no = () => false;

test('darwin is mac, win32 is windows', () => {
  assert.equal(detectOs('darwin', {}, no), 'mac');
  assert.equal(detectOs('win32', {}, no), 'windows');
});

test('linux with WSL_DISTRO_NAME is wsl', () => {
  assert.equal(detectOs('linux', { WSL_DISTRO_NAME: 'Ubuntu' }, no), 'wsl');
});

test('linux with WSL interop present is wsl', () => {
  assert.equal(detectOs('linux', {}, (p) => p === '/proc/sys/fs/binfmt_misc/WSLInterop'), 'wsl');
});

test('plain linux is linux', () => {
  assert.equal(detectOs('linux', {}, no), 'linux');
});
