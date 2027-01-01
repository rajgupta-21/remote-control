import { test } from 'node:test';
import assert from 'node:assert/strict';
import { chmodSync, existsSync, mkdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { tempDir } from './helpers.ts';
import { deployedUrl, loadRelay, removeRelay, saveRelay, setupRelay } from '../src/relaysetup.ts';

const r = { url: 'https://rc-relay.someone.workers.dev', key: 'a'.repeat(64) };

test('the relay setting is saved for the owner only, and removed', () => {
  const home = tempDir('rc-relayset-');
  assert.equal(loadRelay(home), null);
  saveRelay(home, r);
  assert.deepEqual(loadRelay(home), r);
  if (process.platform !== 'win32') assert.equal(statSync(join(home, 'relay.json')).mode & 0o777, 0o600);
  assert.equal(removeRelay(home), true);
  assert.equal(removeRelay(home), false);
});

test('a broken file, plain http or a short key is not used', (t) => {
  t.mock.method(console, 'error', () => {});
  const home = tempDir('rc-relayset-');
  for (const bad of ['{', JSON.stringify({ ...r, url: 'http://relay.example.com' }), JSON.stringify({ ...r, key: 'short' }), JSON.stringify({ ...r, url: 'https://x.dev/path' })]) {
    writeFileSync(join(home, 'relay.json'), bad);
    assert.equal(loadRelay(home), null, bad);
  }
});

test('the address comes from the deploy line wrangler writes', () => {
  const out = ['{"type":"wrangler-session","version":1}', JSON.stringify({ type: 'deploy', version: 1, targets: ['https://rc-relay.someone.workers.dev'] }), ''].join('\n');
  assert.equal(deployedUrl(out), r.url);
  assert.equal(deployedUrl('not json\n{"type":"deploy","targets":[]}'), null);
});

test('setup deploys, sends the key through stdin and saves only a relay that answers', { skip: process.platform === 'win32' }, async (t) => {
  t.mock.method(console, 'log', () => {}); t.mock.method(console, 'error', () => {}); t.mock.method(process.stdout, 'write', () => true);
  const home = tempDir('rc-relayset-'), bin = tempDir('rc-fakebin-'), code = tempDir('rc-relaycode-');
  writeFileSync(join(code, 'wrangler.jsonc'), '{}');
  // a stand-in for npx: writes down what it was asked and answers like wrangler
  writeFileSync(join(bin, 'npx'), `#!/bin/sh\necho "$@" >> ${bin}/calls\ncase "$3" in deploy) echo '${JSON.stringify({ type: 'deploy', targets: [r.url] })}' >> "$WRANGLER_OUTPUT_FILE_PATH";; secret) cat > ${bin}/stdin;; esac\n`);
  chmodSync(join(bin, 'npx'), 0o755);
  const path = process.env.PATH;
  process.env.PATH = `${bin}:${path}`;
  t.after(() => { process.env.PATH = path; });
  t.mock.method(globalThis, 'fetch', async (_u: string, o: any) => {
    assert.equal(o.headers.authorization, `Bearer ${readFileSync(join(bin, 'stdin'), 'utf8')}`);
    return Response.json({ computer: false, phones: 0 });
  });
  assert.equal(await setupRelay(home, 'ab'.repeat(32), code), true);
  const saved = loadRelay(home)!;
  assert.equal(saved.url, r.url);
  assert.equal(readFileSync(join(bin, 'stdin'), 'utf8'), saved.key);
  assert.doesNotMatch(readFileSync(join(bin, 'calls'), 'utf8'), new RegExp(saved.key), 'the key is not on the command line');
  assert.equal(await setupRelay(home, 'ab'.repeat(32), code), true);
  assert.equal(loadRelay(home)!.key, saved.key, 'running it again keeps the key, so paired phones keep working');
  mkdirSync(join(home, 'x'));
  assert.equal(await setupRelay(home, 'ab'.repeat(32), join(home, 'x')), false);
  assert.ok(existsSync(join(home, 'relay.json')));
});
