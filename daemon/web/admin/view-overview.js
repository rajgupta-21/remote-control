// Overview: is everything healthy, and if not, why. Reads the live snapshot, so it updates without a reload.
import { h, clear, span, ago, clock } from './dom.js';
import { store, onChange, call } from './api.js';
import { card, pill, awakeText, tunnelText, batteryText, loadInto, empty, stateLevel, STATE_WORDS } from './ui.js';

function stat(label, level, value, note) {
  return h('div', { class: 'stat' },
    h('div', { class: 'stat-label' }, label),
    h('div', { class: 'stat-value' }, pill(level, value)),
    note ? h('div', { class: 'stat-note' }, note) : null);
}

function problems(s) {
  const out = [];
  const t = tunnelText(s.tunnel);
  if (t.level !== 'ok') out.push({ level: t.level, title: t.title, text: t.text, go: 'connection' });
  const a = awakeText(s.awake);
  if (a.level === 'bad' || a.level === 'warn') out.push({ level: a.level, title: `Keep awake: ${a.title}`, text: a.text, go: 'power' });
  if (s.battery && s.battery.percent <= 20) out.push({ level: s.battery.charging ? 'warn' : 'bad', title: 'Battery is low', text: `${s.battery.percent}%${s.battery.charging ? ', charging' : ' and not charging. Windows sleeps at the critical level, which stops rc.'}`, go: 'power' });
  if (s.guard.alarm) out.push({ level: 'bad', title: 'Many wrong pairing codes', text: `${s.guard.failsLastHour} wrong tries in the last hour. Someone may be guessing.`, go: 'connection' });
  else if (s.guard.blocked > 0) out.push({ level: 'warn', title: 'An address is blocked', text: `${s.guard.blocked} address${s.guard.blocked === 1 ? ' is' : 'es are'} blocked after wrong codes.`, go: 'connection' });
  if (s.lastPhoneHost && s.tunnel.host && s.lastPhoneHost !== s.tunnel.host) out.push({ level: 'warn', title: 'Address changed', text: 'Your phone last connected through a different address. It needs to scan the new code.', go: 'pair' });
  return out;
}

export function overview(root, ctx) {
  const top = h('div', { class: 'problems' });
  const grid = h('div', { class: 'grid' });
  const sessionsBox = h('div');
  const strip = h('div');
  const asof = h('p', { class: 'asof' });
  clear(root,
    h('div', { class: 'page-head' }, h('h2', null, 'Overview'), h('button', { class: 'btn primary', onclick: () => ctx.go('diagnose') }, "Why can't my phone connect?")),
    top, grid, h('div', { class: 'two' }, card('Recent sessions', 'The newest AI sessions on this computer.', sessionsBox), card('Last 24 hours', 'Each block is 30 minutes. Green: phones could connect. Red: rc ran but the tunnel was down. Grey: rc was not running (the computer was asleep or off).', strip)),
    asof);

  function paint() {
    const s = store.snap;
    if (!s) { clear(grid, ...Array.from({ length: 6 }, () => h('div', { class: 'stat skeleton-block' }))); return; }
    const probs = problems(s);
    clear(top, ...(probs.length
      ? probs.map((p) => h('div', { class: `problem ${p.level}` }, h('div', null, h('strong', null, p.title), h('span', null, ' ' + p.text)), h('button', { class: 'btn', onclick: () => ctx.go(p.go) }, 'Open')))
      : [h('div', { class: 'problem ok' }, h('strong', null, 'Everything rc can check looks fine.'))]));
    const t = tunnelText(s.tunnel), a = awakeText(s.awake), b = batteryText(s.battery);
    const stale = s.battery && Date.now() - store.snapAt > 60_000;
    clear(grid,
      stat('rc', 'ok', `Running · v${s.rc.version}`, `Up for ${span(s.rc.uptimeS)}${s.rc.commit ? ` · ${s.rc.commit}` : ''}`),
      stat('Tunnel', t.level, t.title, t.text),
      stat('Keep awake', a.level, a.title, a.text),
      stat('Battery', b.level, b.title, b.text + (stale ? ` (as of ${clock(store.snapAt)})` : '')),
      stat('Phones', s.phones.length ? 'ok' : 'off', s.phones.length ? `${s.phones.length} connected` : 'None connected', s.phones.length ? s.phones.map((p) => p.ip).join(', ') : 'Open the app on your phone to connect.'),
      stat('This computer', 'ok', `${s.computer.name}`, `CPU ${s.stats.cpu}% · memory ${s.stats.mem}% · ${s.computer.os}`));
    clear(sessionsBox, ...(s.sessions.length
      ? s.sessions.map((x) => h('div', { class: 'row' }, pill(stateLevel(x.state), STATE_WORDS[x.state] || x.state), h('span', { class: 'grow ellipsis' }, x.title || '(untitled)'), h('span', { class: 'muted' }, x.cli), h('span', { class: 'muted' }, ago(Date.parse(x.updatedAt), s.now))))
      : [empty('No sessions yet.')]));
    if (s.approvals.length) sessionsBox.append(h('p', { class: 'muted' }, `${s.approvals.length} waiting for your approval on the phone.`));
    asof.textContent = store.link === 'live' ? `Live · updated ${clock(store.snapAt)}` : `Disconnected · last data from ${clock(store.snapAt)}`;
  }
  paint();
  const off = onChange(paint);
  const tl = loadInto(strip, () => call('GET', '/api/timeline'), (d) => {
    const cells = d.cells.split('');
    return h('div', null,
      h('div', { class: 'cells', role: 'img', 'aria-label': 'Availability over the last 24 hours' }, cells.map((c) => h('span', { class: `cell c-${c}` }))),
      h('div', { class: 'cells-axis' }, h('span', null, '24 h ago'), h('span', null, 'now')),
      d.pauses.length ? h('p', { class: 'muted' }, `Last pause: rc did not run from ${clock(d.pauses[0].from)} to ${clock(d.pauses[0].to)}.`) : h('p', { class: 'muted' }, 'rc has not been paused in the last 24 hours.'));
  });
  return () => { off(); tl.stop(); };
}
