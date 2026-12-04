// Types that cross the wire to the phone. Mirrors docs/protocol.md.

export type SessionState = 'starting' | 'working' | 'needs_you' | 'idle' | 'done' | 'error' | 'ended';
export type AskBefore = 'everything' | 'risky' | 'nothing';

export type CliInfo = { id: string; name: string; installed: boolean; version?: string; loggedIn?: boolean };
export type SavedSession = { id: string; cwd: string; title: string; updatedAt: string };

export type PermissionOption = { optionId: string; name: string; kind: string };
export type PermissionRequest = {
  requestId: string;
  toolCallId: string;
  title: string;
  kind: string;
  detail?: string;
  options: PermissionOption[];
};

export type SessionSummary = {
  id: string;
  title: string;
  cwd: string;
  project: string;
  branch?: string;
  cli: string;
  model?: string;
  agent?: string;
  askBefore: AskBefore;
  state: SessionState;
  createdAt: string;
  updatedAt: string;
  lastSeq: number;
  added: number;
  removed: number;
  filesChanged: number;
  pendingPermission?: PermissionRequest;
};

export type ChangeFile = {
  path: string;
  status: 'M' | 'A' | 'D' | 'R' | '?';
  added: number;
  removed: number;
  fromSession: boolean;
  hadPriorChanges: boolean;
};

export type FileEntry = { name: string; path: string; dir: boolean; size?: number };
export type DirEntry = { name: string; path: string };
export type ReadResult = { text: string; truncated: boolean; binary?: boolean };
export type DiffResult = { diff: string; truncated: boolean };

export type UsageDay = { date: string; credits?: number; costUsd?: number; tokens?: number; prompts: number; toolCalls: number; filesChanged: number; activeMinutes: number };

export type Machine = { id: string; name: string; clis: CliInfo[]; awake: AwakeStatus };
export type AwakeStatus = { holding: boolean; lidSleepDisabled: boolean };

/** Contents of the QR code shown by `rc pair`. */
export type PairPayload = { v: 1; host: string; port: number; token: string; name: string; id: string };
