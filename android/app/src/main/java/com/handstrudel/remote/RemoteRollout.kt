package com.handstrudel.remote

import java.security.MessageDigest

// Owner: remote (docs/android-1.0.3-parity.md 1.3). Port of iOS `RemoteRollout`. Pinned by
// `shared/remote-config/fixtures/buckets.json` (the pgTAP tests check the same numbers).

/**
 * Percentage rollouts bucketed by a per-install random id. The id stays on the device: the
 * server never sees it.
 */
object RemoteRollout {
    /** uint32 (big-endian) of the first 4 bytes of SHA-256("<key>:<install id>") mod 100. */
    fun bucket(key: String, installId: String): Int {
        val digest = MessageDigest.getInstance("SHA-256").digest("$key:$installId".toByteArray(Charsets.UTF_8))
        var word = 0L
        for (index in 0 until 4) word = (word shl 8) or (digest[index].toLong() and 0xff)
        return (word % 100).toInt()
    }

    /** An install is in a rollout when its bucket for [key] is below [percent]. */
    fun includes(key: String, installId: String, percent: Int): Boolean = bucket(key, installId) < percent
}
