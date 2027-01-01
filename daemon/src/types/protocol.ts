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
  /** Set when the session runs in its own git worktree. */
  worktree?: { path: string; cwd: string; branch: string; base: string; repo: string };
  /** The agent's own session id: pass to `resume` once this daemon session is gone. */
  savedId?: string;
  /** Follow-up prompts waiting for the current turn to end. */
  queued?: number;
  /** Every approval waiting for an answer, oldest first. */
  pending?: PermissionRequest[];
  /** = pending[0]; kept for older clients. */
  pendingPermission?: PermissionRequest;
  /** Agent questions waiting for an answer, oldest first. */
  questions?: import('../questions.ts').Question[];
  /** Set when a schedule started this session (a scheduled run). */
  schedule?: { id: string; name: string; runId: string };
  /** How full the agent's context window is, as the CLI last reported it (Claude: used/size tokens; Kiro: percent only). */
  context?: { pct: number; used?: number; size?: number };
  /** Set while the session waits for its CLI's usage limit to reset; the failed prompt is sent again then. */
  limit?: { cli: string; resetsAt: string };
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

export type OsKind = 'mac' | 'linux' | 'wsl' | 'windows';
export type AwakeMethod = 'pmset' | 'systemd-inhibit' | 'powercfg';
/** protected: lid closed is safe · off: the user turned it off · idle: not engaged yet · refused: the OS said no (see detail) */
export type LidReason = 'protected' | 'off' | 'idle' | 'refused' | 'timed_out';
export type AwakeStatus = {
  holding: boolean; lidProtected: boolean; method: AwakeMethod | null;
  /** the user's choice: protect with the lid closed */ lidWanted?: boolean;
  reason: LidReason; /** why protection is off, in plain words */ detail?: string;
  /** minutes without a phone before protection pauses; absent = always on */ lidTimeoutMin?: number;
};
export type TunnelStatus = { url: string | null; healthy: boolean };
export type DevServer = { port: number; pid?: number; process: string; cwd?: string; project?: string; framework?: string; fromTerminal: boolean; termId?: string };
export type Machine = { id: string; name: string; os: OsKind; clis: CliInfo[]; awake: AwakeStatus; tunnel: TunnelStatus; alarm?: boolean; devServers?: DevServer[]; stats?: import('../stats.ts').MachineStats; /** optional protocol features the phone may use */ features?: string[]; /** what code this daemon runs */ version?: DaemonVersion; /** earliest next scheduled run (ISO) */ nextRun?: string };
/** `package` from daemon/package.json; `commit` = git short sha, absent outside a git checkout. */
export type DaemonVersion = { package: string; commit?: string };

/** Contents of the QR code shown by `rc pair`. `url` is the WebSocket address, e.g. wss://x.trycloudflare.com/v1 (empty when only the relay is up). `relay`: the second way to this computer. */
export type PairPayload = { v: 2; url: string; token: string; name: string; id: string; sealed?: true; /** fingerprint of this computer's key */ key?: string; /** adds one phone */ code?: string; relay?: { url: string; key: string } };

/** Machine-level event `{kind: "notice", ...Notice}`: something the phone should show as a notification. */
export type NoticeTopic = (typeof import('../constants/index.ts').NOTICE_TOPICS)[number];
export type Notice = { topic: NoticeTopic; title: string; text: string; /** id of the schedule, board or update it is about */ ref?: string };
