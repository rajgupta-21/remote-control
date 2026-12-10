// A small 5-field cron parser (minute hour day-of-month month day-of-week), in the computer's local time.
// Own code instead of a dependency. Rules: `*`, numbers, ranges `a-b`, steps `*/n` and `a-b/n`, lists `a,b`,
// MON–SUN and JAN–DEC names, Sunday as 0 or 7. If day-of-month and day-of-week are both restricted, either one
// matches (standard cron). DST: a wall time that does not exist (spring forward) runs at the same minute just after
// the gap; a wall time that happens twice (fall back) runs once.

export type Cron = { minute: Set<number>; hour: Set<number>; dom: Set<number>; month: Set<number>; dow: Set<number>; domAny: boolean; dowAny: boolean };

const DOW_NAMES = ['SUN', 'MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT'];
const MONTH_NAMES = ['JAN', 'FEB', 'MAR', 'APR', 'MAY', 'JUN', 'JUL', 'AUG', 'SEP', 'OCT', 'NOV', 'DEC'];
/** Search limit: a year of leap days plus margin. */
const MAX_DAYS = 366 * 8;

function field(src: string, min: number, max: number, names: string[] | null, nameBase: number, what: string): Set<number> {
  const out = new Set<number>();
  const num = (s: string): number => {
    const up = s.toUpperCase();
    if (names) { const i = names.indexOf(up); if (i >= 0) return i + nameBase; }
    if (!/^\d+$/.test(s)) throw new Error(`cron: "${s}" is not a valid ${what}`);
    return Number(s);
  };
  for (const part of src.split(',')) {
    const [range, stepS] = part.split('/');
    const step = stepS === undefined ? 1 : Number(stepS);
    if (!Number.isInteger(step) || step < 1) throw new Error(`cron: bad step in "${part}" (${what})`);
    let lo: number, hi: number;
    if (range === '*') { lo = min; hi = max; }
    else if (range!.includes('-')) { const [a, b] = range!.split('-'); lo = num(a!); hi = num(b!); }
    else { lo = num(range!); hi = stepS === undefined ? lo : max; }
    if (lo < min || hi > max || lo > hi) throw new Error(`cron: "${part}" is out of range for ${what} (${min}–${max})`);
    for (let v = lo; v <= hi; v += step) out.add(v);
  }
  return out;
}

export function parseCron(expr: string): Cron {
  const parts = String(expr ?? '').trim().split(/\s+/).filter(Boolean);
  if (parts.length !== 5) throw new Error('cron: needs 5 fields — minute hour day month weekday');
  const [mi, h, dom, mo, dw] = parts as [string, string, string, string, string];
  const dow = field(dw, 0, 7, DOW_NAMES, 0, 'weekday');
  if (dow.has(7)) { dow.delete(7); dow.add(0); }
  return {
    minute: field(mi, 0, 59, null, 0, 'minute'),
    hour: field(h, 0, 23, null, 0, 'hour'),
    dom: field(dom, 1, 31, null, 0, 'day of month'),
    month: field(mo, 1, 12, MONTH_NAMES, 1, 'month'),
    dow,
    domAny: dom === '*',
    dowAny: dw === '*',
  };
}

function dayMatches(c: Cron, y: number, m: number, d: number): boolean {
  if (!c.month.has(m + 1)) return false;
  const domOk = c.dom.has(d);
  const dowOk = c.dow.has(new Date(y, m, d).getDay());
  if (c.domAny && c.dowAny) return true;
  if (c.domAny) return dowOk;
  if (c.dowAny) return domOk;
  return domOk || dowOk;
}

/** The first run strictly after [after], or null if the expression can never match. Accepts a string or a parsed Cron. */
export function nextRun(expr: string | Cron, after: Date): Date | null {
  const c = typeof expr === 'string' ? parseCron(expr) : expr;
  const hours = [...c.hour].sort((a, b) => a - b);
  const minutes = [...c.minute].sort((a, b) => a - b);
  // Walk wall-clock time (not absolute time) so a repeated hour is not visited twice.
  let y = after.getFullYear(), m = after.getMonth(), d = after.getDate();
  let fromH = after.getHours(), fromMin = after.getMinutes() + 1;
  for (let i = 0; i < MAX_DAYS; i++) {
    if (dayMatches(c, y, m, d)) {
      for (const h of hours) {
        if (h < fromH) continue;
        for (const mi of minutes) {
          if (h === fromH && mi < fromMin) continue;
          const t = new Date(y, m, d, h, mi, 0, 0); // a time inside a DST gap is moved forward by the gap
          if (t.getTime() > after.getTime()) return t;
        }
      }
    }
    const nx = new Date(y, m, d + 1);
    y = nx.getFullYear(); m = nx.getMonth(); d = nx.getDate();
    fromH = 0; fromMin = 0;
  }
  return null;
}

const pad = (n: number) => String(n).padStart(2, '0');

/** Plain words for the app's presets; anything else is "Custom: <expr>". */
export function describeCron(expr: string): string {
  const p = expr.trim().split(/\s+/);
  if (p.length !== 5) return `Custom: ${expr}`;
  const [mi, h, dom, mo, dw] = p as [string, string, string, string, string];
  const every = /^\*\/(\d+)$/.exec(mi);
  if (every && h === '*' && dom === '*' && mo === '*' && dw === '*') return `Every ${every[1]} minutes`;
  if (!/^\d+$/.test(mi) || !/^\d+$/.test(h) || dom !== '*' || mo !== '*') return `Custom: ${expr}`;
  const time = `${pad(Number(h))}:${pad(Number(mi))}`;
  if (dw === '*') return `Every day at ${time}`;
  if (dw === '1-5' || dw.toUpperCase() === 'MON-FRI') return `Weekdays at ${time}`;
  if (/^[0-7](,[0-7])*$/.test(dw)) {
    const names = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
    return `${dw.split(',').map((x) => names[Number(x)]).join(', ')} at ${time}`;
  }
  return `Custom: ${expr}`;
}
