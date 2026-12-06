package com.handstrudel.remote

import com.handstrudel.instruments.InstalledInstruments
import com.handstrudel.instruments.InstrumentSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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

    @Volatile
    private var scopeOverride: CoroutineScope? = null

    /** Process lifetime, main thread (the stores move their heavy work off it themselves). Created on first use. */
    private val processScope: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    /**
     * What the UI calls (first composition, every return to the foreground): [refreshIfNeeded]
     * in a process-lifetime scope, so a composition that is disposed mid-fetch (Activity
     * finished or recreated) does not cancel it. Like iOS, where the fetch is an unstructured
     * `Task` the view's cancelled `.task` never reaches, the result is still applied and cached.
     */
    fun requestRefresh(): Job = (scopeOverride ?: processScope).launch { refreshIfNeeded() }

    /** Tests only: the scope [requestRefresh] launches in (null: the process scope). */
    internal fun setScopeForTests(scope: CoroutineScope?) {
        scopeOverride = scope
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
        scopeOverride = null
    }
}
