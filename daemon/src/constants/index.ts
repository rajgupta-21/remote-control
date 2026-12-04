// Every tunable value the daemon uses lives here. Import from 'constants/index.ts' — never hard-code.

// Network
export const DEFAULT_PORT = 7420;
export const WS_PATH = '/v1';
export const PROTOCOL_VERSION = 1;
export const WS_MAX_PAYLOAD = 1024 * 1024;
export const CLOSE_UNAUTHORIZED = 4401;
export const CLOSE_BAD_JSON = 4400;
export const LOCALHOST = '127.0.0.1';
export const HELLO_TIMEOUT_MS = 10_000;
export const TAILSCALE_RETRY_MS = 30_000;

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
export const ACTIVE_STATES = ['working', 'needs_you'] as const;
/** ACP tool kinds that change files. */
export const EDIT_TOOL_KINDS = new Set(['edit', 'delete', 'move']);
/** ACP tool kinds auto-allowed by "Ask before: Risky actions". */
export const SAFE_TOOL_KINDS = new Set(['read', 'search', 'fetch', 'think']);

// Payload caps
export const FILE_READ_CAP = 256 * 1024;
export const DIFF_CAP = 256 * 1024;
export const BINARY_SNIFF_BYTES = 8192;
export const HIDDEN_ENTRIES = new Set(['.git', 'node_modules', '.DS_Store']);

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

// Keep-awake (macOS)
export const CAFFEINATE_ARGS = ['-i', '-s'];
export const PMSET_PATH = '/usr/bin/pmset';
export const PMSET_DISABLESLEEP = ['-n', PMSET_PATH, '-a', 'disablesleep'];

// LaunchAgent / sudoers
export const LAUNCHD_LABEL = 'dev.remote-control.daemon';
export const SUDOERS_FILE = '/etc/sudoers.d/remote-control';

export const CLIENT_INFO = { name: 'remote-control', version: '0.1.0' };
