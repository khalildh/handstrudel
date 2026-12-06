package com.handstrudel.remote

import com.handstrudel.app.PrefsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

// Owner: remote (docs/android-1.0.3-parity.md 1.3 "Store behaviour"). Port of iOS `RemoteConfig`
// in `Models/RemoteConfig.swift`.

/**
 * Server-driven config and feature flags (`docs/remote-updates.md`).
 *
 * The app ships with a default for every key (`shared/remote-config/keys.json`) equal to its
 * behaviour without config, so first launch, offline use and a dead backend all work. At
 * construction it reads the last good copy from disk; [refreshIfNeeded] fetches
 * `app_config_for(platform, version)` in the background, at most every 15 minutes.
 *
 * Values are plain JSON that pick between behaviours already in the app. Nothing fetched here
 * is ever executed.
 *
 * @param publish receives the typed values at construction and whenever they change
 *   (`RemoteKeys.publish` in the app).
 * @param debug debug builds read `remote-config-fixture.json` from [files] instead of the network
 *   when it exists.
 * @param background where [refresh] reads the fixture, decodes and resolves the response and
 *   writes the cache, so none of that runs on the main thread (iOS does it on the MainActor;
 *   Android counts main-thread work against ANR and jank). The new values are published on the
 *   caller's thread afterwards.
 */
class RemoteConfig(
    private val fetcher: RemoteFetcher,
    private val files: RemoteContentFiles,
    prefs: PrefsStore,
    val appVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val debug: Boolean = false,
    private val publish: (RemoteValues) -> Unit = {},
    private val background: CoroutineDispatcher = Dispatchers.IO,
) {
    val installId: String = RemoteInstall.id(prefs)

    private val refresher = SharedRefresh(clock)

    private val _resolved: MutableStateFlow<Map<String, JsonElement>>
    private val _values: MutableStateFlow<RemoteValues>

    /** The resolved value for each known key (defaults overlaid with server rows). */
    val resolved: StateFlow<Map<String, JsonElement>> get() = _resolved

    /** The typed values (what [RemoteKeys] publishes). */
    val values: StateFlow<RemoteValues> get() = _values

    @Volatile
    var lastSuccess: Long? = null
        private set

    val lastFetchAttempt: Long? get() = refresher.lastFetchAttempt

    init {
        val cached = readCache(files, appVersion)
        val resolved = cached?.let { RemoteConfigKeys.resolve(it.rows, installId) } ?: RemoteConfigKeys.defaults
        lastSuccess = cached?.fetchedAt
        _resolved = MutableStateFlow(resolved)
        _values = MutableStateFlow(RemoteConfigKeys.toValues(resolved, appVersion))
        publish(_values.value)
    }

    // Fetching

    /** Fetch unless one started in the last 15 minutes (or one is running). */
    suspend fun refreshIfNeeded() {
        if (refresher.isThrottled(SharedRefresh.MINIMUM_FETCH_INTERVAL_MS)) return
        refresh()
    }

    /** Fetch now (or wait for the fetch that is running). Any failure keeps the current values and cache. */
    suspend fun refresh() = refresher.run {
        val prepared = try {
            val body = withContext(background) { files.fixture(RemoteContentFiles.CONFIG_FIXTURE, debug) }
                ?: fetcher.rpc(RemoteRpc.APP_CONFIG, RemoteRpc.configParams(appVersion))
            withContext(background) { prepare(json.decodeFromString(rowsSerializer, body)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (prepared != null) commit(prepared)
    }

    /** Replace the whole snapshot (a missing row means "back to default") and cache it. */
    fun apply(rows: List<RemoteRow>) = commit(prepare(rows))

    private class Prepared(val resolved: Map<String, JsonElement>, val typed: RemoteValues, val fetchedAt: Long)

    /** The work off the main thread: resolve the rows and write the cache. Publishes nothing. */
    private fun prepare(rows: List<RemoteRow>): Prepared {
        val resolved = RemoteConfigKeys.resolve(rows, installId)
        val typed = RemoteConfigKeys.toValues(resolved, appVersion)
        val now = clock()
        writeCache(files, Snapshot(appVersion, now, rows))
        return Prepared(resolved, typed, now)
    }

    /** Publishes what [prepare] computed, on the caller's thread. */
    private fun commit(prepared: Prepared) {
        if (prepared.resolved != _resolved.value) {
            _resolved.value = prepared.resolved
            if (prepared.typed != _values.value) {
                _values.value = prepared.typed
                publish(prepared.typed)
            }
        }
        lastSuccess = prepared.fetchedAt
    }

    // Typed accessors (iOS names)

    val current: RemoteValues get() = _values.value
    val feedEnabled: Boolean get() = current.feedEnabled
    val feedPageSize: Int get() = current.feedPageSize
    val proTitle: String get() = current.proTitle
    val proFeatures: List<String> get() = current.proFeatures
    val proNote: String? get() = current.proNote
    val minimumVersion: String? get() = RemoteConfigKeys.minimumVersion(_resolved.value)
    val recommendedVersion: String? get() = RemoteConfigKeys.recommendedVersion(_resolved.value)
    val updateMessage: String? get() = current.updateMessage

    /** Resolved like iOS so the fixtures pass; Android's update buttons open the Play listing instead. */
    val appStoreUrl: String get() = RemoteConfigKeys.appStoreUrl(_resolved.value)
    val updateRequirement: UpdateRequirement get() = current.updateRequirement
    val remoteInstrumentsEnabled: Boolean get() = current.remoteInstrumentsEnabled
    val instrumentSurfacesEnabled: Boolean get() = current.instrumentSurfacesEnabled
    val aiInstrumentsEnabled: Boolean get() = current.aiInstrumentsEnabled

    // Cache

    /** The cache file: `{ "appVersion", "fetchedAt" (epoch ms), "rows" }`. */
    @Serializable
    data class Snapshot(val appVersion: String, val fetchedAt: Long, val rows: List<RemoteRow>)

    companion object {
        const val PLATFORM = RemoteRpc.PLATFORM
        const val MINIMUM_FETCH_INTERVAL_MS = SharedRefresh.MINIMUM_FETCH_INTERVAL_MS

        internal val json = Json { ignoreUnknownKeys = true }
        private val rowsSerializer = ListSerializer(RemoteRow.serializer())

        /** The last good snapshot, unless it was fetched for another app version (the server filtered it by version). */
        fun readCache(files: RemoteContentFiles, appVersion: String): Snapshot? {
            val text = files.read(RemoteContentFiles.CONFIG_CACHE) ?: return null
            val snapshot = runCatching { json.decodeFromString(Snapshot.serializer(), text) }.getOrNull() ?: return null
            return snapshot.takeIf { it.appVersion == appVersion }
        }

        fun writeCache(files: RemoteContentFiles, snapshot: Snapshot) {
            val text = runCatching { json.encodeToString(Snapshot.serializer(), snapshot) }.getOrNull() ?: return
            files.write(RemoteContentFiles.CONFIG_CACHE, text)
        }

        /**
         * iOS `values(cachedAt:appVersion:installID:)`: resolved values from the cached snapshot,
         * or the defaults without one. `launchValues` is this, read once per process.
         */
        fun valuesCachedAt(files: RemoteContentFiles, appVersion: String, installId: String): Map<String, JsonElement> {
            val snapshot = readCache(files, appVersion) ?: return RemoteConfigKeys.defaults
            return RemoteConfigKeys.resolve(snapshot.rows, installId)
        }

        /** iOS `launchFeedPageSize`: `feed.page_size` from [launchValues], else 10. */
        fun launchFeedPageSize(launchValues: Map<String, JsonElement>): Int =
            launchValues[RemoteConfigKeys.FEED_PAGE_SIZE]?.numberOrNull()?.toInt() ?: 10
    }
}
