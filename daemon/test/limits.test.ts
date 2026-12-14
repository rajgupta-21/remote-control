import { test } from 'node:test';
import assert from 'node:assert/strict';
import { classifyLimit, limitFromUpdate } from '../src/limits.ts';

const err = (message: string, data?: unknown) => Object.assign(new Error(message), { data });

test('claude: rate_limit rejected with resetsAt is a limit (reset in ms)', () => {
  const hit = classifyLimit('claude', err("Internal error: You've hit your limit · resets 3pm", { errorKind: 'rate_limit', rateLimit: { status: 'rejected', resetsAt: 1796682000, rateLimitType: 'five_hour' } }));
  assert.deepEqual(hit, { cli: 'claude', message: "You've hit your limit · resets 3pm", resetsAt: 1796682000_000 });
});

test('claude: a known limit text alone is a limit (no reset time)', () => {
  assert.deepEqual(classifyLimit('claude', err("You're out of extra usage")), { cli: 'claude', message: "You're out of extra usage" });
  assert.ok(classifyLimit('claude', err('Internal error: Your org is out of usage · contact your admin', { errorKind: 'billing_error' })));
});

test('claude: throttling, login, crashes and other errors are not limits', () => {
  assert.equal(classifyLimit('claude', err('Internal error: API Error: 429', { errorKind: 'rate_limit', rateLimit: { status: 'allowed', resetsAt: 1 } })), null);
  assert.equal(classifyLimit('claude', err('Internal error', { errorKind: 'rate_limit' })), null);
  assert.equal(classifyLimit('claude', err('Authentication required', { errorKind: 'authentication_failed' })), null);
  assert.equal(classifyLimit('claude', err('agent exited with code 1')), null);
  assert.equal(classifyLimit('claude', err('Please run /login')), null);
  assert.equal(classifyLimit('claude', null), null);
});

test('kiro (unverified patterns): monthly limit yes, throttling no', () => {
  assert.ok(classifyLimit('kiro', err('The monthly usage limit has been reached')));
  assert.equal(classifyLimit('kiro', err('Too many requests have been sent recently, please wait and try again later')), null);
  assert.equal(classifyLimit('kiro', err("You've hit your limit")), null, 'Claude texts are not Kiro limits');
  const up = (message: string) => ({ sessionUpdate: 'session_info_update', _meta: { kiro: { kind: 'display_error', message, errorType: 'x' } } });
  assert.ok(limitFromUpdate('kiro', up('The monthly usage limit has been reached')));
  assert.equal(limitFromUpdate('kiro', up('MCP server "penpot" failed to connect: fetch failed')), null);
  assert.equal(limitFromUpdate('claude', up('The monthly usage limit has been reached')), null);
});
