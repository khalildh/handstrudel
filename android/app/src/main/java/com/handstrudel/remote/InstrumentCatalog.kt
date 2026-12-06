package com.handstrudel.remote

import com.handstrudel.instruments.InstalledInstruments
import com.handstrudel.instruments.InstrumentIssue
import com.handstrudel.instruments.InstrumentLibrary
import com.handstrudel.instruments.InstrumentSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

// Owner: remote (docs/android-1.0.3-parity.md 1.3 "Instrument catalogue"). Port of iOS
// `InstrumentCatalog` in `Models/InstrumentCatalog.swift`.

/** One row from `instrument_catalog_for()`: an instrument file and its metadata. */
@Serializable
data class InstrumentCatalogRow(
    val id: String,
    @SerialName("format_version") val formatVersion: Int,
    /** The instrument file, as JSON text. */
    val body: String,
    @SerialName("sort_order") val sortOrder: Int? = null,
)

/**
 * Instrument files published after release (`public.instrument_catalog`), merged after the
 * bundled library (`docs/remote-updates.md`).
 *
 * Every downloaded file goes through [InstrumentSpec.load], exactly like a bundled one: rejected
 * files are dropped and out-of-range values repaired. Files in a newer format are skipped, the
 * `builtin.` prefix is reserved, and bundled files win on id collisions. Instruments are data the
 * shipped renderer draws; nothing downloaded is executed.
 *
 * @param bundled the bundled library, read when rows are checked (`InstrumentLibrary.all`).
 * @param isEnabled `instruments.remote_enabled`.
 * @param publish receives the list the app shows: the accepted downloads while [isEnabled], else
 *   nothing (`InstalledInstruments.setCatalog` in the app). Called at construction, after every
 *   successful fetch and by [publishCurrent].
 * @param background where [refresh] reads the fixture, decodes the response, checks every file
 *   and writes the cache (up to 200 instrument files), so none of that runs on the main thread.
 *   The accepted set is published on the caller's thread afterwards.
 */
class InstrumentCatalog(
    private val fetcher: RemoteFetcher,
    private val files: RemoteContentFiles,
    val appVersion: String,
    private val bundled: () -> List<InstrumentSpec> = { InstrumentLibrary.all },
    private val isEnabled: () -> Boolean = { RemoteKeys.current.remoteInstrumentsEnabled },
    private val clock: () -> Long = System::currentTimeMillis,
    private val debug: Boolean = false,
    private val publish: (List<InstrumentSpec>) -> Unit = {},
    private val background: CoroutineDispatcher = Dispatchers.IO,
) {
    private val refresher = SharedRefresh(clock)
    private val _remote = MutableStateFlow<List<InstrumentSpec>>(emptyList())

    /** Accepted downloaded instruments, in catalogue order (bundled ids removed). */
    val remote: StateFlow<List<InstrumentSpec>> get() = _remote

    val lastFetchAttempt: Long? get() = refresher.lastFetchAttempt

    init {
        // Cached files are validated again: the rules may be newer than the cache.
        readCache(files, appVersion)?.let { rows ->
            _remote.value = accept(rows, bundledIds()).instruments
        }
        publishCurrent()
    }

    /** Bundled instruments first, then downloaded ones (when switched on). */
    val all: List<InstrumentSpec>
        get() = if (isEnabled()) InstalledInstruments.merge(bundled(), _remote.value) else bundled()

    /** Publishes what the app shows now; called again when `instruments.remote_enabled` changes. */
    fun publishCurrent() {
        publish(if (isEnabled()) _remote.value else emptyList())
    }

    // Fetching

    /** Nothing while switched off; else fetch unless one started in the last 15 minutes (or one is running). */
    suspend fun refreshIfNeeded() {
        if (!isEnabled()) return
        if (refresher.isThrottled(SharedRefresh.MINIMUM_FETCH_INTERVAL_MS)) return
        refresh()
    }

    /** Fetch now. A failed fetch or a body that does not decode keeps the last good set. */
    suspend fun refresh() = refresher.run {
        val accepted = try {
            val body = withContext(background) { files.fixture(RemoteContentFiles.CATALOG_FIXTURE, debug) }
                ?: fetcher.rpc(RemoteRpc.INSTRUMENT_CATALOG, RemoteRpc.catalogParams(appVersion))
            withContext(background) { prepare(RemoteConfig.json.decodeFromString(rowsSerializer, body)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (accepted != null) commit(accepted)
    }

    /** Replace the downloaded set and cache the accepted files. */
    fun apply(rows: List<InstrumentCatalogRow>): Acceptance = prepare(rows).also(::commit)

    /** The work off the main thread: check every row and cache the accepted ones. Publishes nothing. */
    private fun prepare(rows: List<InstrumentCatalogRow>): Acceptance {
        val result = accept(rows, bundledIds())
        writeCache(files, CachedCatalog(appVersion, clock(), result.acceptedRows))
        return result
    }

    /** Publishes what [prepare] accepted, on the caller's thread. */
    private fun commit(result: Acceptance) {
        if (result.instruments != _remote.value) _remote.value = result.instruments
        publishCurrent()
    }

    private fun bundledIds(): Set<String> = bundled().map { it.id }.toSet()

    // Validation

    sealed interface SkipReason {
        /** Needs a newer app (format version above [InstrumentSpec.FORMAT_VERSION]). */
        data class NewerFormat(val version: Int) : SkipReason
        /** [InstrumentSpec.load] rejected it. */
        data class Rejected(val issues: List<InstrumentIssue>) : SkipReason
        /** Used the `builtin.` prefix, reserved for bundled files. */
        data object ReservedId : SkipReason
        /** The file's id doesn't match the catalogue row. */
        data object IdMismatch : SkipReason
        /** A bundled instrument has this id; bundled files win. */
        data object BundledCollision : SkipReason
        /** An earlier catalogue row had this id. */
        data object Duplicate : SkipReason
    }

    data class Skip(val id: String, val reason: SkipReason)

    data class Acceptance(
        val instruments: List<InstrumentSpec> = emptyList(),
        val acceptedRows: List<InstrumentCatalogRow> = emptyList(),
        val skipped: List<Skip> = emptyList(),
    )

    /** The cache file: `{ "appVersion", "fetchedAt" (epoch ms), "rows": [accepted rows as received] }`. */
    @Serializable
    data class CachedCatalog(val appVersion: String, val fetchedAt: Long, val rows: List<InstrumentCatalogRow>)

    companion object {
        private val rowsSerializer = ListSerializer(InstrumentCatalogRow.serializer())

        /** iOS `accept(_:bundledIDs:supportedFormat:)`: check every catalogue row the way bundled files are checked. Pure. */
        fun accept(
            rows: List<InstrumentCatalogRow>,
            bundledIds: Set<String>,
            supportedFormat: Int = InstrumentSpec.FORMAT_VERSION,
        ): Acceptance {
            val instruments = ArrayList<InstrumentSpec>()
            val acceptedRows = ArrayList<InstrumentCatalogRow>()
            val skipped = ArrayList<Skip>()
            val seen = HashSet<String>()
            for (row in rows) {
                fun skip(reason: SkipReason) { skipped += Skip(row.id, reason) }
                if (row.formatVersion > supportedFormat) { skip(SkipReason.NewerFormat(row.formatVersion)); continue }
                val loaded = InstrumentSpec.load(row.body.toByteArray(Charsets.UTF_8))
                val spec = loaded.spec
                if (spec == null) { skip(SkipReason.Rejected(loaded.issues)); continue }
                if (spec.isBuiltIn || row.id.startsWith("builtin.")) { skip(SkipReason.ReservedId); continue }
                if (spec.id != row.id) { skip(SkipReason.IdMismatch); continue }
                if (spec.id in bundledIds) { skip(SkipReason.BundledCollision); continue }
                if (!seen.add(spec.id)) { skip(SkipReason.Duplicate); continue }
                instruments += spec
                acceptedRows += row
            }
            return Acceptance(instruments, acceptedRows, skipped)
        }

        /** The last accepted files, unless they were fetched for another app version. */
        fun readCache(files: RemoteContentFiles, appVersion: String): List<InstrumentCatalogRow>? {
            val text = files.read(RemoteContentFiles.CATALOG_CACHE) ?: return null
            val cached = runCatching { RemoteConfig.json.decodeFromString(CachedCatalog.serializer(), text) }.getOrNull()
                ?: return null
            return cached.rows.takeIf { cached.appVersion == appVersion }
        }

        private fun writeCache(files: RemoteContentFiles, cached: CachedCatalog) {
            val text = runCatching { RemoteConfig.json.encodeToString(CachedCatalog.serializer(), cached) }.getOrNull() ?: return
            files.write(RemoteContentFiles.CATALOG_CACHE, text)
        }
    }
}
