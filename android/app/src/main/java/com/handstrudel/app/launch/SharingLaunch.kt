package com.handstrudel.app.launch

import android.content.Context
import com.handstrudel.app.AppServices

/**
 * Sharing's launch hook (1.0.3, docs/android-1.0.3-parity.md 3.9). Owner: sharing.
 * Called once per process at the end of `AppServices.create`, after [RemoteLaunch.start].
 * Stub: nothing to start. Sharing builds `MyInstrumentsStore` here, sets
 * `MyInstrumentsApi.current`, installs `LinkHooks.instrumentFile` (so a file that launches the
 * app is handled before the first screen) and publishes `InstalledInstruments.setMine`.
 *
 * [services] is complete; the navigator does not exist yet. Reach it later through
 * `(app as HandStrudelApplication).navigator` from inside a callback, never during this call.
 * Work that belongs to the UI's lifetime goes in `SharingSlots.RootHost` instead.
 */
object SharingLaunch {
    fun start(app: Context, services: AppServices) = Unit
}
