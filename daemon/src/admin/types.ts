import type { Config, AwakeStatus, OsKind, SessionSummary, TunnelStatus, UsageDay } from '../types/index.ts';
import type { MachineStats } from '../stats.ts';
import type { AuthGuard } from '../authguard.ts';
import type { ClientRegistry } from '../clients.ts';
import type { ConnectionHistory } from '../connhistory.ts';
import type { AdminBus } from './bus.ts';
import type { PowerLog } from './powerlog.ts';
import type { Timeline } from './timeline.ts';
import type { CriticalBattery } from './battery.ts';
import type { UpdateInfo } from '../update.ts';

/** Everything the portal reads or does, handed in by startServer. Tests pass fakes. */
export type AdminDeps = {
  config: Config;
  home: string;
  os: OsKind;
  startedAt: number;
  version: { package: string; commit?: string };
  awake: { status(): AwakeStatus };
  tunnel: () => TunnelStatus;
  /** the relay, when one is set up */
  relay?: () => { config: { url: string; key: string }; connected: boolean };
  /** the portal's own sampler: the phone's CPU readings are not disturbed */
  stats: { sample(): MachineStats };
  registry: ClientRegistry;
  history: ConnectionHistory;
  timeline: Timeline;
  /** the phone guard, read-only here */
  guard: AuthGuard;
  sessionList: () => SessionSummary[];
  usage: () => UsageDay[];
  powerLog: PowerLog;
  /** true if the public DNS knows [host] */
  dns: (host: string) => Promise<boolean>;
  /** the lid switch, exactly as the phone sets it */
  applyLid: (on: boolean) => Promise<void>;
  /** saves a new token, closes every phone link, returns how many were closed */
  rotateToken: () => Promise<number>;
  /** What a new pairing code carries besides the address (see phones.ts). */
  pairing?: () => { key: string; code: string };
  rotatedSinceStart: () => boolean;
  bus: AdminBus;
  log: (line: string) => void;
  now?: () => number;
  /** listening port; 0 = any free port (tests) */
  port?: number;
  /** override the folder with the portal's files (tests) */
  webDir?: string;
  /** fetch used by "Probe now" (tests) */
  fetchFn?: typeof fetch;
  /** daemon.log, for the log tail and the diagnostics bundle; no log screen without it */
  logFile?: string;
  /** `Updater.check()`; no update banner without it */
  update?: () => Promise<UpdateInfo>;
  batteryPolicy?: CriticalBattery;
  streamPollMs?: number;
  streamHeartbeatMs?: number;
};
