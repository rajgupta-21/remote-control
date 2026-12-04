import type { AskBefore } from './types/index.ts';
import { SAFE_TOOL_KINDS } from './constants/index.ts';

export function ruleFor(kind: string, title: string): string {
  return `${kind}:${title.trim().split(/\s+/)[0] ?? ''}`;
}

export function decide(askBefore: AskBefore, kind: string, title: string, rules: string[]): 'allow' | 'ask' {
  if (askBefore === 'nothing') return 'allow';
  if (rules.includes(ruleFor(kind, title))) return 'allow';
  if (askBefore === 'risky' && SAFE_TOOL_KINDS.has(kind)) return 'allow';
  return 'ask';
}
