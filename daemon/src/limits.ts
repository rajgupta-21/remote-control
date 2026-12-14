// Telling a usage limit (wait hours, or switch CLI) apart from every other failure (throttling, login, crashes).

/** A CLI ran out of usage. [resetsAt] is epoch ms, when the CLI says. */
export type LimitHit = { cli: string; resetsAt?: number; message: string };

/**
 * Claude's usage-limit texts. Copied from `USAGE_LIMIT_ERROR_PREFIXES` in @anthropic-ai/claude-agent-sdk (the version
 * bundled with claude-agent-acp 0.114.0): that package is not a direct dependency, so it isn't imported.
 */
export const CLAUDE_LIMIT_PREFIXES = [
  "You've hit your", "You've reached your", "You're out of usage credits", 'Your org is out of usage',
  "Your seat type doesn't include usage", 'Your usage allocation has been disabled by your admin', "Your group's usage limit is set to $0",
  'Fable 5 requires usage credits', "You're out of extra usage", "Your seat type doesn't include extra usage",
];

/**
 * UNVERIFIED: how Kiro reports a used-up allowance over ACP has never been seen. These are texts from the kiro-cli
 * 3.10.2 binary ("The monthly usage limit has been reached", class QuotaBreachError); throttling ("Too many
 * requests…") is deliberately not matched.
 */
const KIRO_LIMIT = /monthly (usage )?limit|QuotaBreach|out of (usage )?credits/i;

/** "Internal error: You've hit your limit" → "You've hit your limit" (the ACP library adds that prefix). */
const bare = (m: string) => m.replace(/^Internal error:\s*/i, '').trim();

/**
 * A rejected `session/prompt` that means "out of usage", else null. Claude: JSON-RPC data
 * `{errorKind: "rate_limit", rateLimit: {status: "rejected", resetsAt (epoch s)}}`, or a known limit text. A plain
 * `rate_limit` without `rejected` is short-term throttling and is not a limit.
 */
export function classifyLimit(cli: string, err: unknown): LimitHit | null {
  const e = err as { message?: unknown; data?: any } | null;
  const message = bare(typeof e?.message === 'string' ? e.message : '');
  const data = e?.data && typeof e.data === 'object' ? e.data : {};
  const rl = data.rateLimit && typeof data.rateLimit === 'object' ? data.rateLimit : undefined;
  const resetsAt = typeof rl?.resetsAt === 'number' && rl.resetsAt > 0 ? rl.resetsAt * 1000 : undefined;
  if (cli === 'kiro') return KIRO_LIMIT.test(message) || KIRO_LIMIT.test(String(data.errorType ?? '')) ? { cli, message } : null;
  const prefixed = CLAUDE_LIMIT_PREFIXES.some((p) => message.startsWith(p));
  const rejected = data.errorKind === 'rate_limit' && rl?.status === 'rejected';
  if (!prefixed && !rejected) return null;
  return { cli, message, ...(resetsAt ? { resetsAt } : {}) };
}

/** UNVERIFIED (Kiro): a `session_info_update` whose `_meta.kiro` is a display_error about the monthly limit. */
export function limitFromUpdate(cli: string, update: any): LimitHit | null {
  const k = update?.sessionUpdate === 'session_info_update' ? update._meta?.kiro : undefined;
  if (cli !== 'kiro' || k?.kind !== 'display_error') return null;
  const message = String(k.message ?? k.displayError?.message ?? '');
  return KIRO_LIMIT.test(message) || KIRO_LIMIT.test(String(k.errorType ?? '')) ? { cli, message } : null;
}
