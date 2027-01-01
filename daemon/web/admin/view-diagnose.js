// "Why can't my phone connect?": nine checks in the order a person would try them, and a tenth when the relay is set up.
import { h, clear, clock } from './dom.js';
import { call } from './api.js';
import { card, pill, loadInto } from './ui.js';

const LEVEL = { passed: 'ok', warning: 'warn', problem: 'bad', unknown: 'off' };
const WORD = { passed: 'OK', warning: 'Check', problem: 'Problem', unknown: 'Unknown' };

export function diagnose(root, ctx) {
  const box = h('div');
  const bundleMsg = h('p', { class: 'muted' });
  async function bundle() {
    try {
      const b = await call('POST', '/api/diagnostics/bundle', {});
      const url = URL.createObjectURL(new Blob([JSON.stringify(b, null, 2)], { type: 'application/json' }));
      const a = h('a', { href: url, download: `rc-diagnostics-${new Date().toISOString().slice(0, 16).replace(/[:T]/g, '-')}.json` });
      document.body.append(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 10_000);
      bundleMsg.textContent = 'Saved. Secrets were removed by value and phone addresses shortened, but read the file before you share it.';
    } catch { bundleMsg.textContent = 'Could not make the file.'; }
  }
  clear(root,
    h('div', { class: 'page-head' }, h('h2', null, "Why can't my phone connect?")),
    h('p', { class: 'muted' }, 'These checks run on this computer. They cannot see that the computer is asleep right now (nothing runs then). They can only show earlier sleeps.'),
    box);
  const l = loadInto(box, () => call('GET', '/api/diagnose'), (d, reload) => h('div', null,
    h('div', { class: `problem ${d.cause ? LEVEL[d.cause.status] : 'ok'}` }, h('strong', null, d.headline)),
    h('ol', { class: 'checks' }, ...d.checks.map((c) => h('li', { class: `check ${LEVEL[c.status]}` },
      h('div', { class: 'row' }, h('span', { class: 'num' }, String(c.id)), h('strong', { class: 'grow' }, c.title), pill(LEVEL[c.status], WORD[c.status])),
      h('p', null, c.detail),
      c.fix ? h('p', { class: 'fix' }, c.fix) : null,
      c.goto ? h('button', { class: 'btn', onclick: () => ctx.go(c.goto) }, 'Open') : null))),
    h('div', { class: 'row' }, h('button', { class: 'btn primary', onclick: reload }, 'Run the checks again'), h('button', { class: 'btn', onclick: bundle }, 'Download diagnostics file'), h('span', { class: 'asof' }, `ran at ${clock(d.ranAt)}`)),
    bundleMsg));
  return () => l.stop();
}
