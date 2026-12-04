#!/usr/bin/env node
// rc — Remote Control daemon CLI: start | pair | status | install | uninstall
import { spawn, spawnSync, execFile } from 'node:child_process';
import { existsSync, mkdirSync, realpathSync, unlinkSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir, userInfo } from 'node:os';
import { join } from 'node:path';
import { createInterface } from 'node:readline/promises';
import qrcode from 'qrcode-terminal';
import { loadConfig, rcHome } from '../src/config.ts';
import { SessionManager } from '../src/sessions.ts';
import { Awake } from '../src/awake.ts';
import { startServer } from '../src/server.ts';
import { tailscaleIp } from '../src/net.ts';
import { pairPayload } from '../src/pair.ts';
import { plist, sudoersLine } from '../src/launchd.ts';
import { kiroAdapter } from '../src/adapters/kiro.ts';
import { claudeAdapter } from '../src/adapters/claude.ts';
import { LAUNCHD_LABEL, LOCALHOST, LOG_FILE, SESSIONS_DIRNAME, SUDOERS_FILE, TAILSCALE_RETRY_MS } from '../src/constants/index.ts';
import type { ExecFn } from '../src/types/index.ts';

const adapters = [kiroAdapter, claudeAdapter];
const plistPath = join(homedir(), 'Library', 'LaunchAgents', `${LAUNCHD_LABEL}.plist`);
const uid = process.getuid?.() ?? 501;

const exec: ExecFn = (cmd, args) =>
  new Promise((resolve) => execFile(cmd, args, (err) => resolve({ code: err ? 1 : 0 })));

async function start() {
  const config = loadConfig();
  const awake = new Awake(exec, spawn);
  await awake.init();
  const ts = tailscaleIp();
  const hosts = ts ? [ts, LOCALHOST] : [LOCALHOST];
  if (!ts) {
    console.warn('[rc] No Tailscale address yet — listening on 127.0.0.1 only. Will restart once Tailscale is up.');
    // launchd (KeepAlive) restarts us; exiting is the simplest way to re-bind on the new address.
    const t = setInterval(() => {
      if (tailscaleIp() && sessions.list().every((x) => x.state !== 'working' && x.state !== 'needs_you')) {
        console.log('[rc] Tailscale is up — restarting to listen on it');
        clearInterval(t);
        void stop(75);
      }
    }, TAILSCALE_RETRY_MS);
  }
  const sessions = new SessionManager({ adapters, dir: join(rcHome(), SESSIONS_DIRNAME) });
  const server = await startServer({ config, sessions, awake, adapters, hosts });
  console.log(`[rc] listening on ${hosts.map((h) => `${h}:${server.port}`).join(', ')}`);
  async function stop(code: number) {
    console.log('[rc] stopping');
    sessions.endAll();
    await awake.set(false);
    await server.close();
    process.exit(code);
  }
  process.on('SIGTERM', () => void stop(0));
  process.on('SIGINT', () => void stop(0));
}

function pair() {
  const config = loadConfig();
  const ts = tailscaleIp();
  if (!ts) {
    console.error('Tailscale is not running on this Mac. Open Tailscale, sign in, then run `rc pair` again.');
    process.exit(1);
  }
  const payload = pairPayload(config, ts);
  console.log('Scan this with the Remote Control app (Settings → Pair a computer):\n');
  qrcode.generate(payload, { small: true });
  console.log('\nOr choose "Enter code instead" and paste:\n');
  console.log(payload);
  console.log('\nKeep this code private — it lets a phone control this computer.');
}

async function status() {
  const config = loadConfig();
  const kiro = await kiroAdapter.detect();
  const claude = await claudeAdapter.detect();
  const loaded = spawnSync('launchctl', ['print', `gui/${uid}/${LAUNCHD_LABEL}`], { stdio: 'ignore' }).status === 0;
  console.log(`Computer:   ${config.name}`);
  console.log(`Tailscale:  ${tailscaleIp() ?? 'not running'}`);
  console.log(`Port:       ${config.port}`);
  console.log(`kiro-cli:   ${kiro.installed ? `${kiro.version} (${kiro.loggedIn ? 'logged in' : 'NOT logged in — run kiro-cli login'})` : 'not installed'}`);
  console.log(`Claude:     ${claude.installed ? `${claude.version} (${claude.loggedIn ? 'logged in' : 'NOT logged in — run claude auth login'})` : 'not installed'}`);
  console.log(`Background: ${loaded ? 'running at login (LaunchAgent loaded)' : 'not installed — run rc install'}`);
  console.log(`Lid-closed: ${existsSync(SUDOERS_FILE) ? 'allowed' : 'not set up (keep the lid open while tasks run)'}`);
}

async function install() {
  const log = join(rcHome(), LOG_FILE);
  const rcPath = realpathSync(process.argv[1]);
  mkdirSync(join(homedir(), 'Library', 'LaunchAgents'), { recursive: true });
  writeFileSync(plistPath, plist(process.execPath, rcPath, log));
  spawnSync('launchctl', ['bootout', `gui/${uid}/${LAUNCHD_LABEL}`], { stdio: 'ignore' });
  const r = spawnSync('launchctl', ['bootstrap', `gui/${uid}`, plistPath], { stdio: 'inherit' });
  if (r.status !== 0) {
    console.error('Could not register the background service with launchctl.');
    process.exit(1);
  }
  console.log(`rc now runs in the background and starts at login. Logs: ${log}`);

  if (existsSync(SUDOERS_FILE)) return;
  const line = sudoersLine(userInfo().username);
  console.log('\nOptional: let tasks keep running if the lid is closed.');
  console.log('This adds one sudo rule that only allows turning lid-close sleep on and off:\n');
  console.log(`  ${line}\n`);
  const rl = createInterface({ input: process.stdin, output: process.stdout });
  const answer = (await rl.question('Add it now? You will be asked for your Mac password. [y/N] ')).trim().toLowerCase();
  rl.close();
  if (answer !== 'y' && answer !== 'yes') {
    console.log('Skipped. Tasks still run while the lid is open.');
    return;
  }
  const tmp = join(tmpdir(), `rc-sudoers-${process.pid}`);
  writeFileSync(tmp, line + '\n', { mode: 0o440 });
  const ok =
    spawnSync('sudo', ['visudo', '-cf', tmp], { stdio: 'inherit' }).status === 0 &&
    spawnSync('sudo', ['install', '-m', '0440', '-o', 'root', '-g', 'wheel', tmp, SUDOERS_FILE], { stdio: 'inherit' }).status === 0;
  unlinkSync(tmp);
  console.log(ok ? 'Done. Tasks keep running with the lid closed.' : 'Could not add the rule. Tasks still run while the lid is open.');
}

function uninstall() {
  spawnSync('launchctl', ['bootout', `gui/${uid}/${LAUNCHD_LABEL}`], { stdio: 'ignore' });
  if (existsSync(plistPath)) unlinkSync(plistPath);
  console.log('Background service removed.');
  if (existsSync(SUDOERS_FILE)) console.log(`To remove the lid-close rule: sudo rm ${SUDOERS_FILE}`);
}

const cmd = process.argv[2];
switch (cmd) {
  case 'start': await start(); break;
  case 'pair': pair(); break;
  case 'status': await status(); break;
  case 'install': await install(); break;
  case 'uninstall': uninstall(); break;
  default:
    console.log('Usage: rc <start|pair|status|install|uninstall>');
    process.exit(cmd ? 1 : 0);
}
