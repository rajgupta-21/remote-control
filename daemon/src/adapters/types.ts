import type { ChildProcess } from 'node:child_process';

export type CliInfo = { id: string; name: string; installed: boolean; version?: string; loggedIn?: boolean };
export type SavedSession = { id: string; cwd: string; title: string; updatedAt: string };
export type SpawnOpts = { cwd: string; model?: string; agent?: string };

export interface CliAdapter {
  id: string;
  name: string;
  detect(): Promise<CliInfo>;
  /** Returns a child process that speaks ACP on stdio. */
  spawn(o: SpawnOpts): ChildProcess;
  listSaved?(): Promise<SavedSession[]>;
}

export type RunFn = (cmd: string, args: string[]) => Promise<{ code: number; stdout: string }>;
