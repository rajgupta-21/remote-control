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
/** A tunnel address is lost for good when cloudflared is restarted, so the tunnel must stay unreachable this long (while cloudflared says it is connected) before rc does that. Edge reconnects take seconds to a minute or two. */
export const TUNNEL_UNHEALTHY_RESTART_MS = 10 * 60_000;

// Relay (relay/src/index.ts): the way through firewalls that block the tunnel's port 7844
export const RELAY_OPEN_TIMEOUT_MS = 10_000;
export const RELAY_PING_MS = 20_000; // two unanswered pings: the network changed, connect again
export const RELAY_POLL_TIMEOUT_MS = 35_000; // the relay holds a waiting request for 20 s
export const RELAY_BACKOFF_MS = [1_000, 2_000, 5_000, 10_000, 20_000, 30_000];
export const RELAY_PHONE_SILENT_MS = 75_000;
export const RELAY_REKEY_MS = 1_000;
export const RELAY_FILE = 'relay.json';
/** A code from `rc pair` adds one phone, within this time. */
export const PAIR_CODE_TTL_MS = 10 * 60_000;
export const PHONE_NAME_MAX = 40;

// the browser a session works in (browser/)
export const BROWSER_IDLE_MS = 10 * 60_000; // nobody uses or watches it: it is closed (it needs 400 to 800 MB)
export const BROWSER_WAIT_IDLE_MS = 60 * 60_000; // the person has it, or was asked to take it
export const BROWSER_APPROVAL_MS = 4 * 60_000; // Claude Code ends a tool call that is silent for five minutes
export const BROWSER_STEPS_KEEP = 40;
/** A repeated request with the same `reqId` gets the first one's answer for this long. */
export const REQUEST_ID_KEEP_MS = 10 * 60_000;

export const TUNNEL_FETCH_TIMEOUT_MS = 5_000;
/** Failed dials, with none that ever worked, before rc tunnel tries UDP instead of TCP. About two minutes. */
export const TUNNEL_REFUSED_BEFORE_SWITCH = 5;
/** Both blocked: wait this long before trying both again (each try takes a new address). */
export const TUNNEL_BOTH_BLOCKED_WAIT_MS = 5 * 60_000;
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
/** Every folder that has Design boards (see boardfolders.ts), under the daemon's home folder. */
export const BOARD_FOLDERS_FILE = 'board-folders.json';
export const EVENT_LOG_MEM_CAP = 5000;

// Sessions
export const IDLE_TIMEOUT_MS = 60 * 60 * 1000; // owner decision: 1 hour
export const TITLE_MAX_CHARS = 60;
/** Claude gets this long to name a new session from its first prompt; a late title isn't worth waiting for. */
export const TITLE_AI_TIMEOUT_MS = 30_000;
/** The first prompt is cut to this many characters before it is sent to be named. */
export const TITLE_PROMPT_MAX = 2_000;
/** The title of a session until one has been written for it (never the folder name or the cut-off prompt). */
export const NEW_SESSION_TITLE = 'New session';
/** The title is written again after these prompts, so it keeps describing the whole session. A failed call is retried on the next prompt. */
export const TITLE_REWRITE_AT_PROMPTS = [3, 6];
/** How many of the latest prompts the title is written from, and how much of each when there are several. */
export const TITLE_CONTEXT_PROMPTS = 6;
export const TITLE_PROMPT_EACH_MAX = 500;
export const PROMPT_QUEUE_MAX = 5;
export const ACTIVE_STATES = ['working', 'needs_you'] as const;
/** Context fill (percent) at which rc asks Claude to compact once its turn has ended. */
export const CONTEXT_COMPACT_PCT = 80;
/** Below this the automatic compaction is armed again (at most once per crossing). */
export const CONTEXT_REARM_PCT = 60;
/** A CLI tidied its own context (Kiro at 80%, Claude when idle): fill was at least this, and fell by at least DROP_BY points. */
export const CONTEXT_DROP_FROM = 30;
export const CONTEXT_DROP_BY = 20;
/** The hint sent with Claude's /compact. */
export const COMPACT_HINT = 'Keep what the current task needs: the goal, decisions made, files being changed and open problems. Drop old tool output, finished work and anything no longer used.';
/** A usage limit without a reset time is tried again after this long. */
export const LIMIT_UNKNOWN_RESET_MS = 60 * 60 * 1000;
/** The failed prompt is sent again this long after the limit resets (clocks differ a little). */
export const LIMIT_RESET_SLACK_MS = 60_000;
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
/** Topics of the machine-level `notice` event (one phone notification each). Later phases send these. */
export const NOTICE_TOPICS = ['schedule_run', 'board_comment', 'update_available', 'browser'] as const;
/** Caps on notice text: some of it (board comments) comes from outside, and a notification shows little anyway. */
export const NOTICE_TITLE_MAX = 100;
export const NOTICE_TEXT_MAX = 500;
export const NOTICE_REF_MAX = 128;
/** Every optional protocol feature name, including ones planned but not built yet. Use these, never string literals. */
export const FEATURE = {
  sendNow: 'sendNow',
  lidTimeout: 'lidTimeout',
  newSessionTitle: 'newSessionTitle',
  questions: 'questions',
  update: 'update', // rc update from the app
  schedules: 'schedules', // scheduler
  boards: 'boards', // design boards
  boardShare: 'boardShare', // client board links
  boardAi: 'boardAi', // board AI helpers and board to code
  recap: 'recap', // while-you-were-away summary
  webhooks: 'webhooks', // signed webhook trigger for schedules
  globalLists: 'globalLists', // designList / boardList with {all: true} list every known project
  knowledge: 'knowledge', // knowledge graph (chats, code, designs, notes) and memory for new sessions
  notes: 'notes', // written notes in the vault: notes* / note* requests, `notes` in knowledgeGraph
  memoryLine: 'memoryLine', // `memory` session event: what a new session was told about the project
  contextMeter: 'contextMeter', // SessionSummary.context and the `context_tidied` event
  failover: 'failover', // `failover` and `limit` session events: usage limits switch CLI or wait for the reset
  codeMap: 'codeMap', // code_* tools for sessions; `repos` on knowledgeGraph adds repo nodes and repo→repo edges
  containers: 'containers', // Docker containers and compose projects; containerList reports whether Docker is there
  sealedTunnel: 'sealedTunnel', // the phone may seal everything on the tunnel too, as on the relay
  phones: 'phones', // every phone has its own key; phoneList / phoneRemove
  browser: 'browser', // sessions have a browser the phone can watch live and take over
  rules: 'rules', // Library → Rules: read/edit CLAUDE.md (mirrored to kiro steering), add a rule, list/delete Claude's memories
} as const;
/** Optional features this daemon offers; the phone shows their UI only when listed. Add a name only once it works. */
export const FEATURES: string[] = [FEATURE.sendNow, FEATURE.lidTimeout, FEATURE.newSessionTitle, FEATURE.questions, FEATURE.update, FEATURE.schedules, FEATURE.boards, FEATURE.boardShare, FEATURE.boardAi, FEATURE.recap, FEATURE.webhooks, FEATURE.globalLists, FEATURE.knowledge, FEATURE.notes, FEATURE.memoryLine, FEATURE.contextMeter, FEATURE.failover, FEATURE.codeMap, FEATURE.containers, FEATURE.rules, FEATURE.sealedTunnel, FEATURE.phones, FEATURE.browser];

// Containers (docker CLI)
export const DOCKER_QUERY_TIMEOUT_MS = 20_000; // ps, inspect, stats, df
export const DOCKER_ACTION_TIMEOUT_MS = 2 * 60_000; // start, stop, restart, rm (stop waits up to 10 s per container)
export const DOCKER_JOB_TIMEOUT_MS = 10 * 60_000; // create (image pull), pull, compose actions
export const DOCKER_JOB_KEEP_MS = 30 * 60_000; // finished jobs stay readable this long
export const DOCKER_STATE_CACHE_MS = 5_000; // actions re-check "is docker running" at most this often
export const DOCKER_DF_CACHE_MS = 60_000; // volume sizes (docker system df -v takes about a second)
export const DOCKER_LOGS_MAX = 4; // log streams at once
export const DOCKER_LOGS_IDLE_MS = 10 * 60_000; // a stream with no output this long stops
export const DOCKER_LOGS_FLUSH_MS = 200; // log lines are batched into one event this often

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
/** `git rev-parse` for Machine.version, run once at startup. */
export const GIT_VERSION_TIMEOUT_MS = 3_000;

// rc update
/** git fetch, npm ci and the typecheck each get this long. */
export const UPDATE_CMD_TIMEOUT_MS = 5 * 60_000;
/** How long the new code may take to answer /healthz on a spare port. */
export const UPDATE_HEALTH_TIMEOUT_MS = 30_000;
export const UPDATE_COMMITS_MAX = 50;
/** Background "is there an update?" check while the daemon runs. */
export const UPDATE_CHECK_EVERY_MS = 12 * 3_600_000;
/** Time for the final progress event to reach the phone before the daemon exits. */
export const UPDATE_RESTART_DELAY_MS = 1_000;

// Scheduler
export const SCHEDULES_FILE = 'schedules.json';
export const RUNS_FILE = 'runs.json';
export const RUNS_KEEP = 500;
export const REPORTS_KEEP = 14;
/** Owner decision (roadmap §7): at most this many scheduled runs at once. */
export const SCHEDULE_MAX_CONCURRENT = 2;
export const SCHEDULE_TICK_MS = 30_000;
/** Event rules (commits, files, tests) are checked this often. */
export const SCHEDULE_TRIGGER_MS = 60_000;
/** A time run more than this late counts as missed (computer asleep, rc stopped). */
export const SCHEDULE_MISSED_GRACE_MS = 2 * 60_000;
export const SCHEDULE_STEPS_MAX = 10;
export const SCHEDULE_PROMPT_MAX = 8_000;
export const SCHEDULE_NAME_MAX = 80;
export const SCHEDULE_DEFAULT_MINUTES = 30;
export const SCHEDULE_MAX_MINUTES = 480;
export const SCHEDULE_DEFAULT_APPROVAL_MIN = 30;
export const SCHEDULE_FILES_MAX = 20;
export const SCHEDULE_TEST_MIN_EVERY = 5;
export const RUN_COST_POLL_MS = 15_000;
/** The previous step's reply passed to the next step is cut to this length. */
export const RUN_SUMMARY_MAX = 2_000;
export const TRIGGER_FILES_CAP = 5_000;
export const TRIGGER_TEST_TIMEOUT_MS = 10 * 60_000;
export const TRIGGER_TEST_OUTPUT_TAIL = 3_000;
/** One webhook call per schedule per this long. */
export const WEBHOOK_MIN_GAP_MS = 10_000;
export const WEBHOOK_MAX_BODY = 64 * 1024;
export const WEBHOOK_BODY_IN_PROMPT = 4_000;

// Boards
export const BOARD_FRAMES_MAX = 200;
export const BOARD_LINKS_MAX = 500;
export const BOARD_COMMENTS_MAX = 2_000;
export const BOARD_COMMENT_MAX = 4_000;
export const BOARD_TITLE_MAX = 200;
/** One design added by a session's `design_add` tool: UTF-8 bytes of its HTML. */
export const DESIGN_HTML_MAX = 2 * 1024 * 1024;
export const BOARD_NAME_MAX = 60;
export const BOARD_NODES_MAX = 2_000;
export const BOARD_IMAGE_MAX = 2 * 1024 * 1024;
export const BOARD_OPS_MAX = 100;
export const BOARD_VERSIONS_KEEP = 50;
// Board links (client collaboration)
export const SHARE_DEFAULT_HOURS = 7 * 24;
export const SHARE_MAX_HOURS = 30 * 24;
export const SHARE_MAX_PAYLOAD = 64 * 1024;
export const SHARE_MAX_VISITORS = 20;
export const SHARE_COMMENTS_PER_MIN = 10;
/** Live cursors are relayed at most this often per visitor. */
export const SHARE_CURSOR_MIN_MS = 50;
/** Link expiry timers are re-armed at most this far ahead (setTimeout's limit is ~24.8 days). */
export const SHARE_TIMER_MAX_MS = 24 * 3_600_000;
/** Making a link: cloudflared must print its address within this long. */
export const SHARE_TUNNEL_TIMEOUT_MS = 30_000;
/** Then we wait at most this long for the new address to resolve on public DNS... */
export const SHARE_DNS_WAIT_MS = 15_000;
/** ...and never past this much in all, so the reply beats the phone's 60 s request timeout. */
export const SHARE_CREATE_BUDGET_MS = 45_000;
/** Largest JSON result an AI helper may write. */
export const BOARD_AI_OUT_MAX = 2 * 1024 * 1024;
/** Time limit for one "build this screen" run. */
export const BOARD_BUILD_MINUTES = 60;
/** An AI helper that has not finished after this long is stopped. */
export const BOARD_AI_TIMEOUT_MS = 20 * 60_000;
export const GIT_LOG_PAGE = 50;
export const TERM_MAX = 8;
export const TERM_RING_BYTES = 256 * 1024;
export const TERM_IDLE_MS = 24 * 3600_000;
export const PORTS_POLL_MS = 10_000;
export const TERM_KEEP_EXITED = 5;

// Knowledge graph
export const KNOWLEDGE_DIRNAME = 'knowledge';
export const KNOWLEDGE_DEFAULT_VAULT = '~/rc-knowledge';
/** Finished jobs (and proposals waiting for "Add to graph") are kept this long. */
export const KNOWLEDGE_JOB_KEEP_MS = 30 * 60_000;
/** Claude gets this long to read one transcript and answer. */
export const KNOWLEDGE_AI_TIMEOUT_MS = 90_000;
/** Transcript sent to Claude: user prompts, each turn's final reply and touched files, cut to this many characters. */
export const KNOWLEDGE_TRANSCRIPT_MAX = 24_000;
/** One user prompt or reply in the transcript is cut to this many characters. */
export const KNOWLEDGE_TURN_TEXT_MAX = 2_000;
/** Existing topic labels passed to Claude so it reuses them. */
export const KNOWLEDGE_TOPICS_IN_PROMPT = 150;
export const KNOWLEDGE_TOPICS_MAX = 8;
export const KNOWLEDGE_DECISIONS_MAX = 10;
export const KNOWLEDGE_LABEL_MAX = 120;
export const KNOWLEDGE_SUMMARY_MAX = 600;
/** Code files parsed per chat (touched files plus their direct in-project imports). */
export const KNOWLEDGE_CODE_FILES_MAX = 60;
export const KNOWLEDGE_CODE_FILE_BYTES = 512 * 1024;
export const KNOWLEDGE_SYMBOLS_MAX = 40;
/** Project notes (CLAUDE.md, README.md, docs/**\/*.md) per project. */
export const KNOWLEDGE_NOTES_MAX = 50;
export const KNOWLEDGE_NOTE_BYTES = 256 * 1024;
/** Rebuild reads at most this many sessions, newest first. */
export const KNOWLEDGE_REBUILD_SESSIONS = 60;
/** Event logs looked at when matching saved ids and designs to chats. */
export const KNOWLEDGE_LOG_SCAN_MAX = 400;
export const KNOWLEDGE_NODES_MAX = 5_000;
export const KNOWLEDGE_EDGES_MAX = 20_000;
/** "After each chat": a session idle this long after its turn ended is added... */
export const KNOWLEDGE_AFTER_CHAT_IDLE_MS = 2 * 60_000;
/** ...at most once per this long. */
export const KNOWLEDGE_AFTER_CHAT_GAP_MS = 15 * 60_000;
export const KNOWLEDGE_DAILY_MS = 24 * 3_600_000;
export const KNOWLEDGE_DAILY_CHECK_MS = 3_600_000;
/** Memory for new sessions: at most this many notes in at most this many characters. */
export const KNOWLEDGE_MEMORY_NOTES = 8;
export const KNOWLEDGE_MEMORY_MAX = 2_000;
export const KNOWLEDGE_VAULT_MANIFEST = '.rc-knowledge-manifest.json';
/** Written notes: folders and files in the vault that rc owns, and how notes are summarised and trashed. */
export const KNOWLEDGE_TRASH_DIR = '.rc-trash';
export const KNOWLEDGE_EXPORT_DIR = '_rc';
export const KNOWLEDGE_PROJECT_MARKER = '.rcproject.json';
export const KNOWLEDGE_NOTE_SUMMARY = 200;
export const KNOWLEDGE_TRASH_DAYS = 30;

// Code map (codemap/): a local, deterministic index of a repo's or workspace's code for the AI's code_* tools
export const CODEMAP_DIRNAME = 'codemap';
/** Larger files are listed but not parsed. */
export const CODEMAP_FILE_BYTES = 512 * 1024;
/** Files per repo the map covers at most (first ones by path). */
export const CODEMAP_FILES_MAX = 30_000;
/** Child repos of a workspace the map covers at most. */
export const CODEMAP_REPOS_MAX = 60;
/** The indexer yields to the event loop after this much work, so the daemon stays responsive. */
export const CODEMAP_SLICE_MS = 25;
/** A query re-indexes changed files itself for at most this long, then leaves the rest to the background. */
export const CODEMAP_QUERY_BUDGET_MS = 1_500;
/** Queries check a repo for changes at most this often. */
export const CODEMAP_CHECK_EVERY_MS = 10_000;
/** Loaded indexes are dropped from memory after this long unused. */
export const CODEMAP_CACHE_MS = 10 * 60_000;
/** Longest answer of a code_* tool, in characters (~1,500 tokens). */
export const CODEMAP_OUT_MAX = 6_000;
/** code_index waits this long for a build before answering "still indexing". */
export const CODEMAP_INDEX_WAIT_MS = 60_000;

// Admin portal (admin/): a web page on its own loopback-only port, never reachable through the tunnel
export const ADMIN_PORT = 7422;
/** Short-lived file `rc admin` writes and the daemon reads once: the hash of the one-time login code. */
export const ADMIN_LAUNCH_FILE = 'admin-launch.json';
export const ADMIN_LAUNCH_TTL_MS = 60_000;
export const ADMIN_SESSION_IDLE_MS = 30 * 60_000;
export const ADMIN_SESSION_MAX_MS = 8 * 60 * 60_000;
export const ADMIN_CONFIRM_TTL_MS = 30_000;
/** Wrong login codes: this many in the window block the exchange for the block time. */
export const ADMIN_CODE_FAIL_LIMIT = 5;
export const ADMIN_CODE_FAIL_WINDOW_MS = 10 * 60_000;
export const ADMIN_CODE_BLOCK_MS = 60_000;
/** Key of the portal's own AuthGuard: every local caller has the same address, so the address is no key. */
export const ADMIN_GUARD_KEY = 'admin';
export const ADMIN_BODY_MAX = 4 * 1024;
export const ADMIN_REQ_PER_SEC = 20;
export const ADMIN_REQUEST_TIMEOUT_MS = 10_000;
export const ADMIN_SSE_MAX = 4;
export const ADMIN_SSE_HEARTBEAT_MS = 15_000;
export const ADMIN_SSE_MAX_AGE_MS = 60 * 60_000;
export const ADMIN_SSE_BUFFER_MAX = 256 * 1024;
export const ADMIN_SSE_MIN_GAP_MS = 1_000;
export const ADMIN_AWAKE_POLL_MS = 5_000;
export const ADMIN_PAUSE_TICK_MS = 5_000;
export const ADMIN_PAUSE_GAP_MS = 30_000;
export const ADMIN_PAUSE_KEEP = 20;
export const ADMIN_SESSION_HEADER = 'x-admin-session';
/** Request headers that only a proxy adds. A request that carries any of them (even empty) did not come from the browser on this computer. */
export const ADMIN_DENY_HEADERS = [
  'cf-connecting-ip', 'cf-ray', 'cf-visitor', 'cf-ipcountry', 'x-forwarded-for', 'x-forwarded-host', 'x-forwarded-proto', 'forwarded', 'true-client-ip', 'cdn-loop', 'via',
];
export const ADMIN_SECURITY_HEADERS: Record<string, string> = {
  'content-security-policy': "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; object-src 'none'",
  'x-frame-options': 'DENY',
  'x-content-type-options': 'nosniff',
  'referrer-policy': 'no-referrer',
  'cache-control': 'no-store, max-age=0',
  'cross-origin-opener-policy': 'same-origin',
  'cross-origin-resource-policy': 'same-origin',
  'permissions-policy': 'camera=(), microphone=(), geolocation=()',
};
export const ADMIN_WEB_DIRNAME = 'admin';
export const ADMIN_LOG_TAIL_BYTES = 256 * 1024;
export const ADMIN_LOG_TAIL_LINES = 1000;
export const ADMIN_LOG_LINE_MAX = 2000;
/** Ports a public preview tunnel may never point at: the daemon itself, cloudflared's metrics and the portal. */
export const PREVIEW_DENIED_PORTS_EXTRA = [TUNNEL_METRICS_PORT, ADMIN_PORT];
export const CONNECTION_HISTORY_FILE = 'connection-history.json';
export const CONNECTION_HISTORY_MAX = 50;
/** A token that was just rotated still answers `unauthorized`, but the old phone's retries are not counted as guesses for this long. */
export const TOKEN_ROTATE_GRACE_MS = 10 * 60_000;
export const POWERLOG_CACHE_MS = 60_000;
export const POWERLOG_FAIL_CACHE_MS = 10_000;
export const POWERLOG_TIMEOUT_MS = 10_000;
export const POWERLOG_MAX_BYTES = 2 * 1024 * 1024;
export const POWERLOG_DAYS = 7;
export const POWERLOG_MAX_EVENTS = 200;
export const PAIR_REVEAL_MS = 60_000;
