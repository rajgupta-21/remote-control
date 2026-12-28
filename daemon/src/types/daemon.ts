// Daemon-internal types.
import type { AskBefore } from './protocol.ts';

export type Config = {
  machineId: string;
  name: string;
  token: string;
  port: number;
  recentProjects: string[];
  /** Keep running with the lid closed (default on). Off = only while the lid is open. */
  lidProtection?: boolean;
  /** Minutes with no phone connected and nothing running before lid protection pauses; absent = always. */
  lidTimeoutMin?: number;
  /** The admin web portal (default on). Off = its listener never starts. */
  adminPortal?: boolean;
  /** Port of the admin portal (default 7422, 0 = pick a free one: tests). */
  adminPort?: number;
};

export type CreateSessionOpts = { cwd: string; cli: string; model?: string; agent?: string; askBefore: AskBefore; prompt?: string; /** the session's name; else taken from the prompt */ title?: string; attachments?: import('../attachments.ts').Attachment[]; worktree?: import('../worktrees.ts').WorktreeInfo; /** set when a schedule started this session */ schedule?: ScheduleTag; /** sent to the agent before the first prompt but not shown in the chat (knowledge memory) */ context?: string; /** false: no board tools (rc's own design / Board AI sessions) */ boardTools?: boolean };
export type ScheduleTag = { id: string; name: string; runId: string };

export type LoggedEvent = { seq: number; ts: number; event: any };

export type ExecFn = (cmd: string, args: string[]) => Promise<{ code: number }>;
