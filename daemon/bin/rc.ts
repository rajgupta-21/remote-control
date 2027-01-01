#!/usr/bin/env node
// rc — Remote Control daemon CLI: start | tunnel | supervise | pair | relay | admin | status | install | uninstall
import { spawn, spawnSync } from 'node:child_process';
import { existsSync, openSync, readFileSync, realpathSync, unlinkSync, writeFileSync } from 'node:fs';
import { arch, tmpdir, userInfo } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import qrcode from 'qrcode-terminal';
import { loadConfig, rcHome } from '../src/config.ts';
import { SessionManager } from '../src/sessions.ts';
import { Awake } from '../src/awake.ts';
import { startServer } from '../src/server.ts';
import { sweepStaleUpdateDirs } from '../src/update.ts';
import { pairPayload } from '../src/pair.ts';
import { platform } from '../src/platform/index.ts';
import { sudoersLine } from '../src/platform/service-mac.ts';
import { claimSupervisor, stopSupervisor, supervise } from '../src/supervise.ts';
import { makeAsker, type Asker } from '../src/prompt.ts';
import { TunnelWatch, downloadCloudflared, findCloudflared, keepTunnel, runTunnel, whichBin } from '../src/tunnel.ts';
import { RelayHost } from '../src/relay.ts';
import { askRelay, loadRelay, removeRelay, setupRelay } from '../src/relaysetup.ts';
import { kiroAdapter } from '../src/adapters/kiro.ts';
import { updateCommand } from '../src/updatecli.ts';
import { openBrowser, writeLaunch } from '../src/admin/launch.ts';
import { claudeAdapter } from '../src/adapters/claude.ts';
import { ADMIN_PORT, LOG_FILE, SESSIONS_DIRNAME, SUPERVISE_PID_FILE, SUDOERS_FILE, TUNNEL_METRICS_PORT, TUNNEL_STATE_FILE } from '../src/constants/index.ts';

const adapters = [kiroAdapter, claudeAdapter];
const plat = platform();
const stateFile = () => join(rcHome(), TUNNEL_STATE_FILE);
const watch = (onChange?: () => void) => new TunnelWatch({ metricsPort: TUNNEL_METRICS_PORT, stateFile: stateFile(), onChange });

const INSTALL_HINT = {
  mac: 'brew install cloudflared',
  linux: 'see https://pkg.cloudflare.com (apt/dnf) or download cloudflared-linux-amd64 from GitHub',
  wsl: 'see https://pkg.cloudflare.com (apt) or download cloudflared-linux-amd64 from GitHub',
  windows: 'winget install --id Cloudflare.cloudflared',
}[plat.os];

let asker: Asker | null = null;
const ask = (q: string) => (asker ??= makeAsker(process.stdin, process.stdout))(q);
const doneAsking = () => { asker?.close(); asker = null; };

async function start() {
  const config = loadConfig();
  // RC_HEALTH_CHECK: rc update starts new code on a spare port only to see it answer; touch nothing on the computer.
  const healthCheck = process.env.RC_HEALTH_CHECK === '1';
  if (!healthCheck) sweepStaleUpdateDirs();
  const awake = new Awake(healthCheck ? null : plat.awake(), { lid: config.lidProtection ?? true, timeoutMin: config.lidTimeoutMin ?? null });
  await awake.init();
  const sessions = new SessionManager({ adapters, dir: join(rcHome(), SESSIONS_DIRNAME) });
  let server: Awaited<ReturnType<typeof startServer>> | null = null;
  const tunnel = watch(() => void server?.broadcastMachine());
  const relayConfig = healthCheck ? null : loadRelay(rcHome());
  let relay: RelayHost | null = null;
  server = await startServer({
    config, sessions, awake, adapters, os: plat.os, tunnel: () => tunnel.status(), restart: () => void stop(75), watchUpdates: !healthCheck, admin: !healthCheck,
    ...(relayConfig ? { relay: { config: relayConfig, status: () => relay?.status() ?? { connected: false, via: null, since: null } }, onRotate: () => relay?.rekey() } : {}),
  });
  if (!healthCheck) tunnel.start();
  if (relayConfig) {
    relay = new RelayHost({ config, relay: relayConfig, port: server.port, onBadKey: (ip) => server!.guard.fail(ip), log: (l) => console.log(l) });
    relay.start();
  }
  console.log(`[rc] listening on 127.0.0.1:${server.port} (${plat.os})`);
  if (server.adminPort) console.log(`[rc] admin portal on 127.0.0.1:${server.adminPort} (run rc admin to open it)`);
  async function stop(code: number) {
    console.log('[rc] stopping');
    tunnel.stop();
    relay?.stop();
    sessions.endAll();
    await awake.shutdown();
    await server!.close();
    process.exit(code);
  }
  process.on('SIGTERM', () => void stop(0));
  process.on('SIGINT', () => void stop(0));
}

async function tunnel() {
  const bin = findCloudflared(rcHome(), whichBin);
  if (!bin) {
    console.error(`cloudflared is not installed. Run rc install, or: ${INSTALL_HINT}`);
    process.exit(1);
  }
  const config = loadConfig();
  let child: ReturnType<typeof spawn> | null = null;
  const tracked = ((cmd: string, args: string[], opts: any) => (child = spawn(cmd, args, opts))) as typeof spawn;
  // With a tunnel running, its exit ends us; between two tries there is none, so leave right away.
  const end = () => { if (child && child.exitCode === null && child.signalCode === null) child.kill(); else process.exit(0); };
  process.on('SIGTERM', end);
  process.on('SIGINT', end);
  const code = await keepTunnel((protocol) => runTunnel({ bin, port: config.port, metricsPort: TUNNEL_METRICS_PORT, stateFile: stateFile(), spawn: tracked, protocol }));
  process.exit(code);
}

const pidFile = () => join(rcHome(), SUPERVISE_PID_FILE);

function superviseCmd() {
  if (!claimSupervisor(pidFile())) {
    console.error('[rc] another rc supervise is already running');
    process.exit(0);
  }
  const fd = openSync(join(rcHome(), LOG_FILE), 'a');
  const logged = ((cmd: string, args: string[], opts: any) => spawn(cmd, args, { ...opts, stdio: ['ignore', fd, fd], windowsHide: true })) as typeof spawn;
  const s = supervise([{ name: 'daemon', args: ['start'] }, { name: 'tunnel', args: ['tunnel'] }], logged);
  const end = () => { s.stop(); try { unlinkSync(pidFile()); } catch {} setTimeout(() => process.exit(0), 500); };
  process.on('SIGTERM', end);
  process.on('SIGINT', end);
}

async function pair(): Promise<boolean> {
  const config = loadConfig();
  const relay = loadRelay(rcHome());
  const { url } = await watch().refresh();
  if (!url && !relay) {
    console.error("The tunnel isn't up yet. Run rc install (or rc status to see why), then rc pair again.");
    return false;
  }
  const payload = pairPayload(config, url, relay);
  console.log('Scan this with the Remote Control app (Settings → Scan a new pairing code):\n');
  qrcode.generate(payload, { small: true });
  console.log('\nOr choose "Enter code instead" and paste:\n');
  console.log(payload);
  console.log('\nKeep this code private — it lets a phone control this computer.');
  console.log(relay
    ? 'You only need to scan once: the relay keeps the same address, and the phone learns new tunnel addresses by itself.'
    : 'The address changes when this computer restarts — run rc pair again then. To scan only once, set up the relay: rc relay setup');
  return true;
}

/** `rc relay setup | status | off`: the second way to this computer, for networks that block the tunnel. */
async function relayCmd(what: string | undefined): Promise<number> {
  const config = loadConfig();
  if (what === 'setup') {
    if (!(await setupRelay(rcHome(), config.token, join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'relay')))) return 1;
    console.log('Next: restart rc so it connects to the relay, then run rc pair and scan the code once more.');
    return 0;
  }
  if (what === 'status') { console.log(await relayLine(config.token)); return 0; }
  if (what === 'off') {
    console.log(removeRelay(rcHome()) ? 'The relay is off after the next restart of rc. It is still in your Cloudflare account; delete the Worker "rc-relay" there if you no longer want it.' : 'No relay is set up.');
    return 0;
  }
  console.log('Usage: rc relay <setup|status|off>');
  return 1;
}

async function relayLine(token: string): Promise<string> {
  const r = loadRelay(rcHome());
  if (!r) return 'not set up — rc relay setup';
  const a = await askRelay(r, token);
  if (!a.ok) return `${r.url} — ${a.status === 404 ? 'refuses the key; run rc relay setup again' : 'NOT reachable from this network'}`;
  return `${r.url} — ${a.computer ? `connected, ${a.phones} phone${a.phones === 1 ? '' : 's'}` : 'reachable, but rc is not connected to it (restart rc)'}`;
}

/** Opens the admin portal: writes a one-time code (valid 60 s) that the page trades for a login. The pairing token is never printed. */
async function admin() {
  const config = loadConfig();
  if (config.adminPortal === false) {
    console.error('The admin portal is turned off ("adminPortal": false in config.json).');
    process.exit(1);
  }
  const port = config.adminPort ?? ADMIN_PORT;
  const up = await fetch(`http://localhost:${port}/`, { signal: AbortSignal.timeout(3_000) }).then((r) => r.ok, () => false);
  if (!up) {
    console.error(`The admin portal is not answering on port ${port}. Is rc running? Try rc status, then rc supervise.`);
    console.error('If rc was started before this version was installed, restart it so it loads the portal.');
    process.exit(1);
  }
  const { url } = writeLaunch(rcHome(), port);
  const opened = openBrowser(url, plat.os);
  console.log(opened ? 'Opening the admin portal in your browser. This link works once, for 60 seconds:' : 'Open this link in a browser on this computer. It works once, for 60 seconds:');
  console.log(`\n  ${url}\n`);
  console.log('Use localhost (not a phone or another computer): the portal only answers on this computer.');
}

async function status() {
  const config = loadConfig();
  const [kiro, claude, t, installed] = await Promise.all([kiroAdapter.detect(), claudeAdapter.detect(), watch().refresh(), plat.service().installed()]);
  const svc = plat.service();
  const awake = plat.awake();
  console.log(`Computer:   ${config.name} (${plat.os})`);
  console.log(`Tunnel:     ${t.url ? `${t.url} — ${t.healthy ? 'reachable' : 'NOT reachable yet'}` : 'not running — rc install'}`);
  console.log(`Relay:      ${await relayLine(config.token)}`);
  console.log(`Port:       ${config.port} (127.0.0.1 only)`);
  console.log(`kiro-cli:   ${kiro.installed ? `${kiro.version} (${kiro.loggedIn ? 'logged in' : 'NOT logged in — run kiro-cli login'})` : 'not installed'}`);
  console.log(`Claude:     ${claude.installed ? `${claude.version} (${claude.loggedIn ? 'logged in' : 'NOT logged in — run claude auth login'})` : 'not installed'}`);
  console.log(`Background: ${installed ? `starts at login (${svc.kind})` : 'not installed — run rc install'}`);
  console.log(`Keep awake: ${awake?.method ?? 'not available'} while tasks run`);
  console.log(
    `Lid-close:  ${plat.os === 'mac' ? (existsSync(SUDOERS_FILE) ? 'allowed' : 'not set up (keep the lid open while tasks run)') : 'tried when tasks run — the app shows whether it worked'}`,
  );
  const log = join(rcHome(), LOG_FILE);
  if (existsSync(log) && readFileSync(log, 'utf8').slice(-200_000).includes('[rc] ALARM')) {
    console.log('\n⚠  Many wrong pairing codes were tried recently. If this keeps happening, delete config.json in ~/.remote-control, run rc install and pair again.');
  }
}

async function ensureCloudflared(): Promise<boolean> {
  if (findCloudflared(rcHome(), whichBin)) return true;
  const a = await ask("cloudflared isn't installed. Download it from Cloudflare's GitHub releases into ~/.remote-control/bin? [Y/n] ");
  if (a === 'n' || a === 'no') {
    console.log(`Install it yourself (${INSTALL_HINT}), then run rc install again.`);
    return false;
  }
  const p = await downloadCloudflared(plat.os, arch(), rcHome());
  console.log(`Installed ${p}`);
  return true;
}

async function macLidRule() {
  if (plat.os !== 'mac' || existsSync(SUDOERS_FILE)) return;
  const line = sudoersLine(userInfo().username);
  console.log('\nOptional (needs an admin password): let tasks keep running if the lid is closed.');
  console.log('This adds one sudo rule that only allows turning lid-close sleep on and off:\n');
  console.log(`  ${line}\n`);
  const a = await ask('Add it now? [y/N] ');
  if (a !== 'y' && a !== 'yes') return void console.log('Skipped. Tasks still run while the lid is open.');
  const tmp = join(tmpdir(), `rc-sudoers-${process.pid}`);
  writeFileSync(tmp, line + '\n', { mode: 0o440 });
  const ok =
    spawnSync('sudo', ['visudo', '-cf', tmp], { stdio: 'inherit' }).status === 0 &&
    spawnSync('sudo', ['install', '-m', '0440', '-o', 'root', '-g', 'wheel', tmp, SUDOERS_FILE], { stdio: 'inherit' }).status === 0;
  unlinkSync(tmp);
  console.log(ok ? 'Done. Tasks keep running with the lid closed.' : 'Could not add the rule. Tasks still run while the lid is open.');
}

async function install() {
  if (!(await ensureCloudflared())) process.exit(1);
  const svc = plat.service();
  if (stopSupervisor(pidFile())) await new Promise((r) => setTimeout(r, 1_500)); // let the old one release its ports
  await svc.install({ node: process.execPath, rc: realpathSync(process.argv[1]), log: join(rcHome(), LOG_FILE), path: process.env.PATH ?? '/usr/bin:/bin' });
  console.log(`rc now runs in the background and starts at login (${svc.kind}). Logs: ${join(rcHome(), LOG_FILE)}`);
  if (svc.kind === 'systemd') console.log('Tip: `loginctl enable-linger $USER` keeps it running when you are logged out.');
  await macLidRule();
  doneAsking();
  process.stdout.write('\nWaiting for the tunnel');
  for (let i = 0; i < 15; i++) {
    if ((await watch().refresh()).url) break;
    process.stdout.write('.');
    await new Promise((r) => setTimeout(r, 2_000));
  }
  console.log('\n');
  if (!(await pair())) process.exit(1);
}

async function uninstall() {
  await plat.service().uninstall();
  stopSupervisor(pidFile());
  await plat.awake()?.recover();
  console.log('Background services removed.');
  if (plat.os === 'mac' && existsSync(SUDOERS_FILE)) console.log(`To remove the lid-close rule: sudo rm ${SUDOERS_FILE}`);
}

const cmd = process.argv[2];
switch (cmd) {
  case 'start': await start(); break;
  case 'tunnel': await tunnel(); break;
  case 'supervise': superviseCmd(); break;
  case 'pair': if (!(await pair())) process.exit(1); break;
  case 'relay': process.exitCode = await relayCmd(process.argv[3]); break;
  case 'admin': await admin(); break;
  case 'status': await status(); break;
  case 'install': await install(); break;
  case 'uninstall': await uninstall(); break;
  case 'update': { const code = await updateCommand(process.argv.slice(3), ask); doneAsking(); process.exit(code); }
  default:
    console.log('Usage: rc <start|tunnel|supervise|pair|relay <setup|status|off>|admin|status|install|uninstall|update [--check] [--force] [-y]>');
    process.exit(cmd ? 1 : 0);
}
