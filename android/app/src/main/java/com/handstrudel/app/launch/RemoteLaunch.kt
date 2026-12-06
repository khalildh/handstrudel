package com.handstrudel.app.launch

import android.content.Context
import android.util.Log
import com.handstrudel.BuildConfig
import com.handstrudel.app.AppServices
import com.handstrudel.app.SharedPrefsStore
import com.handstrudel.remote.InstrumentCatalog
import com.handstrudel.remote.RemoteConfig
import com.handstrudel.remote.RemoteContent
import com.handstrudel.remote.RemoteContentFiles
import com.handstrudel.remote.RemoteKeys
import com.handstrudel.remote.SupabaseRemoteFetcher
import java.io.File

/**
 * Remote's launch hook (1.0.3, docs/android-1.0.3-parity.md 3.9). Owner: remote.
 * Called once per process at the end of `AppServices.create`, after [InstrumentsLaunch.start]
 * (so the bundled library is installed before the catalogue checks ids against it).
 *
 * Builds the config and catalogue stores from their caches (a few KB each, like iOS reading
 * them in `init`), sets `RemoteKeys.setLaunchFeedPageSize`, publishes the cached values to
 * [RemoteKeys] and the cached catalogue to `InstalledInstruments.setCatalog`. No network here:
 * the first fetch is triggered by `RemoteSlots.UpdateGate`.
 *
 * [services] is complete; the navigator does not exist yet. Cheap and never throws.
 */
object RemoteLaunch {
    @Suppress("UNUSED_PARAMETER")
    fun start(app: Context, services: AppServices) {
        try {
            val files = RemoteContentFiles(File(app.filesDir, RemoteContentFiles.DIRECTORY))
            val prefs = SharedPrefsStore(app)
            val appVersion = BuildConfig.VERSION_NAME
            val fetcher = SupabaseRemoteFetcher()
            val config = RemoteConfig(
                fetcher = fetcher, files = files, prefs = prefs, appVersion = appVersion,
                debug = BuildConfig.DEBUG, publish = RemoteContent::onValues,
            )
            // iOS `RemoteConfig.launchValues`: the cached copy, read once at first use and then
            // fixed for the life of the process.
            val installId = config.installId
            RemoteKeys.setLaunchFeedPageSize {
                RemoteConfig.launchFeedPageSize(RemoteConfig.valuesCachedAt(files, appVersion, installId))
            }
            val catalog = InstrumentCatalog(
                fetcher = fetcher, files = files, appVersion = appVersion,
                debug = BuildConfig.DEBUG, publish = RemoteContent::onCatalog,
            )
            RemoteContent.install(config, catalog)
        } catch (e: Exception) {
            // Never block launch: without the stores every reader sees the defaults.
            Log.w("RemoteLaunch", "Remote config unavailable: ${e.javaClass.simpleName}")
        }
    }
}
