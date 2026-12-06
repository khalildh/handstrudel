package com.handstrudel.app.launch

import android.content.Context
import com.handstrudel.app.AppServices
import com.handstrudel.instruments.InstrumentLibrary

/**
 * Format's launch hook (1.0.3, docs/android-1.0.3-parity.md 3.9). Owner: format.
 * Called once per process at the end of `AppServices.create`, after the five 1.0.2 hooks and
 * before [RemoteLaunch.start], so the bundled instruments are installed before the catalogue
 * and My instruments publish theirs.
 *
 * [services] is complete; the navigator does not exist yet. Cheap and never throws.
 */
object InstrumentsLaunch {
    @Suppress("UNUSED_PARAMETER")
    fun start(app: Context, services: AppServices) {
        InstrumentLibrary.install(app)
    }
}
