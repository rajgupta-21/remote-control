// Browser notifications while this tab is open (no service worker, no push server). Off until you turn it on.
import { onChange, store } from './api.js';

const KEY = 'rc-admin-notify';
let prev = null;
let lowSent = false;

export const supported = () => typeof Notification !== 'undefined';
export const enabled = () => supported() && Notification.permission === 'granted' && localStorage.getItem(KEY) === '1';

/** Asks the browser for permission (must come from a click). Returns the new on/off state. */
export async function toggle() {
  if (!supported()) return false;
  if (enabled()) { localStorage.setItem(KEY, '0'); return false; }
  const p = Notification.permission === 'granted' ? 'granted' : await Notification.requestPermission();
  if (p !== 'granted') return false;
  localStorage.setItem(KEY, '1');
  return true;
}

function show(title, body) {
  try { new Notification(title, { body, tag: title, silent: false }); } catch { /* the browser refused: nothing to do */ }
}

function check(s) {
  if (!s) return;
  if (prev && enabled()) {
    if (prev.tunnel.host && s.tunnel.host && prev.tunnel.host !== s.tunnel.host) show('rc: the tunnel address changed', 'Your phone needs to scan the new code (Pair a phone).');
    if (prev.tunnel.healthy && !s.tunnel.healthy) show('rc: the tunnel stopped answering', 'The phone cannot connect until it is reachable again.');
    if (!prev.guard.alarm && s.guard.alarm) show('rc: many wrong pairing codes', 'Someone may be guessing. Open Connection to see more.');
    const low = s.battery && s.battery.percent <= 20 && !s.battery.charging;
    if (low && !lowSent) show('rc: battery is low', `${s.battery.percent}% and not charging. Windows may sleep soon, which stops rc.`);
    lowSent = !!low;
  }
  prev = s;
}

export function startNotifications() { onChange(() => check(store.snap)); }
