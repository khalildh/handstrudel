package com.handstrudel.app.launch

import android.content.Context
import com.handstrudel.app.AppServices
import com.handstrudel.social.data.DiscoveryServices

/**
 * Discovery's launch hook (1.0.2, docs/android-1.0.2-parity.md 3.2 "Launch hooks"). Owner:
 * discovery. Called once per process at the end of `AppServices.create`, after
 * [StageLaunch.start]. Builds discovery's holder ([DiscoveryServices]) and starts what must run
 * for the life of the process: the daily sound's refresh after a published post
 * (`PostEvents.published` has no replay, and a post can finish publishing with no screen up).
 * Nothing is started when social is not configured, and nothing is loaded here.
 *
 * [services] is complete; the navigator does not exist yet. Reach it later through
 * `(app as HandStrudelApplication).navigator` from inside a callback, never during this call.
 * Work that belongs to the UI's lifetime (the refresh on account change, the theme loan) goes
 * in `DiscoverySlots.RootEffects` instead.
 */
object DiscoveryLaunch {
    fun start(app: Context, services: AppServices) {
        DiscoveryServices.getOrNull(app)?.start()
    }
}
