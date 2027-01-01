// What a browser action means, in words for the person, and whether it needs them first.
export type Target = {
  tag: string; type: string; name: string; href: string; /** password, card or code field */ secret: boolean;
  /** the form it belongs to: address, method, the text of its button, and whether it asks for a card */
  form: string; method: string; submits: string; card: boolean;
};
export type Args = Record<string, any>;

/** Fields whose content never goes to the agent. `data-rc-hidden` marks what the person typed. */
export const SECRET_CSS = 'input[type=password],input[autocomplete*="cc-"],input[autocomplete="one-time-code"],input[autocomplete*="password"],[data-rc-hidden]';

const PAY = /\b(pay|place (your |the )?order|buy now|make (a )?payment|complete (the |your )?(purchase|order|booking|payment))\b/i;
const RISKY = /\b(book|confirm|send|delete|remove|submit|checkout|check out|post|publish|transfer|subscribe|unsubscribe|sign up|register|cancel (my |the |your )?(order|booking|ticket|subscription|account|plan))\b/i;
/** A plain link only opens a page, so "Book tickets" is harmless there; these can act on their own. */
const RISKY_LINK = /\b(confirm|send|delete|remove|unsubscribe|transfer)\b/i;

/** The button this action would press: the one clicked, or the form's own button when Enter would press it. Empty: none. */
export function pressed(tool: string, args: Args, t?: Target): string {
  const enter = (tool === 'browser_type' && args.submit === true) || (tool === 'browser_press' && /^(Enter|Space| )$/.test(String(args.key)));
  if (tool === 'browser_click') return t ? [t.name, t.type === 'submit' ? t.submits : ''].filter(Boolean).join(' ') : '';
  return enter && t ? t.submits || (t.tag === 'button' || t.tag === 'a' ? t.name : '') : '';
}

/** 'person': only the person does this. 'ask': the phone asks first. */
export function verdict(tool: string, args: Args, t?: Target): 'go' | 'ask' | 'person' {
  const words = pressed(tool, args, t);
  if (!t || (!words && !t.card)) return 'go';
  const link = t.tag === 'a' && t.href !== '' && !/^javascript:/i.test(t.href);
  if (link) return RISKY_LINK.test(words) ? 'ask' : 'go';
  const submits = t.type === 'submit' || tool !== 'browser_click';
  if (PAY.test(words) || (t.card && submits && words)) return 'person';
  if (submits && t.method === 'get' && !/\b(delete|remove|transfer)\b/i.test(words)) return 'go'; // a search form
  return RISKY.test(words) ? 'ask' : 'go';
}

export const siteOf = (url: string): string => { try { return new URL(url).hostname.replace(/^www\./, ''); } catch { return ''; } };
const q = (s: string | undefined) => { const t = (s ?? '').replace(/\s+/g, ' ').trim(); return t ? ` “${t.length > 40 ? `${t.slice(0, 39)}…` : t}”` : ''; };

/** The step as the phone shows it. Never what was typed, only where. */
export function stepText(tool: string, args: Args, t?: Target): string {
  switch (tool) {
    case 'browser_open': return `Opening ${siteOf(String(args.url)) || 'a page'}`;
    case 'browser_click': return t?.tag === 'a' ? `Opening${q(t.name) || ' a link'}` : `Tapping${q(t?.name) || ' a button'}`;
    case 'browser_type': return `Filling in${q(t?.name) || ' a field'}`;
    case 'browser_select': return `Choosing${q(t?.name) || ' an option'}`;
    case 'browser_press': return `Pressing ${String(args.key).slice(0, 20)}`;
    case 'browser_scroll': return args.direction === 'up' ? 'Scrolling up' : 'Scrolling down';
    case 'browser_back': return 'Going back';
    case 'browser_wait': return 'Waiting for the page';
    case 'browser_size': return args.wide ? 'Switching to the desktop page' : 'Switching to the phone page';
    case 'browser_tabs': return 'Switching tabs';
    default: return 'Looking at the page';
  }
}
