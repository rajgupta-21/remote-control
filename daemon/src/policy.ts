export type AskBefore = 'everything' | 'risky' | 'nothing';

const SAFE_KINDS = new Set(['read', 'search', 'fetch', 'think']);

export function ruleFor(kind: string, title: string): string {
  return `${kind}:${title.trim().split(/\s+/)[0] ?? ''}`;
}

export function decide(askBefore: AskBefore, kind: string, title: string, rules: string[]): 'allow' | 'ask' {
  if (askBefore === 'nothing') return 'allow';
  if (rules.includes(ruleFor(kind, title))) return 'allow';
  if (askBefore === 'risky' && SAFE_KINDS.has(kind)) return 'allow';
  return 'ask';
}
