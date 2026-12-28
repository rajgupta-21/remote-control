// The portal shell: login, navigation, the connection banner, and a visible fallback if a screen throws.
import { h, clear, clock } from './dom.js';
import { login, startStream, store, onChange, signOut, call } from './api.js';
import { overview } from './view-overview.js';
import { pair } from './view-pair.js';
import { connection } from './view-connection.js';
import { power } from './view-power.js';
import { diagnose } from './view-diagnose.js';
import { activity } from './view-activity.js';
import { logs } from './view-logs.js';
import * as notify from './notify.js';

const SCREENS = [
  { id: 'overview', label: 'Overview', icon: '◉', mount: overview },
  { id: 'pair', label: 'Pair a phone', icon: '▣', mount: pair },
  { id: 'connection', label: 'Connection', icon: '⇄', mount: connection },
  { id: 'power', label: 'Power', icon: '◔', mount: power },
  { id: 'activity', label: 'Activity', icon: '≡', mount: activity },
  { id: 'logs', label: 'Logs', icon: '▤', mount: logs },
  { id: 'diagnose', label: 'Diagnose', icon: '✚', mount: diagnose },
];

const root = document.getElementById('app');
let unmount = null;

function applyTheme(t) {
  document.documentElement.dataset.theme = t;
  try { localStorage.setItem('rc-admin-theme', t); } catch { /* storing the theme is optional */ }
}
(() => {
  let t = null;
  try { t = localStorage.getItem('rc-admin-theme'); } catch { /* ignore */ }
  document.documentElement.dataset.theme = t || (matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark');
})();

function current() {
  const id = location.hash.replace(/^#\/?/, '');
  return SCREENS.find((s) => s.id === id) || SCREENS[0];
}

function go(id) { location.hash = `#/${id}`; }

function endedScreen() {
  clear(root, h('main', { class: 'center' },
    h('div', { class: 'card narrow' },
      h('h1', null, 'Session ended'),
      h('p', null, store.loginError || 'This login is no longer valid.'),
      h('p', null, 'Run this in a terminal on the computer, then use the link it prints:'),
      h('pre', { class: 'code' }, 'rc admin'),
      h('button', { class: 'btn primary', onclick: () => location.reload() }, 'I did that, reload'))));
}

function shell() {
  const nav = h('nav', { class: 'rail', 'aria-label': 'Sections' });
  const main = h('main', { class: 'main', id: 'main' });
  const banner = h('div', { class: 'banner', role: 'status', hidden: true });
  const status = h('div', { class: 'strip' });
  const update = h('div', { class: 'update', hidden: true });

  function paintNav() {
    const cur = current().id;
    clear(nav,
      h('div', { class: 'brand' }, h('span', { class: 'logo' }, 'rc'), h('span', null, 'Admin')),
      ...SCREENS.map((s) => h('a', { href: `#/${s.id}`, class: `nav-item${s.id === cur ? ' active' : ''}`, 'aria-current': s.id === cur ? 'page' : null }, h('span', { class: 'ico', 'aria-hidden': 'true' }, s.icon), s.label)),
      h('div', { class: 'grow' }),
      notify.supported() ? h('button', { class: 'btn small', onclick: async () => { await notify.toggle(); paintNav(); }, title: 'Browser alerts while this tab is open: address changed, tunnel down, low battery, many wrong codes.' }, notify.enabled() ? 'Alerts: on' : 'Alerts: off') : null,
      h('button', { class: 'btn small', onclick: () => applyTheme(document.documentElement.dataset.theme === 'dark' ? 'light' : 'dark') }, 'Theme'),
      h('button', { class: 'btn small', onclick: () => void signOut() }, 'Sign out'));
  }

  function paintStrip() {
    const s = store.snap;
    clear(status, s ? h('span', null, `${s.computer.name} · rc v${s.rc.version}`) : h('span', null, 'Connecting…'));
    const off = store.link !== 'live';
    banner.hidden = !off;
    if (off) {
      banner.textContent = store.streamNote
        ? store.streamNote
        : store.snapAt ? `Disconnected from rc. Showing data from ${clock(store.snapAt)}. Reconnecting…` : 'Connecting to rc…';
    }
    main.classList.toggle('stale', off && !!store.snapAt);
  }

  function mountScreen() {
    if (unmount) { try { unmount(); } catch (e) { console.error(e); } unmount = null; }
    paintNav();
    clear(main);
    const s = current();
    try { unmount = s.mount(main, { go }); } catch (e) {
      console.error(e);
      clear(main, h('div', { class: 'error-box', role: 'alert' }, h('p', null, 'This screen could not be shown.'), h('button', { class: 'btn', onclick: mountScreen }, 'Try again')));
    }
  }

  clear(root, h('div', { class: 'layout' }, nav, h('div', { class: 'content' }, status, banner, update, main)));
  window.addEventListener('hashchange', mountScreen);
  onChange(() => { if (store.link === 'ended') endedScreen(); else paintStrip(); });
  paintStrip();
  mountScreen();
  notify.startNotifications();
  async function checkUpdate() {
    try {
      const u = await call('GET', '/api/update');
      update.hidden = !u.available;
      if (u.available) clear(update, h('strong', null, 'An rc update is available.'), h('span', null, `${u.behind} new change${u.behind === 1 ? '' : 's'}${u.commits[0] ? `: ${u.commits[0].subject}` : ''}. Run rc update in a terminal to install it.`));
    } catch { /* offline or not a git checkout: no banner */ }
  }
  void checkUpdate();
  setInterval(checkUpdate, 30 * 60_000);
}

async function boot() {
  try {
    const ok = await login();
    if (!ok) return endedScreen();
    shell();
    void startStream();
  } catch (e) {
    console.error(e);
    clear(root, h('main', { class: 'center' }, h('div', { class: 'card narrow' }, h('h1', null, 'The portal could not start'), h('p', null, 'Reload the page. If it keeps happening, run rc admin again.'))));
  }
}

window.addEventListener('error', () => {
  if (!root.firstChild) clear(root, h('p', { class: 'error-box' }, 'Something went wrong. Reload the page.'));
});
void boot();
