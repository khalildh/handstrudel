package com.handstrudel.app.launch

import android.content.Context
import com.handstrudel.app.AppServices

/**
 * Remote's launch hook (1.0.3, docs/android-1.0.3-parity.md 3.9). Owner: remote.
 * Called once per process at the end of `AppServices.create`, after [InstrumentsLaunch.start].
 * Stub: nothing to start. Remote builds its config and catalogue stores here from their caches
 * and calls `RemoteKeys.setLaunchFeedPageSize`, `RemoteKeys.publish` and
 * `InstalledInstruments.setCatalog`. No network here: the first fetch is triggered by
 * `RemoteSlots.UpdateGate`.
 *
 * [services] is complete; the navigator does not exist yet. Cheap and never throws.
 */
object RemoteLaunch {
    fun start(app: Context, services: AppServices) = Unit
}
