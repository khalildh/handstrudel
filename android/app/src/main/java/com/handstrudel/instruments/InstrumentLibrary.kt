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

    /**
     * What [publish] last installed, with the two wheels resolved once: the engine reads
     * [scaleWheel] / [splitWheel] on every frame, so they must not search the list each time.
     * One immutable object, so a reader never sees the list of one publish with the wheels of another.
     */
    private class Installed(val all: List<InstrumentSpec>) {
        val scaleWheel: InstrumentSpec = all.firstOrNull { it.id == SCALE_WHEEL_ID } ?: fallbackScaleWheel
        val splitWheel: InstrumentSpec = all.firstOrNull { it.id == SPLIT_WHEEL_ID } ?: fallbackSplitWheel
    }

    @Volatile
    private var installed = Installed(listOf(fallbackScaleWheel, fallbackSplitWheel))

    /**
     * Built-ins first, wheels before other surfaces, then by name.
     *
     * Differs from iOS on purpose (docs/android-1.0.3-parity.md 0.2 and 3.2): before [install] has
     * run, and when no library file can be read, this is the two code-fallback wheels. iOS
     * `InstrumentLibrary.all` is then empty and only `scaleWheel` / `splitWheel` fall back.
     */
    val all: List<InstrumentSpec> get() = installed.all

    /** The Scale wheel: the bundled file, else the code fallback. */
    val scaleWheel: InstrumentSpec get() = installed.scaleWheel

    /** The Split wheel: the bundled file, else the code fallback. */
    val splitWheel: InstrumentSpec get() = installed.splitWheel

    fun builtIn(id: String): InstrumentSpec? = installed.all.firstOrNull { it.id == id }

    /**
     * Reads every `.json` file in the assets folder [ASSET_DIRECTORY] (iOS: the bundle's `library`
     * folder). Called once per process from `InstrumentsLaunch.start`. Never throws: a file that
     * cannot be read is skipped, and with nothing readable [all] stays the two code fallbacks.
     *
     * The fifteen files are under 2 KB each, so this is a few milliseconds on the launch path.
     */
    fun install(context: Context) {
        val assets = context.assets
        install(
            AssetSource(list = { assets.list(it) }, open = { path -> assets.open(path).use { it.readBytes() } }),
            log = { line -> if (BuildConfig.DEBUG) Log.d(TAG, line) },
        )
    }

    /**
     * The two calls [install] makes on the APK's `AssetManager`, kept apart so the listing, the
     * `.json` filter and the skipping of unreadable files are tested on the JVM.
     */
    internal class AssetSource(
        val list: (directory: String) -> Array<String>?,
        val open: (path: String) -> ByteArray,
    )

    /** [install] over any [source]; [log] gets one line per file with issues (iOS prints it in DEBUG builds only). */
    internal fun install(source: AssetSource, log: (String) -> Unit = {}) {
        publish(readAssets(source).mapNotNull { (name, bytes) ->
            val result = InstrumentSpec.load(bytes)
            if (result.issues.isNotEmpty()) log("$name: ${result.issues.map { it.code }}")
            result.spec
        })
    }

    /** Every `.json` file of [ASSET_DIRECTORY] by name, with its bytes; an unreadable file or a failed listing is skipped. */
    internal fun readAssets(source: AssetSource): List<Pair<String, ByteArray>> = try {
        (source.list(ASSET_DIRECTORY) ?: emptyArray())
            .filter { it.endsWith(".json") }
            .sorted()
            .mapNotNull { name ->
                try {
                    name to source.open("$ASSET_DIRECTORY/$name")
                } catch (_: Exception) {
                    null
                }
            }
    } catch (_: Exception) {
        emptyList()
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
        installed = Installed(sorted.ifEmpty { listOf(fallbackScaleWheel, fallbackSplitWheel) })
        InstalledInstruments.libraryChanged()
    }

    private const val TAG = "Instruments"

    /** Tests only: back to the code fallbacks. */
    internal fun resetForTests() {
        installed = Installed(listOf(fallbackScaleWheel, fallbackSplitWheel))
        InstalledInstruments.libraryChanged()
    }
}
