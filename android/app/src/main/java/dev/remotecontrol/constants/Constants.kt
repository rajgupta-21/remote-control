package dev.remotecontrol.constants

/** Every tunable the app uses. Keep in sync with daemon/src/constants/index.ts where noted. */
object Constants {
    // protocol (daemon: PROTOCOL_VERSION, WS_PATH, CLOSE_UNAUTHORIZED)
    const val PROTOCOL_VERSION = 2
    const val WS_PATH = "/v1"
    const val CLOSE_UNAUTHORIZED = 4401

    // connection
    const val REQUEST_TIMEOUT_MS = 15_000L
    const val PING_INTERVAL_MS = 20_000L
    const val BACKOFF_BASE_MS = 1_000L
    const val BACKOFF_MAX_MS = 30_000L
    const val BACKOFF_JITTER = 0.2
    const val ASLEEP_AFTER_FAILURES = 3
    const val ADDRESS_GONE_AFTER_MS = 30_000L // tunnel host stopped resolving / Cloudflare 530 for this long → "address changed"
    const val HTTP_TUNNEL_GONE = 530
    const val ACTION_CONNECT_WAIT_MS = 8_000L

    // pairing (daemon: PairPayload)
    const val PAIR_VERSION = 2
    const val TOKEN_HEX_LENGTH = 64
    const val KEYSTORE_ALIAS = "rc-token"

    // UI behaviour
    const val RECENT_DONE_MS = 10 * 60 * 1000L // "Running" keeps finished sessions this long
    const val TOOL_OUTPUT_PREVIEW_LINES = 40
    const val USAGE_DAYS = 7
    const val PAYLOAD_CAP_KB = 256 // daemon: FILE_READ_CAP / DIFF_CAP

    // notifications
    const val CHANNEL_LIVE = "live"
    const val CHANNEL_APPROVAL = "approval"
    const val CHANNEL_EVENTS = "events"
    const val NOTIFY_ID_LIVE = 1
}
