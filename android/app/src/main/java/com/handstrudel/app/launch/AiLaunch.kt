package com.handstrudel.app.launch

import android.content.Context
import com.handstrudel.ai.AIInstruments
import com.handstrudel.app.AppServices
import com.handstrudel.app.SharedPrefsStore

/**
 * Ai's launch hook (1.0.3, docs/android-1.0.3-parity.md 3.9). Owner: ai.
 * Called once per process at the end of `AppServices.create`, last of the nine hooks.
 * Installs the stored consent and debug switches of "Make an instrument". The client is built
 * lazily on first use from `SocialServices.current`.
 *
 * [services] is complete; the navigator does not exist yet. Cheap, never throws, and never
 * talks to the network.
 */
object AiLaunch {
    @Suppress("UNUSED_PARAMETER")
    fun start(app: Context, services: AppServices) {
        runCatching { AIInstruments.install(SharedPrefsStore(app)) }
    }
}
