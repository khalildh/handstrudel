package com.handstrudel.app.launch

import android.content.Context
import com.handstrudel.app.AppServices
import com.handstrudel.social.instruments.SharingServices

/**
 * Sharing's launch hook (1.0.3, docs/android-1.0.3-parity.md 3.9). Owner: sharing.
 * Called once per process at the end of `AppServices.create`, after [RemoteLaunch.start].
 * Builds sharing's holder ([SharingServices]): the My instruments store (its cache is read on a
 * background thread and then published through `InstalledInstruments.setMine`), sets
 * `MyInstrumentsApi.current`, and installs `LinkHooks.instrumentFile` (so a file that launches
 * the app is handled before the first screen). The store exists even when social is not
 * configured; it then keeps everything on the device. Never throws.
 *
 * [services] is complete; the navigator does not exist yet. The file hook reaches it later
 * through `(app as HandStrudelApplication).navigator`, never during this call. Work that belongs
 * to the UI's lifetime (the screen, following the account) is in `SharingSlots.RootHost`.
 */
object SharingLaunch {
    fun start(app: Context, services: AppServices) {
        runCatching { SharingServices.start(app, services) }
    }
}
