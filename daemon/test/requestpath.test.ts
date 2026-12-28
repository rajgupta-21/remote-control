import test from 'node:test';
import assert from 'node:assert/strict';

import { requestPath, REQUEST_TARGET_MAX } from '../src/requestpath.ts';

const p = (url: unknown) => requestPath({ url: url as string });

test('an ordinary path is returned without the query', () => {
  assert.equal(p('/healthz'), '/healthz');
  assert.equal(p('/v1'), '/v1');
  assert.equal(p('/api/overview?x=1#frag'), '/api/overview');
  assert.equal(p('/'), '/');
});

test('a hook path with a uuid passes', () => {
  assert.equal(p('/hook/123e4567-e89b-12d3-a456-426614174000'), '/hook/123e4567-e89b-12d3-a456-426614174000');
});

test('targets that made new URL throw return null instead of throwing', () => {
  for (const bad of ['//[', 'http://[', '//', '//%zz/', '/%', '/%zz', '//evil/admin', 'http://evil/admin', '*', '', undefined, null, 5]) {
    assert.equal(p(bad), null, String(bad));
  }
});

test('backslashes, control characters and NUL are refused', () => {
  for (const bad of ['\\..\\v1', '/a\\b', '/a\u0000b', '/a\nb', '/a\tb', '/a\u007fb', '/a%00b', '/a%0Ab%00']) {
    assert.equal(p(bad), null, JSON.stringify(bad));
  }
});

test('encoded slashes and dot segments are refused', () => {
  for (const bad of ['/a%2fb', '/a%2Fb', '/a%5cb', '/%2e%2e/v1', '/a/../b', '/a/./b', '/..', '/api/../..', '/%2e%2e%2fv1']) {
    assert.equal(p(bad), null, bad);
  }
});

test('a path is never decoded a second time', () => {
  // "%2561" is the text "%61", not "a"
  assert.equal(p('/%2561dmin'), '/%2561dmin');
});

test('case and odd separators are kept as they are, so a route table never sees a different path', () => {
  assert.equal(p('/Admin'), '/Admin');
  assert.equal(p('/admin;x'), '/admin;x');
  assert.equal(p('/%61dmin'), '/%61dmin');
});

test('an over-long target is refused', () => {
  assert.equal(p('/' + 'a'.repeat(REQUEST_TARGET_MAX)), null);
  assert.equal(p('/' + 'a'.repeat(REQUEST_TARGET_MAX - 1)), '/' + 'a'.repeat(REQUEST_TARGET_MAX - 1));
});

test('a bad percent sequence in the query only does not matter', () => {
  assert.equal(p('/v1?x=%zz'), '/v1');
});
