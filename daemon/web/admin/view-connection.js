// Connection: connected phones, tunnel address history, failed attempts.
import { h, clear, ago, dayTime, clock } from './dom.js';
import { store, onChange, call } from './api.js';
import { card, pill, empty, loadInto, tunnelText } from './ui.js';

export function connection(root) {
  const phones = h('div');
  const tunnelBox = h('div');
  const addrBox = h('div');
  const secBox = h('div');
  const probeBox = h('div');

  function paintPhones() {
    const s = store.snap;
    if (!s) return clear(phones, h('div', { class: 'skeleton-block' }));
    clear(phones, ...(s.phones.length
      ? s.phones.map((p) => h('div', { class: 'row' }, pill('ok', 'Connected'), h('span', { class: 'grow' }, p.ip), h('span', { class: 'muted' }, `since ${dayTime(p.since)}`), h('span', { class: 'muted' }, `last seen ${ago(p.lastSeen, s.now)}`)))
      : [empty('No phone is connected right now. A phone that was paired earlier connects by itself when its app is open and the computer is awake.')]));
    const t = tunnelText(s.tunnel);
    clear(tunnelBox, h('div', { class: 'row' }, pill(t.level, t.title), h('span', { class: 'grow ellipsis' }, s.tunnel.url || 'no address'), h('span', { class: 'muted' }, t.level === 'ok' ? '' : t.text)));
  }
  paintPhones();
  const off = onChange(paintPhones);

  const addr = loadInto(addrBox, () => call('GET', '/api/tunnel'), (d) => h('div', null,
    d.corrupt ? h('p', { class: 'problem warn' }, 'The address history file could not be read. The current address is still shown.') : null,
    ...(d.addresses.length
      ? d.addresses.map((a, i) => h('div', { class: 'row' }, pill(i === 0 ? (a.everHealthy ? 'ok' : 'warn') : 'off', i === 0 ? 'Current' : 'Earlier'), h('span', { class: 'grow ellipsis' }, a.host), h('span', { class: 'muted' }, `${dayTime(a.firstSeen)} to ${dayTime(a.lastSeen)}`), a.everHealthy ? null : h('span', { class: 'muted' }, 'never reachable')))
      : [empty(`History starts ${dayTime(d.since)}. No address has been recorded yet.`)]),
    d.lastPhone ? h('p', { class: 'muted' }, `A phone last connected through ${d.lastPhone.host} at ${dayTime(d.lastPhone.at)}.`) : h('p', { class: 'muted' }, 'No phone has connected through the tunnel since rc started recording.')));

  const sec = loadInto(secBox, () => call('GET', '/api/security'), (d, reload, at) => h('div', null,
    h('div', { class: 'row' }, pill(d.alarm ? 'bad' : d.failsLastHour ? 'warn' : 'ok', d.alarm ? 'Alarm' : d.failsLastHour ? 'Some wrong tries' : 'No wrong tries'), h('span', { class: 'grow' }, `${d.failsLastHour} wrong code${d.failsLastHour === 1 ? '' : 's'} in the last hour`)),
    ...(d.blocked.length ? d.blocked.map((b) => h('div', { class: 'row' }, pill('bad', 'Blocked'), h('span', { class: 'grow' }, b.ip), h('span', { class: 'muted' }, `${Math.ceil(b.secondsLeft / 60)} min left`))) : [h('p', { class: 'muted' }, 'No address is blocked.')]),
    d.recent.length ? h('div', null, h('h4', null, 'Recent wrong tries'), ...d.recent.map((r) => h('div', { class: 'row' }, h('span', { class: 'grow' }, r.ip), h('span', { class: 'muted' }, `${r.count}`)))) : null,
    h('p', { class: 'muted' }, `After ${d.rules.failLimit} wrong codes an address is blocked for ${d.rules.blockMinutes} minutes. ${d.rules.alarmLimit} wrong codes in an hour raise the alarm.`),
    h('div', { class: 'row' }, h('button', { class: 'btn', onclick: reload }, 'Refresh'), h('span', { class: 'asof' }, `as of ${clock(at)}`))));

  async function probe() {
    clear(probeBox, h('span', { class: 'muted' }, 'Asking the public address…'));
    try {
      const r = await call('POST', '/api/probe', {});
      clear(probeBox, r.ok ? pill('ok', `Reachable (${r.ms} ms)`) : pill('bad', r.reason === 'no_tunnel' ? 'There is no tunnel to ask.' : 'The public address did not answer.'));
    } catch (e) { clear(probeBox, pill('bad', 'Could not run the check.')); }
  }

  clear(root,
    h('div', { class: 'page-head' }, h('h2', null, 'Connection')),
    h('div', { class: 'two' },
      card('Connected phones', 'Phones that finished signing in. A phone shows up within a few seconds.', phones),
      card('Tunnel', 'The public address your phone uses to reach this computer.', tunnelBox, h('div', { class: 'row' }, h('button', { class: 'btn', onclick: probe }, 'Probe now'), probeBox))),
    card('Address history', 'Every public address rc has used. The address changes whenever the tunnel restarts.', addrBox),
    card('Failed attempts', 'Wrong pairing codes from outside this computer.', secBox));
  return () => { off(); addr.stop(); sec.stop(); };
}
