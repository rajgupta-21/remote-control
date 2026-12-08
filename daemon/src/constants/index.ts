// Every tunable value the daemon uses lives here. Import from 'constants/index.ts' — never hard-code.

// Network
export const DEFAULT_PORT = 7420;
export const WS_PATH = '/v1';
export const PROTOCOL_VERSION = 2;
export const WS_MAX_PAYLOAD = 8 * 1024 * 1024; // room for an image attachment
export const CLOSE_UNAUTHORIZED = 4401;
export const CLOSE_BAD_JSON = 4400;
export const LOCALHOST = '127.0.0.1';
export const HELLO_TIMEOUT_MS = 5_000;
export const WS_PING_MS = 25_000; // Cloudflare drops idle WebSockets after ~100 s

// Public-URL protection
export const AUTH_FAIL_LIMIT = 5;
export const AUTH_FAIL_WINDOW_MS = 10 * 60 * 1000;
export const AUTH_BLOCK_MS = 60 * 60 * 1000;
export const AUTH_ALARM_LIMIT = 50;
export const AUTH_ALARM_WINDOW_MS = 60 * 60 * 1000;

// Cloudflare tunnel
export const TUNNEL_METRICS_PORT = 7421;
export const TUNNEL_STATE_FILE = 'tunnel.json';
export const TUNNEL_HEALTH_MS = 60_000;
export const TUNNEL_FAILS_BEFORE_RESTART = 3;
export const TUNNEL_FETCH_TIMEOUT_MS = 5_000;
/** "Tunnel not found" replies before rc tunnel gives up on a quick tunnel Cloudflare has deleted. */
export const TUNNEL_GONE_BEFORE_RESTART = 3;
export const CLOUDFLARED_BIN = 'cloudflared';
export const CLOUDFLARED_RELEASES = 'https://github.com/cloudflare/cloudflared/releases/latest/download/';
export const RC_BIN_DIRNAME = 'bin';

// Storage
export const RC_HOME_DIRNAME = '.remote-control';
export const CONFIG_FILE = 'config.json';
export const SESSIONS_DIRNAME = 'sessions';
export const LOG_FILE = 'daemon.log';
export const MAX_RECENT_PROJECTS = 10;
export const EVENT_LOG_MEM_CAP = 5000;

// Sessions
export const IDLE_TIMEOUT_MS = 60 * 60 * 1000; // owner decision: 1 hour
export const TITLE_MAX_CHARS = 60;
export const PROMPT_QUEUE_MAX = 5;
export const ACTIVE_STATES = ['working', 'needs_you'] as const;
/** ACP tool kinds that change files. */
export const EDIT_TOOL_KINDS = new Set(['edit', 'delete', 'move']);
/** ACP tool kinds auto-allowed by "Ask before: Risky actions". */
export const SAFE_TOOL_KINDS = new Set(['read', 'search', 'fetch', 'think']);

// Payload caps
export const ATTACHMENT_MAX_BYTES = 5 * 1024 * 1024;
export const ATTACH_DIR = '.remote-control/attachments';
export const FILE_READ_CAP = 256 * 1024;
export const DIFF_CAP = 256 * 1024;
export const BINARY_SNIFF_BYTES = 8192;
export const HIDDEN_ENTRIES = new Set(['.git', 'node_modules', '.DS_Store']);

// Search
export const SEARCH_MAX_RESULTS = 50;
export const FILE_LIST_CAP = 20_000;
export const FILE_LIST_TTL_MS = 30_000;
export const GREP_MAX_MATCHES = 200;
export const GREP_TIMEOUT_MS = 5_000;
export const GREP_MAX_FILE_BYTES = 1024 * 1024;
export const GREP_TEXT_CHARS = 300;

// Usage
export const USAGE_DEFAULT_DAYS = 7;
export const USAGE_MAX_DAYS = 90;
export const ENDED_SESSION_TTL_MS = 24 * 60 * 60 * 1000;

// CLI detection
export const CLI_DETECT_CACHE_MS = 60_000;
export const CLI_EXEC_TIMEOUT_MS = 15_000;
export const STDERR_TAIL_BYTES = 4096;
export const KIRO_BIN = 'kiro-cli';
export const CLAUDE_BIN = 'claude';
export const CLAUDE_NAME = 'Claude Code';
export const CLAUDE_ACP_PACKAGE = '@agentclientprotocol/claude-agent-acp';

// Keep-awake
export const LID_STATE_FILE = 'lid.json';
/** Minutes the phone may pick for "keep awake after you leave" (0 = always, stored as absent). */
export const LID_TIMEOUT_CHOICES = [15, 30, 60, 120];
/** Optional features this daemon offers; the phone shows their UI only when listed. */
export const FEATURES = ['sendNow', 'lidTimeout', 'newSessionTitle', 'questions'];

// Designs: Tailwind Play CDN, pinned and bundled into each version so designs render offline on the phone
export const TAILWIND_URL = 'https://cdn.tailwindcss.com/3.4.17';
export const TAILWIND_CACHE = 'cache/tailwind-3.4.17.js';
// macOS
export const CAFFEINATE_ARGS = ['-i', '-s'];
export const PMSET_PATH = '/usr/bin/pmset';
export const PMSET_DISABLESLEEP = ['-n', PMSET_PATH, '-a', 'disablesleep'];

// LaunchAgent / sudoers
export const LAUNCHD_LABEL = 'dev.remote-control.daemon';
export const LAUNCHD_TUNNEL_LABEL = 'dev.remote-control.tunnel';
export const SYSTEMD_DAEMON_UNIT = 'remote-control.service';
export const SYSTEMD_TUNNEL_UNIT = 'remote-control-tunnel.service';
export const WIN_RUN_VALUE = 'RemoteControl';
export const SUPERVISE_BACKOFF_MS = [1_000, 5_000, 30_000];
export const SUPERVISE_STABLE_MS = 60_000;
export const SUPERVISE_PID_FILE = 'supervise.pid';
export const SUDOERS_FILE = '/etc/sudoers.d/remote-control';

export const CLIENT_INFO = { name: 'remote-control', version: '0.1.0' };
export const GIT_NET_TIMEOUT_MS = 60_000;
export const GIT_LOG_PAGE = 50;
export const TERM_MAX = 8;
export const TERM_RING_BYTES = 256 * 1024;
export const TERM_IDLE_MS = 24 * 3600_000;
export const PORTS_POLL_MS = 10_000;
export const TERM_KEEP_EXITED = 5;
