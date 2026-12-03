import { test } from 'node:test';
import assert from 'node:assert/strict';
import { plist, sudoersLine } from '../src/launchd.ts';
import { LAUNCHD_LABEL } from '../src/constants/index.ts';

test('plist runs rc start at login and keeps it alive', () => {
  const x = plist('/opt/node', '/repo/daemon/bin/rc.ts', '/Users/me/.remote-control/daemon.log');
  assert.match(x, new RegExp(`<string>${LAUNCHD_LABEL.replace(/\./g, '\\.')}</string>`));
  assert.match(x, /<string>\/opt\/node<\/string>\s*<string>\/repo\/daemon\/bin\/rc\.ts<\/string>\s*<string>start<\/string>/);
  assert.match(x, /<key>RunAtLoad<\/key>\s*<true\/>/);
  assert.match(x, /<key>KeepAlive<\/key>\s*<true\/>/);
  assert.match(x, /daemon\.log/);
});

test('sudoers line allows only the two pmset commands', () => {
  assert.equal(sudoersLine('rahul'), 'rahul ALL=(root) NOPASSWD: /usr/bin/pmset -a disablesleep 0, /usr/bin/pmset -a disablesleep 1');
});
