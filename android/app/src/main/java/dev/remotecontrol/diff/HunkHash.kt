package dev.remotecontrol.diff

import dev.remotecontrol.model.Hunk
import java.security.MessageDigest

/** sha1 of the hunk from its `@@` line (daemon: splitHunks) — tells the daemon exactly which hunk to revert. */
fun hunkHash(h: Hunk): String =
    MessageDigest.getInstance("SHA-1").digest(h.raw.toByteArray()).joinToString("") { "%02x".format(it) }
