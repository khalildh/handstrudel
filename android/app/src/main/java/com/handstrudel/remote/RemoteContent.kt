package com.handstrudel.remote

import com.handstrudel.instruments.InstalledInstruments
import com.handstrudel.instruments.InstrumentSpec

// Owner: remote (docs/android-1.0.3-parity.md 2.3). The process-wide holder of the two stores
// (iOS `RemoteConfig.shared`, `InstrumentCatalog.shared`), built by `RemoteLaunch.start`.

object RemoteContent {
    @Volatile
    var config: RemoteConfig? = null
        private set

    @Volatile
    var catalog: InstrumentCatalog? = null
        private set

    /** Called once per process by `RemoteLaunch.start`. */
    fun install(config: RemoteConfig, catalog: InstrumentCatalog) {
        this.config = config
        this.catalog = catalog
    }

    /**
     * iOS `RemoteUpdatesModifier.refresh()`: remote config, then the catalogue, each throttled to
     * once every 15 minutes. Never throws (a failed fetch keeps the last good copy). Does nothing
     * before `RemoteLaunch.start` ran.
     */
    suspend fun refreshIfNeeded() {
        config?.refreshIfNeeded()
        catalog?.refreshIfNeeded()
    }

    /**
     * What the config store calls with new values: [RemoteKeys] gets them, and the catalogue
     * republishes (an `instruments.remote_enabled` that turned off empties the installed list).
     */
    internal fun onValues(values: RemoteValues) {
        RemoteKeys.publish(values)
        catalog?.publishCurrent()
    }

    /** What the catalogue publishes. */
    internal fun onCatalog(instruments: List<InstrumentSpec>) {
        InstalledInstruments.setCatalog(instruments)
    }

    /** Tests only. */
    internal fun resetForTests() {
        config = null
        catalog = null
    }
}
