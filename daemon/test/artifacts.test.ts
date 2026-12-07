import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { tempHome } from './helpers.ts';
import { needsTailwind, tailwindScript, vendorTailwind } from '../src/vendor.ts';
import { designPrompt } from '../src/artifacts.ts';
import { TAILWIND_CACHE, TAILWIND_URL } from '../src/constants/index.ts';

const b64 = (s: string) => Buffer.from(s).toString('base64');
const text = (s: string) => Buffer.from(s, 'base64').toString('utf8');
const SCRIPT = '/* tailwind */' + 'x'.repeat(60_000);

test('vendoring rewrites the Tailwind CDN tag and adds the local script', () => {
  const html = '<head><script src="https://cdn.tailwindcss.com"></script></head><body class="p-4"></body>';
  const out = vendorTailwind({ 'index.html': b64(html), 'a.png': 'AAAA' }, SCRIPT);
  assert.equal(text(out['index.html']), '<head><script src="_rc/tailwind.js"></script></head><body class="p-4"></body>');
  assert.equal(text(out['_rc/tailwind.js']), SCRIPT);
  assert.equal(out['a.png'], 'AAAA');
});

test('vendoring also handles single quotes, a version path and extra attributes', () => {
  const html = "<script src='https://cdn.tailwindcss.com/3.4.1' defer></script>";
  const out = vendorTailwind({ 'index.html': b64(html) }, SCRIPT);
  assert.equal(text(out['index.html']), "<script src='_rc/tailwind.js' defer></script>");
});

test('a design without Tailwind is returned unchanged', () => {
  const files = { 'index.html': b64('<style>body{}</style>') };
  assert.equal(vendorTailwind(files, SCRIPT), files);
});

test('no script available: files unchanged, the CDN tag stays', () => {
  const files = { 'index.html': b64('<script src="https://cdn.tailwindcss.com"></script>') };
  assert.equal(vendorTailwind(files, null), files);
});

test('tailwindScript downloads once, then reads the cache', async () => {
  const home = tempHome();
  let calls = 0;
  const fetch = (async (url: string) => { calls++; assert.equal(url, TAILWIND_URL); return new Response(SCRIPT); }) as unknown as typeof globalThis.fetch;
  assert.equal(await tailwindScript({ cacheDir: home, fetch }), SCRIPT);
  assert.equal(await tailwindScript({ cacheDir: home, fetch }), SCRIPT);
  assert.equal(calls, 1);
  assert.equal(readFileSync(join(home, TAILWIND_CACHE), 'utf8'), SCRIPT);
});

test('tailwindScript: network failure gives null and caches nothing', async () => {
  const home = tempHome();
  const fetch = (async () => { throw new Error('offline'); }) as unknown as typeof globalThis.fetch;
  assert.equal(await tailwindScript({ cacheDir: home, fetch }), null);
  assert.equal(existsSync(join(home, TAILWIND_CACHE)), false);
});

test('tailwindScript: a tiny or failed reply (error page) is not accepted', async () => {
  const home = tempHome();
  const fetch = (async () => new Response('<html>blocked</html>', { status: 200 })) as unknown as typeof globalThis.fetch;
  assert.equal(await tailwindScript({ cacheDir: home, fetch }), null);
  const fetch404 = (async () => new Response(SCRIPT, { status: 404 })) as unknown as typeof globalThis.fetch;
  assert.equal(await tailwindScript({ cacheDir: home, fetch: fetch404 }), null);
});

// ---- design prompt ----

const promptFor = (device: string) => designPrompt({ request: 'a pricing page', kind: 'landing', dir: '/p/.rc/artifacts/x/v1', cwd: '/p', device, theme: 'dark', variations: 1, tokens: '' });

test('design prompt demands a responsive, desktop-first layout', () => {
  const p = promptFor('desktop');
  for (const s of ['responsive', '640', '768', '1024', '1280', 'no horizontal scrolling at 360px', '44px',
    '<meta name="viewport" content="width=device-width, initial-scale=1">', 'designed first for desktop']) {
    assert.ok(p.includes(s), `prompt is missing: ${s}`);
  }
});

test('design prompt: Tailwind CDN stays the only network resource', () => {
  const p = promptFor('desktop');
  assert.ok(p.includes('https://cdn.tailwindcss.com'));
  assert.ok(/nothing else from the network/.test(p));
});

test('design prompt names the primary device when it is not desktop', () => {
  assert.ok(promptFor('phone').includes('designed first for phone'));
});

// ---- no refetch storms ----

test('needsTailwind is true only for a real CDN script tag', () => {
  assert.equal(needsTailwind({ 'index.html': b64('<script src="https://cdn.tailwindcss.com"></script>') }), true);
  assert.equal(needsTailwind({ 'index.html': b64('<!-- see cdn.tailwindcss.com --><p>docs</p>') }), false);
  assert.equal(needsTailwind({ 'a.css': 'x' }), false);
});

test('concurrent tailwindScript calls share one download', async () => {
  const home = tempHome();
  let calls = 0;
  const fetch = (async () => { calls++; await new Promise((r) => setTimeout(r, 20)); return new Response(SCRIPT); }) as unknown as typeof globalThis.fetch;
  const [a, b] = await Promise.all([tailwindScript({ cacheDir: home, fetch }), tailwindScript({ cacheDir: home, fetch })]);
  assert.equal(a, SCRIPT); assert.equal(b, SCRIPT);
  assert.equal(calls, 1);
});

test('a failed download is not retried for a while', async () => {
  const home = tempHome();
  let calls = 0;
  const fetch = (async () => { calls++; throw new Error('offline'); }) as unknown as typeof globalThis.fetch;
  let now = 1_000;
  const clock = () => now;
  assert.equal(await tailwindScript({ cacheDir: home, fetch, now: clock }), null);
  assert.equal(await tailwindScript({ cacheDir: home, fetch, now: clock }), null);
  assert.equal(calls, 1);
  now += 11 * 60_000;
  await tailwindScript({ cacheDir: home, fetch, now: clock });
  assert.equal(calls, 2);
});

