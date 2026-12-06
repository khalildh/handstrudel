package com.handstrudel.remote

import com.handstrudel.app.PrefsStore
import java.util.UUID

// Owner: remote (docs/android-1.0.3-parity.md 1.3 "Store behaviour"). Port of iOS `RemoteInstall`.

/**
 * A random id created on first launch, used only to bucket percentage rollouts on the device.
 * Not an advertising id, not tied to an account, never sent anywhere; reinstalling (or clearing
 * the app's data) resets it.
 */
object RemoteInstall {
    /** The key iOS uses in `UserDefaults`. */
    const val PREFS_KEY = "remoteConfigInstallID"

    fun id(prefs: PrefsStore): String {
        prefs.getString(PREFS_KEY)?.takeIf { it.isNotEmpty() }?.let { return it }
        // iOS `UUID().uuidString` is upper case.
        val fresh = UUID.randomUUID().toString().uppercase()
        prefs.putString(PREFS_KEY, fresh)
        return fresh
    }
}
