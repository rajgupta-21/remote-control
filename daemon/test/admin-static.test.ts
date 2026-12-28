import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, symlinkSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { createServer } from 'node:http';

import { tempDir } from './helpers.ts';
import { buildStaticMap, serveStatic } from '../src/admin/static.ts';

function dir() {
  const d = tempDir('rc-adm-');
  writeFileSync(join(d, 'index.html'), '<h1>x</h1>');
  writeFileSync(join(d, 'app.js'), 'export {}');
  writeFileSync(join(d, 'app.css'), 'a{}');
  writeFileSync(join(d, 'notes.txt'), 'no');
  writeFileSync(join(d, '.hidden.js'), 'no');
  mkdirSync(join(d, 'sub.js'));
  return d;
}

test('index.html is "/" and the others are under /assets, other types and folders are left out', () => {
  const m = buildStaticMap(dir());
  assert.deepEqual([...m.keys()].sort(), ['/', '/assets/app.css', '/assets/app.js']);
});

test('a symlink is not served', () => {
  const d = dir();
  writeFileSync(join(tempDir('rc-adm-'), 'secret.js'), 'secret');
  symlinkSync('/etc/hostname', join(d, 'link.js'));
  assert.equal(buildStaticMap(d).has('/assets/link.js'), false);
});

async function get(d: string, path: string, method = 'GET') {
  const map = buildStaticMap(d);
  const srv = createServer((req, res) => { if (!serveStatic(d, map, req.url!, req.method!, res, { 'x-test': '1' })) res.writeHead(404).end(); });
  await new Promise<void>((r) => srv.listen(0, '127.0.0.1', () => r()));
  const port = (srv.address() as any).port;
  const out = await new Promise<{ status: number; type: string; body: string; hdr: string }>((resolve) => {
    import('node:http').then(({ request }) => {
      const q = request({ host: '127.0.0.1', port, path, method }, (r) => { let b = ''; r.on('data', (c) => (b += c)); r.on('end', () => resolve({ status: r.statusCode!, type: String(r.headers['content-type']), body: b, hdr: String(r.headers['x-test']) })); });
      q.end();
    });
  });
  srv.close();
  return out;
}

test('files are served with the right type and the given headers', async () => {
  const d = dir();
  const a = await get(d, '/');
  assert.equal(a.status, 200); assert.match(a.type, /text\/html/); assert.equal(a.body, '<h1>x</h1>'); assert.equal(a.hdr, '1');
  assert.match((await get(d, '/assets/app.js')).type, /javascript/);
  assert.match((await get(d, '/assets/app.css')).type, /css/);
});

test('HEAD sends no body', async () => {
  assert.equal((await get(dir(), '/', 'HEAD')).body, '');
});

test('anything not in the map is 404, including traversal strings', async () => {
  const d = dir();
  for (const p of ['/assets/notes.txt', '/assets/../index.html', '/assets/%2e%2e/index.html', '/..%5cindex.html', '/assets/app.js%00', '/assets/', '/assets', '/etc/passwd', '/assets/sub.js', '/APP.JS']) {
    assert.equal((await get(d, p)).status, 404, p);
  }
});
