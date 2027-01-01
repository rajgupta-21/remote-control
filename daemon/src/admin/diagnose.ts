import type { AwakeStatus, TunnelStatus } from '../types/index.ts';

export type CheckStatus = 'passed' | 'warning' | 'problem' | 'unknown';
export type Check = { id: number; title: string; status: CheckStatus; detail: string; /** what to do, in plain words */ fix?: string; /** the portal page that fixes it */ goto?: 'pair' | 'power' | 'connection' };
export type Diagnosis = { checks: Check[]; headline: string; cause: Check | null; counts: Record<CheckStatus, number> };

export type DiagnoseInput = {
  version: string;
  startedAt: number;
  now: number;
  tunnel: TunnelStatus;
  /** 'ok' | 'fail' | 'skipped' (no tunnel to look up) */
  dns: 'ok' | 'fail' | 'skipped';
  /** host of the tunnel address the last phone connected through, if any */
  lastPhoneHost: string | null;
  failsLastHour: number;
  blocked: number;
  rotatedSinceStart: boolean;
  /** the second way to this computer, if it is set up */
  relay?: { host: string; connected: boolean } | null;
  awake: Pick<AwakeStatus, 'reason' | 'method'> & { detail?: string };
  battery?: number;
  charging?: boolean;
  /** latest gap when rc did not run (computer asleep), if known */
  pause?: { from: number; to: number } | null;
  pauseReason?: string;
};

const hostOf = (u: string | null) => { try { return u ? new URL(u).hostname : null; } catch { return null; } };
const short = (h: string) => h.replace(/\.trycloudflare\.com$/, '');
const hhmm = (t: number) => new Date(t).toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit', hour12: false });
function ago(ms: number): string {
  const m = Math.max(0, Math.round(ms / 60_000));
  return m < 60 ? `${m} min` : `${Math.floor(m / 60)} h ${m % 60} min`;
}

const AWAKE_TEXT: Record<AwakeStatus['reason'], string> = {
  protected: 'Closing the lid does nothing.', off: 'Close-lid protection is off, so the computer sleeps when the lid closes.', idle: 'Waiting for something to keep awake.',
  refused: 'Windows or the system refused to keep the computer awake.', timed_out: 'Close-lid protection paused after the idle time you set.',
};

/** The nine checks, in the order a person would try them, and a tenth when the relay is set up. Pure: every fact comes in through [i]. */
export function diagnose(i: DiagnoseInput): Diagnosis {
  const host = hostOf(i.tunnel.url);
  const checks: Check[] = [];
  /** With the relay up, a broken or changed tunnel no longer cuts the phone off. */
  const backed = i.relay?.connected === true;
  const add = (c: Omit<Check, 'id'>) => checks.push({ id: checks.length + 1, ...c });
  const addTunnel = (c: Omit<Check, 'id'>) => add(backed && (c.status === 'problem' || c.status === 'warning') ? { title: c.title, status: 'passed', detail: `${c.detail} The phone uses the relay instead.` } : c);

  add({ title: 'rc Is Running', status: 'passed', detail: `Version ${i.version}, running for ${ago(i.now - i.startedAt)}.` });
  addTunnel(i.tunnel.url
    ? { title: 'A Tunnel Exists', status: 'passed', detail: host! }
    : { title: 'A Tunnel Exists', status: 'problem', detail: 'rc has no tunnel address yet.', fix: 'Run rc status to see why, then look at daemon.log.' });
  addTunnel(!i.tunnel.url
    ? { title: 'The Tunnel Answers', status: 'unknown', detail: 'There is no tunnel to ask.' }
    : i.tunnel.healthy
      ? { title: 'The Tunnel Answers', status: 'passed', detail: 'rc asked its own public address if rc answers, and got OK.' }
      : { title: 'The Tunnel Answers', status: 'problem', detail: 'The address exists, but it did not answer.', fix: 'cloudflared may be restarting, or this computer may be offline. Wait a minute and run the checks again.' });
  addTunnel(i.dns === 'skipped'
    ? { title: 'The Address Resolves', status: 'unknown', detail: 'There is no address to look up.' }
    : i.dns === 'ok'
      ? { title: 'The Address Resolves', status: 'passed', detail: 'Public DNS knows the name.' }
      : { title: 'The Address Resolves', status: 'problem', detail: 'Public DNS does not know the name yet.', fix: 'A new tunnel name can take a minute to appear. Wait, then run the checks again.' });
  const phone = i.lastPhoneHost;
  addTunnel(!host || !phone
    ? { title: 'The Address Changed Since a Phone Connected', status: 'unknown', detail: phone ? 'There is no current address to compare.' : 'No phone has connected through the tunnel since rc started recording, so there is nothing to compare.' }
    : phone === host || phone === i.relay?.host
      ? { title: 'The Address Changed Since a Phone Connected', status: 'passed', detail: phone === host ? 'Your phone last connected through this same address.' : 'Your phone last connected through the relay, whose address never changes.' }
      : { title: 'The Address Changed Since a Phone Connected', status: 'warning', detail: `Your phone last used ${short(phone)}. The address now is ${short(host)}.`, fix: 'Open Pair a Phone and scan the new code with the app.', goto: 'pair' });
  add(i.blocked > 0 || i.failsLastHour >= 5
    ? { title: 'Token Problems', status: 'warning', detail: `${i.failsLastHour} wrong tries in the last hour, ${i.blocked} address${i.blocked === 1 ? '' : 'es'} blocked.`, fix: 'If you rotated the token, the phone must scan the new code. Otherwise someone may be guessing.', goto: 'connection' }
    : { title: 'No Token Problems', status: 'passed', detail: i.rotatedSinceStart ? `${i.failsLastHour} wrong tries in the last hour. The token was rotated since rc started.` : `${i.failsLastHour} wrong tries in the last hour.` });
  add(i.awake.reason === 'protected'
    ? { title: 'Keep Awake Is On', status: 'passed', detail: AWAKE_TEXT.protected }
    : { title: 'Keep Awake Is Not Fully On', status: i.awake.reason === 'off' ? 'warning' : 'problem', detail: i.awake.detail ?? AWAKE_TEXT[i.awake.reason], fix: 'Open Power to see why.', goto: 'power' });
  if (i.battery === undefined) add({ title: 'Battery', status: 'unknown', detail: 'rc cannot read the battery on this computer.' });
  else if (i.battery <= 20 && !i.charging) add({ title: 'Battery Is Low', status: 'problem', detail: `${i.battery}% and not charging. Windows sleeps at the critical level.`, fix: 'Plug in the charger.', goto: 'power' });
  else if (i.battery <= 20) add({ title: 'Battery Is Low', status: 'warning', detail: `${i.battery}% and charging. Keep the charger plugged in.`, goto: 'power' });
  else add({ title: 'Battery Is Fine', status: 'passed', detail: `${i.battery}%${i.charging ? ' and charging' : ''}.` });
  add(i.pause
    ? { title: 'Recent Sleep', status: 'unknown', detail: `rc did not run from ${hhmm(i.pause.from)} to ${hhmm(i.pause.to)}.${i.pauseReason ? ' ' + i.pauseReason : ' The computer was probably asleep.'}`, goto: 'power' }
    : { title: 'Recent Sleep', status: 'passed', detail: 'rc has not been paused since it started.' });

  if (i.relay) add(i.relay.connected
    ? { title: 'The Relay Is Connected', status: 'passed', detail: i.relay.host }
    : { title: 'The Relay Is Not Connected', status: 'warning', detail: `rc cannot reach ${i.relay.host} from this network.`, fix: 'Check this computer\'s internet connection. rc keeps trying by itself.' });

  const counts: Record<CheckStatus, number> = { passed: 0, warning: 0, problem: 0, unknown: 0 };
  for (const c of checks) counts[c.status]++;
  const cause = checks.find((c) => c.status === 'problem') ?? checks.find((c) => c.status === 'warning') ?? null;
  const headline = cause
    ? cause.id === 5 ? 'Most likely cause: your phone still has the old tunnel address.' : `Most likely cause: ${cause.title.toLowerCase()}.`
    : 'Nothing is wrong that rc can see. If the phone still cannot connect, check that the computer is awake.';
  return { checks, headline, cause, counts };
}
