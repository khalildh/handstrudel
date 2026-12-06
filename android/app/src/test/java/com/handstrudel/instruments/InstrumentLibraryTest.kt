package com.handstrudel.instruments

import com.handstrudel.support.SharedFiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * iOS `InstrumentSpecTests.testBundledLibraryLoadsEveryFileCleanly` and the library halves of
 * `InstrumentLayoutTests`: the starter instruments in `shared/instruments/library`, which the
 * build copies into the app's assets, installed the way `InstrumentLibrary.install` does.
 */
class InstrumentLibraryTest {
    private val files = SharedFiles.instrumentLibrary()

    @Before fun install() {
        InstalledInstruments.setCatalog(emptyList())
        InstrumentLibrary.resetForTests()
    }

    @After fun restore() {
        InstalledInstruments.setCatalog(emptyList())
        InstrumentLibrary.resetForTests()
    }

    private fun installShared() = InstrumentLibrary.installFrom(files.map { it.readBytes() })

    @Test fun bundledLibraryLoadsEveryFileCleanly() {
        assertEquals("the starter library is fifteen files", 15, files.size)
        for (file in files) {
            val result = InstrumentSpec.load(file.readBytes())
            assertEquals(file.name, emptyList<InstrumentIssue>(), result.issues)
            assertNotNull(file.name, result.spec)
        }
        installShared()
        val ids = InstrumentLibrary.all.map { it.id }
        assertEquals("Every library file is in the app.", files.size, ids.size)
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(listOf(InstrumentLibrary.SCALE_WHEEL_ID, InstrumentLibrary.SPLIT_WHEEL_ID), ids.take(2).sorted())
        assertTrue(ids.contains("demo.wide-wheel"))
    }

    @Test fun theLibraryIsSortedBuiltInsFirstWheelsBeforeSurfacesThenByName() {
        // Whatever order the files arrive in.
        InstrumentLibrary.installFrom(files.map { it.readBytes() }.reversed())
        val all = InstrumentLibrary.all
        val keys = all.map { Triple(if (it.isBuiltIn) 0 else 1, if (it.isSurfaceInstrument) 1 else 0, it.name) }
        assertEquals(keys.sortedWith(compareBy({ it.first }, { it.second }, { it.third })), keys)
        assertEquals(
            listOf(
                "builtin.scale-wheel", "builtin.split-wheel",
                "builtin.beat-box", "builtin.chord-grid", "builtin.chord-ring", "builtin.drum-pads", "builtin.floating-orbs",
                "builtin.halo", "builtin.note-grid", "builtin.pulse-chords", "builtin.rainbow-arc", "builtin.scale-keys",
                "builtin.strum-ladder", "builtin.synth-pads",
                "demo.wide-wheel",
            ),
            all.map { it.id },
        )
        assertEquals("Scale Wheel", all[0].name)
        assertEquals("Split Wheel", all[1].name)
        // The store every picker reads follows the library.
        assertEquals(all, InstalledInstruments.all.value)
    }

    @Test fun builtInsAreFoundByIdAndTheWheelsComeFromTheFiles() {
        installShared()
        assertEquals("builtin.scale-wheel", InstrumentLibrary.SCALE_WHEEL_ID)
        assertEquals("builtin.split-wheel", InstrumentLibrary.SPLIT_WHEEL_ID)
        assertEquals("instruments/library", InstrumentLibrary.ASSET_DIRECTORY)
        assertEquals(InstrumentTestSupport.library("scale-wheel"), InstrumentLibrary.scaleWheel)
        assertEquals(InstrumentTestSupport.library("split-wheel"), InstrumentLibrary.splitWheel)
        assertEquals("builtin.halo", InstrumentLibrary.builtIn("builtin.halo")?.id)
        assertEquals("demo.wide-wheel", InstrumentLibrary.builtIn("demo.wide-wheel")?.id)
        assertNull(InstrumentLibrary.builtIn("community.nowhere"))
    }

    /** With no assets (a broken build) the two wheels still work, exactly as the files describe them. */
    @Test fun theCodeFallbacksEqualTheLibraryFiles() {
        assertEquals(listOf("builtin.scale-wheel", "builtin.split-wheel"), InstrumentLibrary.all.map { it.id })
        val scale = InstrumentTestSupport.library("scale-wheel")
        val split = InstrumentTestSupport.library("split-wheel")
        // The files carry a description; everything the wheel plays by is the same.
        assertEquals(scale.copy(description = null), InstrumentLibrary.scaleWheel)
        assertEquals(split.copy(description = null), InstrumentLibrary.splitWheel)
        assertEquals(scale.rules, InstrumentLibrary.scaleWheel.rules)
        assertEquals(split.rules, InstrumentLibrary.splitWheel.rules)
        assertTrue(InstrumentLibrary.scaleWheel.validated().issues.isEmpty())
        assertTrue(InstrumentLibrary.splitWheel.validated().issues.isEmpty())

        // Unreadable files are skipped; with nothing readable the fallbacks stay.
        InstrumentLibrary.installFrom(listOf("not json".toByteArray(), ByteArray(0)))
        assertEquals(listOf("builtin.scale-wheel", "builtin.split-wheel"), InstrumentLibrary.all.map { it.id })
        InstrumentLibrary.installFrom(listOf("not json".toByteArray(), InstrumentTestSupport.libraryBytes("halo")))
        assertEquals(listOf("builtin.halo"), InstrumentLibrary.all.map { it.id })
        // The wheels are still there for the engine when their files are not.
        assertEquals("builtin.scale-wheel", InstrumentLibrary.scaleWheel.id)
        assertEquals("builtin.split-wheel", InstrumentLibrary.splitWheel.id)
    }

    @Test fun starterLibraryCoversEverySurface() {
        installShared()
        val surfaces = InstrumentLibrary.all.map { it.surfaceType }.toSet()
        val expected = InstrumentLayout.SurfaceType.entries.map { it.raw }.toSet() + "split_wheel"
        assertEquals(expected, surfaces)
        val starters = InstrumentLibrary.all.filter { it.isSurfaceInstrument }
        assertTrue(starters.size >= 10)
        for (spec in starters) {
            assertEquals(spec.id, 2, spec.formatVersion)
            assertTrue(spec.id, spec.isBuiltIn)
            assertFalse(spec.id, spec.isAIGenerated)
        }
        // The three wheels are format 1 files.
        for (spec in InstrumentLibrary.all.filterNot { it.isSurfaceInstrument }) assertEquals(spec.id, 1, spec.formatVersion)
    }

    @Test fun starterInstrumentsNeverCarryMusicSettings() {
        val banned = listOf("key", "scale", "tempo", "bpm", "sound", "instrument", "voicing", "midi", "notes_override", "progression")
        for (file in files) {
            val text = file.readText()
            for (word in banned) assertFalse("${file.name} has $word", text.contains("\"$word\""))
        }
    }

    @Test fun everyStarterEncodesAndLoadsBackTheSame() {
        for (file in files) {
            val spec = InstrumentSpec.load(file.readBytes()).spec!!
            val again = InstrumentSpec.load(spec.toJson().toString().toByteArray())
            assertEquals(file.name, emptyList<InstrumentIssue>(), again.issues)
            assertEquals(file.name, spec, again.spec)
            // And as a document, which is what a post or an export carries.
            assertEquals(file.name, spec, InstrumentDocument.fromBytes(file.readBytes()).spec)
        }
    }

    // ---- install(context) over an AssetManager-like source ---------------------------------

    /** The assets folder as the APK holds it: the 15 library files, plus whatever a test adds. */
    private fun assets(
        extra: Map<String, ByteArray?> = emptyMap(),
        opened: MutableList<String> = mutableListOf(),
    ): InstrumentLibrary.AssetSource {
        val byName: Map<String, ByteArray?> = files.associate { it.name to it.readBytes() } + extra
        return InstrumentLibrary.AssetSource(
            list = { dir -> if (dir == InstrumentLibrary.ASSET_DIRECTORY) byName.keys.reversed().toTypedArray() else null },
            open = { path ->
                opened += path
                byName[path.removePrefix("${InstrumentLibrary.ASSET_DIRECTORY}/")] ?: throw java.io.IOException("unreadable $path")
            },
        )
    }

    @Test fun installReadsEveryJsonFileOfTheAssetsFolder() {
        val opened = mutableListOf<String>()
        InstrumentLibrary.install(assets(opened = opened))
        assertEquals(files.map { "instruments/library/${it.name}" }.sorted(), opened)
        assertEquals(15, InstrumentLibrary.all.size)
        assertEquals(InstrumentTestSupport.library("scale-wheel"), InstrumentLibrary.scaleWheel)
        assertEquals(InstrumentLibrary.all, InstalledInstruments.all.value)
    }

    @Test fun installSkipsOtherFilesUnreadableFilesAndRejectedFiles() {
        val opened = mutableListOf<String>()
        val logged = mutableListOf<String>()
        InstrumentLibrary.install(
            assets(
                extra = mapOf(
                    "README.md" to "not an instrument".toByteArray(),
                    "broken.json" to null, // open() throws
                    // Same id as the Scale wheel, but a future format: rejected, so it cannot replace it.
                    "zz-future.json" to InstrumentTestSupport.fixtureInput("future-version").toString().toByteArray(),
                ),
                opened = opened,
            ),
            log = { logged += it },
        )
        assertFalse(opened.any { it.endsWith("README.md") })
        assertTrue(opened.contains("instruments/library/broken.json"))
        assertEquals("only the 15 library files load", 15, InstrumentLibrary.all.size)
        assertTrue(logged.toString(), logged.any { it.startsWith("zz-future.json: ") })
    }

    @Test fun installWithNoReadableFileKeepsTheCodeFallbacks() {
        InstrumentLibrary.install(InstrumentLibrary.AssetSource(list = { throw java.io.IOException("no assets") }, open = { error("never") }))
        assertEquals(listOf(InstrumentLibrary.SCALE_WHEEL_ID, InstrumentLibrary.SPLIT_WHEEL_ID), InstrumentLibrary.all.map { it.id })
        InstrumentLibrary.install(InstrumentLibrary.AssetSource(list = { null }, open = { error("never") }))
        assertEquals(2, InstrumentLibrary.all.size)
        assertEquals("Scale Wheel", InstrumentLibrary.scaleWheel.name)
    }
}
