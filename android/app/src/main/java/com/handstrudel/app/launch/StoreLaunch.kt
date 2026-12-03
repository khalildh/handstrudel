package com.handstrudel.app.launch

import android.content.Context
import com.handstrudel.app.AppServices

/**
 * Store's launch hook (1.0.2, docs/android-1.0.2-parity.md 3.2 "Launch hooks"). Owner: store.
 * Called once per process at the end of `AppServices.create`, after [PlatformLaunch.start].
 * Stub: nothing to start.
 *
 * [services] is complete; the navigator does not exist yet. Reach it later through
 * `(app as HandStrudelApplication).navigator` from inside a callback, never during this call.
 */
object StoreLaunch {
    fun start(app: Context, services: AppServices) = Unit
}
