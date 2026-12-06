package com.handstrudel.instruments

import android.content.Context

// Owner: format (docs/android-1.0.3-parity.md 1.1 "Library and built-ins", 3.2). Created by the
// 1.0.3 seams commit: the two code fallbacks and `installFrom` are complete; reading the bundled
// assets in `install` is format's.

/**
 * iOS `InstrumentLibrary`: the instruments shipped in the app. The files are
 * the `.json` files of `shared/instruments/library`, copied at build time into the assets folder
 * `instruments/library/` (Gradle task `generateInstrumentAssets`); nothing is duplicated in git.
 *
 * Until [install] has read them, [all] is the two built-in wheels from code, which equal the
 * Scale and Split wheels of 1.0.2.
 */
object InstrumentLibrary {
    const val SCALE_WHEEL_ID = "builtin.scale-wheel"
    const val SPLIT_WHEEL_ID = "builtin.split-wheel"

    /** The assets folder [install] reads. */
    const val ASSET_DIRECTORY = "instruments/library"

    private val fallbackScaleWheel = InstrumentSpec(
        format = InstrumentSpec.FORMAT_NAME, formatVersion = 1, id = SCALE_WHEEL_ID, name = "Scale Wheel", description = null,
        surface = InstrumentSpec.SplitWheel(radius = 1.0, restRadius = 0.36, octaveBandRadius = 0.8),
        chords = InstrumentSpec.Chords(InstrumentSpec.Side.LEFT),
        notes = InstrumentSpec.Notes(InstrumentSpec.NoteSource.SCALE_ONE_OCTAVE, octaveBand = true, highlightChordTones = true),
    )

    private val fallbackSplitWheel = InstrumentSpec(
        format = InstrumentSpec.FORMAT_NAME, formatVersion = 1, id = SPLIT_WHEEL_ID, name = "Split Wheel", description = null,
        surface = InstrumentSpec.SplitWheel(radius = 1.0, restRadius = 0.36, octaveBandRadius = 0.8),
        chords = InstrumentSpec.Chords(InstrumentSpec.Side.LEFT),
        notes = InstrumentSpec.Notes(InstrumentSpec.NoteSource.CHORD_TONES_THREE_OCTAVES, octaveBand = false, highlightChordTones = null),
    )

    @Volatile
    private var installed: List<InstrumentSpec> = listOf(fallbackScaleWheel, fallbackSplitWheel)

    /** Built-ins first, wheels before other surfaces, then by name. */
    val all: List<InstrumentSpec> get() = installed

    /** The Scale wheel: the bundled file, else the code fallback. */
    val scaleWheel: InstrumentSpec get() = builtIn(SCALE_WHEEL_ID) ?: fallbackScaleWheel

    /** The Split wheel: the bundled file, else the code fallback. */
    val splitWheel: InstrumentSpec get() = builtIn(SPLIT_WHEEL_ID) ?: fallbackSplitWheel

    fun builtIn(id: String): InstrumentSpec? = installed.firstOrNull { it.id == id }

    /**
     * Reads every `.json` file in the assets folder [ASSET_DIRECTORY]. Called once per process from
     * `InstrumentsLaunch.start`. Never throws.
     *
     * Stub at the seams commit: does nothing, so [all] stays the two code fallbacks.
     * TODO(format): list [ASSET_DIRECTORY], read each `*.json` and pass the bytes to [installFrom].
     */
    @Suppress("UNUSED_PARAMETER")
    fun install(context: Context) = Unit

    /**
     * iOS `loadAll`: loads each file, drops the rejected ones, sorts by
     * `(isBuiltIn ? 0 : 1, isSurfaceInstrument ? 1 : 0, name)` and publishes [all]. With no
     * loadable file the code fallbacks stay.
     */
    internal fun installFrom(sources: List<ByteArray>) {
        val specs = sources.mapNotNull { InstrumentSpec.load(it).spec }
            .sortedWith(compareBy<InstrumentSpec>({ if (it.isBuiltIn) 0 else 1 }, { if (it.isSurfaceInstrument) 1 else 0 }, { it.name }))
        installed = specs.ifEmpty { listOf(fallbackScaleWheel, fallbackSplitWheel) }
        InstalledInstruments.libraryChanged()
    }

    /** Tests only: back to the code fallbacks. */
    internal fun resetForTests() {
        installed = listOf(fallbackScaleWheel, fallbackSplitWheel)
        InstalledInstruments.libraryChanged()
    }
}
