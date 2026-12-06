package com.handstrudel.app.launch

import android.content.Context
import com.handstrudel.app.AppServices

/**
 * Ai's launch hook (1.0.3, docs/android-1.0.3-parity.md 3.9). Owner: ai.
 * Called once per process at the end of `AppServices.create`, last of the nine hooks.
 * Stub: nothing to start, and nothing is required here; it is available for the client holder.
 *
 * [services] is complete; the navigator does not exist yet. Cheap, never throws, and never
 * talks to the network.
 */
object AiLaunch {
    fun start(app: Context, services: AppServices) = Unit
}
