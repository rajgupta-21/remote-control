// Types for talking to coding CLIs (adapters + ACP).
import type { ChildProcess } from 'node:child_process';
import type { CliInfo, PermissionOption, SavedSession } from './protocol.ts';

export type SpawnOpts = { cwd: string; model?: string; agent?: string };

/** One per supported coding CLI. Add a new CLI by implementing this. */
export interface CliAdapter {
  id: string;
  name: string;
  detect(): Promise<CliInfo>;
  /** Returns a child process that speaks ACP on stdio. */
  spawn(o: SpawnOpts): ChildProcess;
  listSaved?(): Promise<SavedSession[]>;
  /** Answer one prompt non-interactively, with no tools (used for commit-message suggestions). */
  oneShot?(prompt: string, cwd: string): Promise<string>;
}

export type RunFn = (cmd: string, args: string[]) => Promise<{ code: number; stdout: string }>;

/** A permission request as received from the ACP agent. */
export type AcpPermissionReq = {
  sessionId: string;
  toolCall: { toolCallId: string; title?: string | null; kind?: string | null; rawInput?: unknown; locations?: { path: string }[] | null; [k: string]: unknown };
  options: PermissionOption[];
};

/** What the agent advertised for a session (for model / agent pickers). */
export type AgentSessionInfo = { modes?: any; configOptions?: any[] | null; models?: any };
