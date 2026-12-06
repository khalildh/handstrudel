package com.handstrudel.social.instruments

import com.handstrudel.common.UuidSerializer
import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentLoadException
import com.handstrudel.instruments.KeptInstrument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.time.Instant
import java.util.UUID

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "My instruments"). iOS `MyInstrumentsStore` in
// `Social/MyInstruments.swift`.

/** A refusal the player reads (the 500 limit). */
class MyInstrumentsException(message: String) : Exception(message)

/**
 * My instruments, cached on the device per account and synced to the account when signed in.
 * Instruments kept while signed out move into the account at the next sign-in.
 *
 * Main thread only, like the iOS store (`@MainActor`). [remote] is null when social is not
 * configured: everything then stays on the device. Every change republishes the list through
 * [publish] (`InstalledInstruments.setMine` in the app).
 *
 * The cache is read on first use (or earlier by [loadInBackground], which `SharingLaunch` starts
 * so the launch itself never reads the disk).
 */
class MyInstrumentsStore(
    private val directory: File?,
    private val remote: MyInstrumentsRemote?,
    private val scope: CoroutineScope,
    private val clock: () -> Instant = Instant::now,
    private val publish: (List<KeptInstrument>) -> Unit = {},
    private val newId: () -> UUID = UUID::randomUUID,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : MyInstrumentsApi {

    private class Cache(
        val items: MutableList<MyInstrument> = mutableListOf(),
        /** On the server already. */
        val uploaded: MutableSet<UUID> = mutableSetOf(),
        /** Changed here since the last upload. */
        val edited: MutableSet<UUID> = mutableSetOf(),
        /** Deleted here, still to delete on the server. */
        val deleted: MutableSet<UUID> = mutableSetOf(),
        /** The server refused them (for example the creator turned remixes off). Kept on this device. */
        val refused: MutableSet<UUID> = mutableSetOf(),
    )

    private var cache = Cache()
    private var loaded = false

    private val _items = MutableStateFlow<List<MyInstrument>>(emptyList())
    override val items: StateFlow<List<MyInstrument>> = _items

    private val _syncError = MutableStateFlow<String?>(null)
    override val syncError: StateFlow<String?> = _syncError

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing

    /** The ids [isDeviceOnly] answers true for, republished with every change (for the screen). */
    private val _deviceOnly = MutableStateFlow<Set<UUID>>(emptySet())
    val deviceOnly: StateFlow<Set<UUID>> = _deviceOnly

    var accountId: UUID? = null
        private set

    // ---- Loading ----

    /** Reads the signed-out file off the main thread; does nothing if the store was already used. */
    fun loadInBackground(): Job = scope.launch {
        if (loaded) return@launch
        val read = withContext(io) { read(null) }
        if (loaded) return@launch
        loaded = true
        cache = read
        publish()
    }

    /** Reads the cache now if nothing has yet (every member calls it first). */
    internal fun ensureLoaded() {
        if (loaded) return
        loaded = true
        cache = read(accountId)
        publish()
    }

    // ---- Account ----

    /** Switch to an account's instruments (null: signed out). Signed-out instruments join the account. */
    fun setAccount(id: UUID?) {
        ensureLoaded()
        if (id == accountId) return
        accountId = id
        val next = read(id)
        if (id != null) {
            val device = read(null)
            for (item in device.items) {
                if (next.items.none { it.id == item.id }) next.items.add(item)
            }
            if (device.items.isNotEmpty()) write(Cache(), null)
        }
        cache = next
        publish()
    }

    // ---- Keeping instruments ----

    fun item(id: UUID): MyInstrument? {
        ensureLoaded()
        return items.value.firstOrNull { it.id == id }
    }

    /** Reads the cache first, so a call made before [loadInBackground] finishes sees the kept list. */
    override fun contains(document: InstrumentDocument): Boolean {
        ensureLoaded()
        return items.value.any { it.document == document }
    }

    /** Whether this post's instrument is already kept unchanged. */
    fun hasSaved(post: UUID): Boolean {
        ensureLoaded()
        return items.value.any { it.kind == MyInstrument.Kind.SAVED && it.sourceVideoId == post }
    }

    @Throws(MyInstrumentsException::class)
    fun save(document: InstrumentDocument, fromPost: UUID, by: String?): MyInstrument {
        ensureLoaded()
        items.value.firstOrNull { it.kind == MyInstrument.Kind.SAVED && it.sourceVideoId == fromPost && it.document == document }
            ?.let { return it }
        return add(document, MyInstrument.Kind.SAVED, fromPost, by)
    }

    /** An editable copy with its own id and name, credited to the post it came from. */
    @Throws(MyInstrumentsException::class)
    fun remix(document: InstrumentDocument, fromPost: UUID?, by: String?): MyInstrument {
        ensureLoaded()
        return add(document.remixCopy(), MyInstrument.Kind.REMIXED, fromPost, by)
    }

    /** For generated instruments and other instruments the player made. */
    override fun addCreated(document: InstrumentDocument): Result<MyInstrument> = try {
        ensureLoaded()
        Result.success(add(document, MyInstrument.Kind.CREATED, null, null))
    } catch (e: MyInstrumentsException) {
        Result.failure(e)
    }

    /**
     * Import a `.handstrudel-instrument` file's bytes. The loader validates it first; an
     * identical file already kept is returned instead of a duplicate.
     */
    @Throws(InstrumentLoadException::class, MyInstrumentsException::class)
    fun importFile(bytes: ByteArray): MyInstrument {
        ensureLoaded()
        val document = InstrumentDocument.importBytes(bytes)
        items.value.firstOrNull { it.document == document }?.let { return it }
        return add(document, MyInstrument.Kind.IMPORTED, null, null)
    }

    override fun update(id: UUID, document: InstrumentDocument) {
        ensureLoaded()
        val index = cache.items.indexOfFirst { it.id == id }
        if (index < 0) return
        val current = cache.items[index]
        if (!current.isEditable || current.document == document) return
        cache.items[index] = current.copy(document = document, updatedAt = clock())
        cache.edited.add(id)
        save()
    }

    fun delete(id: UUID) {
        ensureLoaded()
        val index = cache.items.indexOfFirst { it.id == id }
        if (index < 0) return
        cache.items.removeAt(index)
        cache.edited.remove(id)
        cache.refused.remove(id)
        if (cache.uploaded.remove(id)) cache.deleted.add(id)
        save()
    }

    private fun add(document: InstrumentDocument, kind: MyInstrument.Kind, source: UUID?, username: String?): MyInstrument {
        if (cache.items.size >= LIMIT) throw MyInstrumentsException(LIMIT_MESSAGE)
        val date = clock()
        val item = MyInstrument(
            id = newId(), document = document, kind = kind, sourceVideoId = source,
            sourceUsername = username, createdAt = date, updatedAt = date,
        )
        cache.items.add(0, item)
        save()
        return item
    }

    // ---- Sync ----

    /** [sync] on the store's scope (iOS `Task { await store.sync() }`). */
    fun syncInBackground(): Job = scope.launch { sync() }

    /** Push local changes, then pull the account's instruments from other devices. */
    override suspend fun sync() {
        ensureLoaded()
        val remote = remote ?: return
        val account = accountId ?: return
        if (_isSyncing.value) return
        _isSyncing.value = true
        try {
            try {
                for (id in cache.deleted.toList()) {
                    remote.delete(id)
                    if (accountId != account) return
                    cache.deleted.remove(id)
                }
                for (item in cache.items.toList()) {
                    if (item.id in cache.uploaded || item.id in cache.refused) continue
                    val row = MyInstrumentsRemote.Row(
                        id = item.id, spec = item.document.json, kind = item.kind.raw, sourceVideoId = item.sourceVideoId,
                    )
                    when (remote.insert(row)) {
                        MyInstrumentsRemote.InsertResult.UPLOADED -> {
                            if (accountId != account) return
                            cache.uploaded.add(item.id)
                            cache.edited.remove(item.id)
                        }
                        MyInstrumentsRemote.InsertResult.DUPLICATE -> {
                            // Already there: uploaded, and a local edit still goes up as an update.
                            if (accountId != account) return
                            cache.uploaded.add(item.id)
                        }
                        MyInstrumentsRemote.InsertResult.REFUSED -> {
                            if (accountId != account) return
                            cache.refused.add(item.id)
                        }
                    }
                }
                for (id in cache.edited.toList()) {
                    if (id !in cache.uploaded) continue
                    val item = cache.items.firstOrNull { it.id == id } ?: continue
                    remote.update(id, item.document.json)
                    if (accountId != account) return
                    cache.edited.remove(id)
                }
                val rows = remote.fetch()
                if (accountId != account) return
                merge(rows)
                _syncError.value = null
            } catch (e: CancellationException) {
                // iOS reaches the save below even when its Task is cancelled; on Android the sync
                // is cancelled with its composition, so keep what moved in or synced so far.
                if (accountId == account) save()
                throw e
            } catch (e: Exception) {
                if (accountId == account) _syncError.value = SYNC_FAILED
            }
            if (accountId == account) save()
        } finally {
            _isSyncing.value = false
        }
    }

    private fun merge(rows: List<MyInstrumentsRemote.Row>) {
        val remoteIds = rows.map { it.id }.toSet()
        // Deleted on another device: drop what was uploaded and isn't on the server any more.
        val uploaded = cache.uploaded.toSet()
        val edited = cache.edited.toSet()
        cache.items.removeAll { it.id in uploaded && it.id !in remoteIds && it.id !in edited }
        cache.uploaded.retainAll(remoteIds + cache.edited)
        for (row in rows) {
            if (row.id in cache.deleted) continue
            // Files are validated like any received instrument; ones this version can't load stay on the server.
            val document = try {
                InstrumentDocument.fromJson(row.spec)
            } catch (e: Exception) {
                continue
            }
            val kind = MyInstrument.Kind.from(row.kind) ?: continue
            cache.uploaded.add(row.id)
            val index = cache.items.indexOfFirst { it.id == row.id }
            if (index >= 0) {
                val updated = row.updatedAtInstant
                if (row.id !in cache.edited && updated != null && updated > cache.items[index].updatedAt) {
                    cache.items[index] = cache.items[index].copy(document = document, updatedAt = updated)
                }
            } else {
                cache.items.add(
                    MyInstrument(
                        id = row.id, document = document, kind = kind, sourceVideoId = row.sourceVideoId,
                        sourceUsername = null, createdAt = row.createdAtInstant ?: clock(),
                        updatedAt = row.updatedAtInstant ?: clock(),
                    ),
                )
            }
        }
        cache.items.sortWith(compareByDescending { it.createdAt })
    }

    /** Whether the server refused this one (it stays on this device only), or nobody is signed in. */
    fun isDeviceOnly(id: UUID): Boolean {
        ensureLoaded()
        return accountId == null || id in cache.refused
    }

    // ---- Storage ----

    private fun save() {
        write(cache, accountId)
        publish()
    }

    private fun publish() {
        val list = cache.items.toList()
        _items.value = list
        _deviceOnly.value = if (accountId == null) list.map { it.id }.toSet() else cache.refused.toSet()
        publish(list.map { KeptInstrument(it.document, it.sourceVideoId) })
    }

    private fun file(account: UUID?): File? =
        directory?.let { File(it, "instruments-${account?.toString()?.lowercase() ?: "device"}.json") }

    private fun read(account: UUID?): Cache {
        val file = file(account) ?: return Cache()
        val text = try {
            if (!file.isFile) return Cache()
            file.readText(Charsets.UTF_8)
        } catch (e: Exception) {
            return Cache()
        }
        return decodeCache(text) ?: Cache()
    }

    private fun write(cache: Cache, account: UUID?) {
        val file = file(account) ?: return
        try {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(encodeCache(cache), Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
        } catch (e: Exception) {
            // iOS `try? …write(to:options: .atomic)`: a failed write keeps the list in memory.
        }
    }

    // ---- Coding ----

    @Serializable
    private class StoredItem(
        @Serializable(with = UuidSerializer::class) val id: UUID,
        val document: InstrumentDocument,
        val kind: String,
        @SerialName("sourceVideoID") @Serializable(with = UuidSerializer::class) val sourceVideoId: UUID? = null,
        val sourceUsername: String? = null,
        val createdAt: String,
        val updatedAt: String,
    )

    @Serializable
    private class StoredCache(
        val items: List<JsonElement>,
        val uploaded: List<String>,
        val edited: List<String>,
        val deleted: List<String>,
        val refused: List<String>,
    )

    private fun encodeCache(cache: Cache): String {
        fun ids(set: Set<UUID>) = set.map { it.toString().lowercase() }.sorted()
        val stored = StoredCache(
            items = cache.items.map { item ->
                FILE_JSON.encodeToJsonElement(
                    StoredItem.serializer(),
                    StoredItem(
                        item.id, item.document, item.kind.raw, item.sourceVideoId, item.sourceUsername,
                        item.createdAt.toString(), item.updatedAt.toString(),
                    ),
                )
            },
            uploaded = ids(cache.uploaded), edited = ids(cache.edited), deleted = ids(cache.deleted), refused = ids(cache.refused),
        )
        return FILE_JSON.encodeToString(StoredCache.serializer(), stored)
    }

    /**
     * iOS `Cache.init(from:)`: every cached file is validated again; one that no longer loads is
     * dropped, not the cache. A file whose sets are missing does not decode at all.
     */
    private fun decodeCache(text: String): Cache? {
        val stored = try {
            FILE_JSON.decodeFromString(StoredCache.serializer(), text)
        } catch (e: Exception) {
            return null
        }
        fun ids(list: List<String>): MutableSet<UUID>? = try {
            list.mapTo(mutableSetOf()) { UUID.fromString(it) }
        } catch (e: Exception) {
            null
        }
        val items = stored.items.mapNotNullTo(mutableListOf()) { element ->
            try {
                val item = FILE_JSON.decodeFromJsonElement(StoredItem.serializer(), element)
                val kind = MyInstrument.Kind.from(item.kind) ?: return@mapNotNullTo null
                MyInstrument(
                    id = item.id, document = item.document, kind = kind, sourceVideoId = item.sourceVideoId,
                    sourceUsername = item.sourceUsername,
                    createdAt = Instant.parse(item.createdAt), updatedAt = Instant.parse(item.updatedAt),
                )
            } catch (e: Exception) {
                null
            }
        }
        return Cache(
            items = items,
            uploaded = ids(stored.uploaded) ?: return null,
            edited = ids(stored.edited) ?: return null,
            deleted = ids(stored.deleted) ?: return null,
            refused = ids(stored.refused) ?: return null,
        )
    }

    companion object {
        const val LIMIT = 500
        const val LIMIT_MESSAGE = "You have $LIMIT instruments. Delete some to keep more."
        const val SYNC_FAILED = "Couldn't sync your instruments. They're safe on this device."
        const val DIRECTORY = "MyInstruments"

        private val FILE_JSON = Json { ignoreUnknownKeys = true; explicitNulls = false }
    }
}
