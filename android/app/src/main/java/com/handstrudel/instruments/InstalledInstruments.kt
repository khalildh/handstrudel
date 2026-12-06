package com.handstrudel.instruments

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

// Owner: format (docs/android-1.0.3-parity.md 3.2). Complete from the 1.0.3 seams commit.
// One writer per list: format (the bundled library), remote (the catalogue), sharing (My
// instruments). Readers: the picker (surfaces), the engine (`instrumentForPosting`), ai.

/** One of the player's kept instruments, as the picker and the AI panel list it. */
data class KeptInstrument(val document: InstrumentDocument, val sourceVideoId: UUID? = null) {
    val name: String get() = document.name
    val isAIGenerated: Boolean get() = document.isAIGenerated
}

/**
 * Every instrument the app can play that is not on a post. With nothing installed, [catalog]
 * and [mine] are empty and [all] is the bundled library (the two built-in wheels until format
 * loads the assets).
 */
object InstalledInstruments {
    /** The bundled library (format). */
    val bundled: List<InstrumentSpec> get() = InstrumentLibrary.all

    private val _catalog = MutableStateFlow<List<InstrumentSpec>>(emptyList())
    private val _mine = MutableStateFlow<List<KeptInstrument>>(emptyList())
    private val _all = MutableStateFlow(merge(InstrumentLibrary.all, emptyList()))

    /** The accepted downloaded instruments (remote writes; empty while `instruments.remote_enabled` is off). */
    val catalog: StateFlow<List<InstrumentSpec>> = _catalog

    /** My instruments (sharing writes). */
    val mine: StateFlow<List<KeptInstrument>> = _mine

    /** iOS `InstrumentCatalog.shared.all`: the bundled instruments, then catalogue ones whose ids are not bundled. */
    val all: StateFlow<List<InstrumentSpec>> = _all

    /** Caller: remote only. */
    fun setCatalog(instruments: List<InstrumentSpec>) {
        _catalog.value = instruments
        _all.value = merge(InstrumentLibrary.all, instruments)
    }

    /** Caller: sharing only. */
    fun setMine(items: List<KeptInstrument>) {
        _mine.value = items
    }

    /** Caller: `InstrumentLibrary` only, after the bundled list changed. */
    internal fun libraryChanged() {
        _all.value = merge(InstrumentLibrary.all, _catalog.value)
    }

    /** iOS `InstrumentCatalog.merge`. Bundled files win on id collisions. */
    internal fun merge(bundled: List<InstrumentSpec>, catalog: List<InstrumentSpec>): List<InstrumentSpec> {
        val bundledIds = bundled.map { it.id }.toSet()
        return bundled + catalog.filter { it.id !in bundledIds }
    }
}
