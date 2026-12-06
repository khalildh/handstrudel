package com.handstrudel.instruments

import android.content.Context
import android.util.Log
import com.handstrudel.BuildConfig

// Owner: format (docs/android-1.0.3-parity.md 1.1 "Library and built-ins", 3.2).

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
     * Reads every `.json` file in the assets folder [ASSET_DIRECTORY] (iOS: the bundle's `library`
     * folder). Called once per process from `InstrumentsLaunch.start`. Never throws: a file that
     * cannot be read is skipped, and with nothing readable [all] stays the two code fallbacks.
     *
     * The fifteen files are under 2 KB each, so this is a few milliseconds on the launch path.
     */
    fun install(context: Context) {
        val sources = try {
            val assets = context.assets
            (assets.list(ASSET_DIRECTORY) ?: emptyArray())
                .filter { it.endsWith(".json") }
                .sorted()
                .mapNotNull { name ->
                    try {
                        name to assets.open("$ASSET_DIRECTORY/$name").use { it.readBytes() }
                    } catch (_: Exception) {
                        null
                    }
                }
        } catch (_: Exception) {
            emptyList()
        }
        publish(sources.mapNotNull { (name, bytes) ->
            val result = InstrumentSpec.load(bytes)
            // iOS prints the same line in DEBUG builds only.
            if (BuildConfig.DEBUG && result.issues.isNotEmpty()) {
                Log.d(TAG, "$name: ${result.issues.map { it.code }}")
            }
            result.spec
        })
    }

    /**
     * iOS `loadAll`: loads each file, drops the rejected ones, sorts by
     * `(isBuiltIn ? 0 : 1, isSurfaceInstrument ? 1 : 0, name)` and publishes [all]. With no
     * loadable file the code fallbacks stay.
     */
    internal fun installFrom(sources: List<ByteArray>) {
        publish(sources.mapNotNull { InstrumentSpec.load(it).spec })
    }

    private fun publish(specs: List<InstrumentSpec>) {
        val sorted = specs
            .sortedWith(compareBy<InstrumentSpec>({ if (it.isBuiltIn) 0 else 1 }, { if (it.isSurfaceInstrument) 1 else 0 }, { it.name }))
        installed = sorted.ifEmpty { listOf(fallbackScaleWheel, fallbackSplitWheel) }
        InstalledInstruments.libraryChanged()
    }

    private const val TAG = "Instruments"

    /** Tests only: back to the code fallbacks. */
    internal fun resetForTests() {
        installed = listOf(fallbackScaleWheel, fallbackSplitWheel)
        InstalledInstruments.libraryChanged()
    }
}
