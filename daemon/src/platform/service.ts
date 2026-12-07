/** What a start-at-login service runs: `<node> <rc> start|tunnel|supervise`. */
export type ServiceSpec = { node: string; rc: string; log: string; path: string };
export type RunOut = (cmd: string, args: string[]) => Promise<{ code: number; stdout: string; stderr?: string }>;

export interface ServiceBackend {
  kind: 'launchd' | 'systemd' | 'autostart' | 'run-key';
  install(s: ServiceSpec): Promise<void>;
  uninstall(): Promise<void>;
  installed(): Promise<boolean>;
}
