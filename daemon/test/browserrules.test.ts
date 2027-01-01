import { test } from 'node:test';
import assert from 'node:assert/strict';
import { stepText, verdict, type Target } from '../src/browser/rules.ts';
import { BROWSER_TOOL } from '../src/browser/tools.ts';

const t = (o: Partial<Target>): Target => ({ tag: 'button', type: 'button', name: '', href: '', secret: false, form: '', method: '', submits: '', card: false, ...o });
const click = (o: Partial<Target>) => verdict('browser_click', { ref: 'e1' }, t(o));

test('buttons that are hard to undo ask first, and only the person pays', () => {
  for (const name of ['Confirm booking', 'Send', 'Delete account', 'Cancel my order', 'Book now']) assert.equal(click({ name }), 'ask', name);
  for (const name of ['Pay ₹499', 'Place your order', 'Buy now', 'Make payment']) assert.equal(click({ name }), 'person', name);
  for (const name of ['Search', 'Next', 'Show more', 'Cancel', 'Bookmarks', 'Payslips']) assert.equal(click({ name }), 'go', name);
});
test('links only open a page, except ones that act on their own', () => {
  const link = (name: string) => click({ tag: 'a', type: '', href: 'https://x.test/', name });
  assert.deepEqual([link('Book tickets'), link('Checkout'), link('Unsubscribe'), link('Delete')], ['go', 'go', 'ask', 'ask']);
  assert.equal(click({ tag: 'a', type: '', href: 'javascript:go()', name: 'Book' }), 'ask');
});
test('Enter counts as pressing the button of its form', () => {
  const field = (o: Partial<Target>) => t({ tag: 'input', type: 'text', name: 'Name', form: 'https://x.test/a', method: 'post', ...o });
  assert.equal(verdict('browser_type', { submit: true }, field({ submits: 'Send request' })), 'ask');
  assert.equal(verdict('browser_type', {}, field({ submits: 'Send request' })), 'go');
  assert.equal(verdict('browser_press', { key: 'Enter' }, field({ submits: 'Pay now' })), 'person');
  assert.equal(verdict('browser_press', { key: 'ArrowDown' }, field({ submits: 'Pay now' })), 'go');
  assert.equal(verdict('browser_type', { submit: true }, field({ submits: 'Submit', method: 'get' })), 'go', 'a search form');
});
test('a form with a card field is for the person, whatever its button says', () => {
  assert.equal(click({ type: 'submit', name: 'Continue', submits: 'Continue', method: 'post', card: true }), 'person');
});
test('a step says where, never what was typed', () => {
  assert.equal(stepText('browser_type', { text: 'my secret' }, t({ tag: 'input', name: 'From' })), 'Filling in “From”');
  assert.equal(stepText('browser_open', { url: 'https://www.irctc.co.in/nget?x=1' }), 'Opening irctc.co.in');
});
test('only rc\'s own browser tools pass without a card', () => {
  assert.ok(BROWSER_TOOL.test('mcp__rc-notes__browser_click'));
  for (const n of ['mcp__other__browser_click', 'Bash mcp__rc-notes__browser_click', 'mcp__rc-notes__design_add']) assert.equal(BROWSER_TOOL.test(n), false, n);
});
