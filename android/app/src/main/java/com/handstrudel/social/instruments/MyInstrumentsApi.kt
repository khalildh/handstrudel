package com.handstrudel.social.instruments

import com.handstrudel.instruments.InstrumentDocument
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.util.UUID

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "My instruments", 3.7). Created by the 1.0.3
// seams commit: the model and the interface other workstreams call are complete; sharing writes
// the store (`MyInstrumentsStore`) behind it and installs it from `SharingLaunch.start`.

/**
 * iOS `MyInstrument` (`Social/MyInstruments.swift`): an instrument the player keeps: saved from
 * a post, created (generated), remixed or imported.
 */
data class MyInstrument(
    val id: UUID,
    val document: InstrumentDocument,
    val kind: Kind,
    /** The post it was saved or remixed from, credited when it's played in a new take. */
    val sourceVideoId: UUID? = null,
    /** Shown as "from @creator"; local only, since usernames can change. */
    val sourceUsername: String? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    enum class Kind(val raw: String) {
        SAVED("saved"), CREATED("created"), REMIXED("remixed"), IMPORTED("imported");

        companion object {
            fun from(raw: String?): Kind? = entries.firstOrNull { it.raw == raw }
        }
    }

    val name: String get() = document.name
    val isEditable: Boolean get() = kind != Kind.SAVED

    val origin: String
        get() = when (kind) {
            Kind.SAVED -> sourceUsername?.let { "Saved from @$it" } ?: "Saved from a post"
            Kind.REMIXED -> sourceUsername?.let { "Remix of @$it's instrument" } ?: "Remix"
            Kind.CREATED -> "Created by you"
            Kind.IMPORTED -> "Imported file"
        }
}

/**
 * What other workstreams may do with My instruments (iOS `MyInstrumentsStore`, the members the
 * "Make an instrument" panel uses). The instrument picker reads the same list through
 * `InstalledInstruments.mine`, which sharing's store republishes on every change.
 * Main thread only, like the iOS store.
 */
interface MyInstrumentsApi {
    /** Newest first. */
    val items: StateFlow<List<MyInstrument>>

    /** The last sync's error text, or null. */
    val syncError: StateFlow<String?>

    /** Whether an identical document is already kept (iOS `items.contains { $0.document == made }`). */
    fun contains(document: InstrumentDocument): Boolean = items.value.any { it.document == document }

    /**
     * iOS `addCreated(_:)`: keep a generated instrument (kind `created`). A failure's message
     * is the text to show (the limit: "You have 500 instruments. Delete some to keep more.").
     */
    fun addCreated(document: InstrumentDocument): Result<MyInstrument>

    /**
     * iOS `update(_:document:)`: replace an editable item's document and mark it edited.
     * Nothing happens for an unknown id, a saved (not editable) item or an unchanged document.
     */
    fun update(id: UUID, document: InstrumentDocument)

    /** iOS `sync()`: push local changes, then pull the account's instruments. Signed in only. */
    suspend fun sync()

    /** Until sharing's store is installed: an empty list that keeps nothing. No player sees [MESSAGE] once it is. */
    object Unavailable : MyInstrumentsApi {
        const val MESSAGE = "My instruments is unavailable in this build."

        override val items: StateFlow<List<MyInstrument>> = MutableStateFlow(emptyList())
        override val syncError: StateFlow<String?> = MutableStateFlow(null)
        override fun addCreated(document: InstrumentDocument): Result<MyInstrument> =
            Result.failure(IllegalStateException(MESSAGE))
        override fun update(id: UUID, document: InstrumentDocument) = Unit
        override suspend fun sync() = Unit
    }

    companion object {
        /** Sharing installs the real store from `SharingLaunch.start`. Default: empty and refusing. */
        @Volatile
        var current: MyInstrumentsApi = Unavailable
    }
}
