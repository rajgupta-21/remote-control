// Daemon-internal types.
import type { AskBefore } from './protocol.ts';

export type Config = {
  machineId: string;
  name: string;
  token: string;
  port: number;
  recentProjects: string[];
};

export type CreateSessionOpts = { cwd: string; cli: string; model?: string; agent?: string; askBefore: AskBefore; prompt?: string; attachments?: import('../attachments.ts').Attachment[]; worktree?: import('../worktrees.ts').WorktreeInfo };

export type LoggedEvent = { seq: number; ts: number; event: any };

export type ExecFn = (cmd: string, args: string[]) => Promise<{ code: number }>;
