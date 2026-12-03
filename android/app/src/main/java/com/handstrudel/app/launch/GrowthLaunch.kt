package com.handstrudel.app.launch

import android.content.Context
import com.handstrudel.app.AppServices

/**
 * Growth's launch hook (1.0.2, docs/android-1.0.2-parity.md 3.2 "Launch hooks"). Owner: growth.
 * Called once per process at the end of `AppServices.create`, last of the five. For
 * `LinkHooks.inviteCapture` (so an invite link that launches the app is captured before the
 * first screen) and the `PostEvents.published` collector. Stub: nothing to start.
 *
 * [services] is complete; the navigator does not exist yet. Reach it later through
 * `(app as HandStrudelApplication).navigator` from inside a callback, never during this call.
 * Work that belongs to the UI's lifetime (alerts, sheets, refresh on foreground) goes in
 * `GrowthSlots.RootHost` instead.
 */
object GrowthLaunch {
    fun start(app: Context, services: AppServices) = Unit
}
