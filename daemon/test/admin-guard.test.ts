import test from 'node:test';
import assert from 'node:assert/strict';

import { checkLocal, originOk, rawHeaderValues, type GuardReq } from '../src/admin/guard.ts';

const P = 7422;

function req(o: { src?: string | undefined; host?: string | string[] | null; extra?: [string, string][]; url?: string } = {}): GuardReq {
  const raw: string[] = [];
  const hosts = o.host === null ? [] : Array.isArray(o.host) ? o.host : [o.host ?? `localhost:${P}`];
  for (const h of hosts) raw.push('Host', h);
  for (const [k, v] of o.extra ?? []) raw.push(k, v);
  return { url: 'url' in o ? o.url : '/', socket: { remoteAddress: 'src' in o ? o.src : '127.0.0.1' }, rawHeaders: raw };
}

const allowed = (r: GuardReq) => checkLocal(r, P).ok;

test('a normal browser on this computer is allowed', () => {
  assert.equal(allowed(req()), true);
  assert.equal(allowed(req({ host: `127.0.0.1:${P}` })), true);
  assert.equal(allowed(req({ host: `LOCALHOST:${P}` })), true);
  assert.equal(allowed(req({ src: '::ffff:127.0.0.1' })), true);
});

test('the allowed result carries the path from requestPath', () => {
  assert.deepEqual(checkLocal(req({ url: '/api/overview?x=1' }), P), { ok: true, path: '/api/overview' });
});

test('a real tunnel request is blocked', () => {
  assert.equal(allowed(req({ host: 'x.trycloudflare.com', extra: [['CF-Connecting-IP', '8.8.8.8']] })), false);
});

test('a proxy header alone blocks, whatever its value, case or count', () => {
  for (const [k, v] of [['CF-Connecting-IP', '8.8.8.8'], ['cf-connecting-ip', ''], ['Cf-Connecting-Ip', '   '], ['CF-RAY', 'abc'], ['X-Forwarded-For', '1.2.3.4'],
    ['x-forwarded-host', 'evil'], ['x-forwarded-proto', 'https'], ['Forwarded', 'for=1.2.3.4'], ['True-Client-IP', '1.1.1.1'], ['CDN-Loop', 'cloudflare'], ['Via', '1.1 proxy'],
    ['CF-Visitor', '{}'], ['CF-IPCountry', 'IN']] as [string, string][]) {
    assert.equal(allowed(req({ extra: [[k, v]] })), false, k);
  }
  assert.equal(allowed(req({ extra: [['CF-Connecting-IP', '1.1.1.1'], ['CF-Connecting-IP', '2.2.2.2']] })), false);
});

test('a tunnel Host without any proxy header is still blocked', () => {
  assert.equal(allowed(req({ host: 'x.trycloudflare.com' })), false);
});

test('DNS-rebinding and wrong-port Host values are blocked', () => {
  for (const h of ['evil.com:7422', '127.0.0.1.nip.io:7422', 'localhost:3000', 'localhost', 'localhost:7420', '127.0.0.1', '', ' ']) {
    assert.equal(allowed(req({ host: h })), false, JSON.stringify(h));
  }
});

test('a missing or repeated Host header is blocked', () => {
  assert.equal(allowed(req({ host: null })), false);
  assert.equal(allowed(req({ host: [`localhost:${P}`, `localhost:${P}`] })), false);
  assert.equal(allowed(req({ host: [`localhost:${P}`, 'evil.com'] })), false);
});

test('Host tricks are blocked', () => {
  for (const h of [`localhost:${P}@evil.com`, `localhost:${P}.evil.com`, `evillocalhost:${P}`, `localhost.:${P}`, `[::1]:${P}`, `127.0.0.2:${P}`, `2130706433:${P}`, `localhost:${P}/x`, `localhost:${P} evil`]) {
    assert.equal(allowed(req({ host: h })), false, h);
  }
});

test('a source that is not 127.0.0.1 is blocked, and a missing source does not throw', () => {
  for (const src of ['10.0.0.5', '172.20.0.1', '::ffff:10.0.0.5', '::1', '127.0.0.2', '127.0.0.1.evil', '', undefined]) {
    assert.equal(allowed(req({ src })), false, String(src));
  }
});

test('an absolute-form request line and odd paths are blocked', () => {
  for (const url of ['http://localhost:7422/', '//x/', '//[', '/api%2Fx', '/api/../..', '/../healthz', '\\x', undefined as unknown as string]) {
    assert.equal(allowed(req({ url })), false, String(url));
  }
});

test('every refusal is the same shape, with nothing that says why', () => {
  const a = checkLocal(req({ src: '10.0.0.5' }), P);
  const b = checkLocal(req({ host: 'evil.com' }), P);
  const c = checkLocal(req({ extra: [['via', 'x']] }), P);
  assert.deepEqual(a, { ok: false });
  assert.deepEqual(b, { ok: false });
  assert.deepEqual(c, { ok: false });
});

test('a test server on port 0 uses its real port', () => {
  assert.equal(checkLocal(req({ host: 'localhost:51234' }), 51234).ok, true);
  assert.equal(checkLocal(req({ host: 'localhost:7422' }), 51234).ok, false);
});

test('originOk needs scheme, host and the real port', () => {
  assert.equal(originOk(`http://localhost:${P}`, P), true);
  assert.equal(originOk(`http://127.0.0.1:${P}`, P), true);
  for (const o of [undefined, '', 'null', 'https://localhost:7422', 'http://localhost:7420', 'http://evil.com', 'http://localhost:7422.evil.com', 'http://localhost:7422/']) {
    assert.equal(originOk(o, P), false, String(o));
  }
});

test('rawHeaderValues finds every copy in any case', () => {
  assert.deepEqual(rawHeaderValues(['Host', 'a', 'host', 'b', 'X', 'c'], 'host'), ['a', 'b']);
});
