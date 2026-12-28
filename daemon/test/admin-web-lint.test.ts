import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';

import { DAEMON_DIR } from '../src/version.ts';

// Everything the portal shows includes text an agent or a repository wrote, so nothing may turn text into markup or code.
const DIR = join(DAEMON_DIR, 'web', 'admin');
const FORBIDDEN = [/innerHTML/, /outerHTML/, /insertAdjacentHTML/, /document\.write/, /\beval\s*\(/, /new\s+Function/, /set(Timeout|Interval)\s*\(\s*['"`]/, /\bsrcdoc\b/, /createContextualFragment/, /DOMParser/];

test('the portal files never build markup from strings', () => {
  const files = readdirSync(DIR).filter((f) => /\.(js|html|css)$/.test(f));
  assert.ok(files.includes('index.html') && files.includes('app.js'), 'the portal files are there');
  for (const f of files) {
    const text = readFileSync(join(DIR, f), 'utf8');
    for (const re of FORBIDDEN) assert.doesNotMatch(text, re, `${f} uses ${re}`);
  }
});

test('the page has no inline script, inline style or external address (the CSP forbids them)', () => {
  const html = readFileSync(join(DIR, 'index.html'), 'utf8');
  assert.doesNotMatch(html, /<script(?![^>]*\bsrc=)/i);
  assert.doesNotMatch(html, /\sstyle=|<style/i);
  assert.doesNotMatch(html, /(src|href)=["']https?:/i);
  for (const f of readdirSync(DIR).filter((x) => x.endsWith('.js'))) {
    assert.doesNotMatch(readFileSync(join(DIR, f), 'utf8'), /\.setAttribute\(\s*['"]style['"]|https?:\/\/(?!www\.w3\.org)/, `${f} has an inline style or an external address`);
  }
});
