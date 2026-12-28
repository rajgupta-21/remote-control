// Logs: the end of daemon.log with a plain text filter. Read-only, bounded by the daemon (no file or path is ever sent).
import { h, clear } from './dom.js';
import { call } from './api.js';
import { card, empty, errorBox, skeleton } from './ui.js';

export function logs(root) {
  const out = h('div', { class: 'log', role: 'log' });
  const note = h('p', { class: 'muted' });
  const input = h('input', { type: 'search', class: 'input', placeholder: 'Filter text, for example: tunnel', 'aria-label': 'Filter the log' });
  const count = h('select', { class: 'input', 'aria-label': 'Lines' }, ...[100, 200, 500, 1000].map((n) => h('option', { value: String(n), selected: n === 200 ? '' : null }, `${n} lines`)));
  const onlyRc = h('input', { type: 'checkbox', id: 'only-rc' });
  let seq = 0;

  async function load() {
    const mine = ++seq;
    clear(out, skeleton(4));
    try {
      const q = new URLSearchParams({ lines: count.value, q: input.value });
      const d = await call('GET', `/api/logs?${q}`);
      if (mine !== seq) return;
      const lines = onlyRc.checked ? d.lines.filter((l) => l.source === 'rc') : d.lines;
      clear(out, ...(d.missing ? [empty('There is no log file yet.')] : lines.length ? lines.map((l) => h('div', { class: `log-line ${l.source}` }, l.text)) : [empty('No lines match.')]));
      note.textContent = d.truncated ? 'Showing the end of the log (the last 256 KB were read).' : 'Showing the whole log.';
      out.scrollTop = out.scrollHeight;
    } catch (e) { if (mine === seq) clear(out, errorBox(e, load)); }
  }
  let t = null;
  input.addEventListener('input', () => { clearTimeout(t); t = setTimeout(load, 300); });
  count.addEventListener('change', load);
  onlyRc.addEventListener('change', load);
  clear(root,
    h('div', { class: 'page-head' }, h('h2', null, 'Logs')),
    card('daemon.log', 'The daemon has no log levels, so there is only a text filter. Lines starting with [rc] come from rc; the rest come from cloudflared and other programs.',
      h('div', { class: 'row' }, input, count, h('label', { class: 'switch' }, onlyRc, h('span', null, 'Only rc lines')), h('button', { class: 'btn', onclick: load }, 'Refresh')),
      note, out));
  void load();
  return () => { clearTimeout(t); seq++; };
}
