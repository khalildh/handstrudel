package com.handstrudel.engine

import com.handstrudel.engine.instruments.EngineInstruments
import com.handstrudel.instruments.InstalledInstruments
import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.instruments.InstrumentLibrary
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.instruments.PostedInstrument
import com.handstrudel.instruments.surface.InstrumentMusicContext
import com.handstrudel.instruments.surface.InstrumentSoundSink
import com.handstrudel.instruments.surface.InstrumentSurfacePlayer
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import com.handstrudel.models.ScaleSelection
import com.handstrudel.support.SharedFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/**
 * The engine's instrument state ([EngineInstruments]; iOS `EngineController.playInstrument`,
 * `switchMode`, `routeWheelSound`, `instrumentForPosting`), against a fake
 * [EngineInstruments.Host] that switches modes the way `HandStrudelEngine.switchMode` does.
 *
 * Created by the 1.0.3 seams commit; owner: format, which adds the cases that need the wheel
 * manager (docs/android-1.0.3-parity.md 2.1).
 */
class EngineInstrumentsTest {
    private class FakeHost : EngineInstruments.Host {
        lateinit var instruments: EngineInstruments
        override var currentMode = StudioMode.GRID
        val switched = mutableListOf<StudioMode>()
        val soundFont = mutableListOf<Pair<StudioMode, Boolean>>()

        /** `HandStrudelEngine.switchMode`: the custom instrument is left before the mode changes. */
        override fun switchMode(mode: StudioMode) {
            switched += mode
            instruments.clearForModeSwitch()
            currentMode = mode
        }

        override fun setUseSoundFont(mode: StudioMode, enabled: Boolean) {
            soundFont += mode to enabled
        }

        override var key = MusicKey.D
        override var scale: ScaleSelection = ScaleSelection.BuiltIn(Scale.MINOR)
        override var progressionDegrees = listOf(0, 5, 3, 4)
        override val surface = InstrumentSurfacePlayer()
        override val sink = object : InstrumentSoundSink {
            override fun noteOn(voice: String, midi: Int, velocity: Double) = Unit
            override fun noteOff(voice: String) = Unit
            override fun oneShot(midis: List<Int>, velocity: Double, duration: Double) = Unit
            override fun drum(drum: InstrumentLayout.Drum) = Unit
            override fun expression(parameter: InstrumentLayout.Expression, value: Double) = Unit
        }
    }

    private val host = FakeHost()
    private val instruments = EngineInstruments(host).also { host.instruments = it }
    private val post = UUID.fromString("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b")

    /** A wheel that is not built in, as a post or My instruments would carry it. */
    private val customWheel = InstrumentLibrary.scaleWheel.copy(
        id = "community.deep-wheel", name = "Deep Wheel",
        surface = InstrumentSpec.SplitWheel(radius = 0.9, restRadius = 0.3, octaveBandRadius = 0.7),
    )
    private val customSplitWheel = InstrumentLibrary.splitWheel.copy(id = "community.tones", name = "Tones")

    /** The format 2 grid of `shared/instruments/fixtures/v2-valid-grid.json`. */
    private val grid: InstrumentSpec = run {
        val fixture = Json.parseToJsonElement(SharedFiles.file("shared/instruments/fixtures/v2-valid-grid.json").readText()).jsonObject
        InstrumentSpec.load(fixture.getValue("input").toString().toByteArray()).spec!!
    }

    @Before @After fun restore() {
        InstalledInstruments.setCatalog(emptyList())
        InstrumentLibrary.resetForTests()
    }

    // ---- playInstrument -------------------------------------------------------------------

    @Test fun playingABuiltInWheelFileSwitchesMode() {
        instruments.play(InstrumentLibrary.splitWheel)
        assertEquals(StudioMode.SPLIT, host.currentMode)
        assertNull(instruments.custom.value)

        instruments.play(InstrumentLibrary.scaleWheel)
        assertEquals(StudioMode.SCALE, host.currentMode)
        assertNull(instruments.custom.value)
        assertEquals(listOf(StudioMode.SPLIT, StudioMode.SCALE), host.switched)
        assertNull(instruments.forPosting)
    }

    @Test fun aCustomWheelRunsOnTheModeItsNotesAsk() {
        instruments.play(customWheel)
        assertEquals(StudioMode.SCALE, host.currentMode)
        assertSame(customWheel, instruments.custom.value)

        instruments.play(customSplitWheel)
        assertEquals(StudioMode.SPLIT, host.currentMode)
        assertSame(customSplitWheel, instruments.custom.value)
        // A wheel never reaches the surface player.
        assertNull(host.surface.instrument.value)
    }

    @Test fun aSurfaceInstrumentPlaysOverMelodicModeWithThePlayersMusic() {
        assertTrue(grid.isSurfaceInstrument)
        instruments.play(grid)

        assertEquals(listOf(StudioMode.MELODIC), host.switched)
        assertSame(grid, instruments.custom.value)
        assertSame(grid, host.surface.instrument.value)
        assertSame(host.sink, host.surface.sink)
        // None of the music comes from the file: key, scale and progression are the player's.
        assertEquals(InstrumentMusicContext(MusicKey.D, ScaleSelection.BuiltIn(Scale.MINOR), listOf(0, 5, 3, 4)), host.surface.context)
        assertEquals(host.surface.context, instruments.musicContext)

        host.key = MusicKey.G
        host.progressionDegrees = listOf(0, 3)
        assertEquals(InstrumentMusicContext(MusicKey.G, ScaleSelection.BuiltIn(Scale.MINOR), listOf(0, 3)), instruments.musicContext)
    }

    @Test fun everyModeSwitchLeavesTheCustomInstrument() {
        instruments.play(InstrumentDocument.fromSpec(grid), post)
        assertSame(grid, host.surface.instrument.value)

        host.switchMode(StudioMode.DRUM)
        assertNull(instruments.custom.value)
        assertNull(instruments.source)
        assertNull(host.surface.instrument.value)
        assertNull(instruments.forPosting)

        // Also a switch to the mode the instrument was running on.
        instruments.play(customWheel)
        host.switchMode(StudioMode.SCALE)
        assertNull(instruments.custom.value)
    }

    @Test fun playingAnotherInstrumentReplacesTheFirst() {
        instruments.play(InstrumentDocument.fromSpec(grid), post)
        instruments.play(customWheel)
        assertSame(customWheel, instruments.custom.value)
        assertNull(instruments.source)
        assertNull(host.surface.instrument.value)
    }

    // ---- instrumentForPosting -------------------------------------------------------------

    @Test fun aPlayedDocumentIsPostedAsItWasReceived() {
        val document = InstrumentDocument.fromSpec(customWheel).edited {
            it["ai_generated"] = JsonPrimitive(true)
            it["x_future"] = JsonPrimitive("kept")
        }
        instruments.play(document, post)

        assertEquals(PostedInstrument(document, post), instruments.source)
        val posting = instruments.forPosting!!
        assertSame(instruments.source, posting)
        assertEquals(JsonPrimitive("kept"), posting.document.json["x_future"])
        assertTrue(posting.document.isAIGenerated)
        assertEquals(post, posting.sourceVideoId)
    }

    @Test fun anInstrumentPlayedWithoutADocumentIsPostedBare() {
        instruments.play(customWheel)
        assertNull(instruments.source)
        assertEquals(PostedInstrument(InstrumentDocument.fromSpec(customWheel), null), instruments.forPosting)
    }

    @Test fun instrumentsThatShipWithTheAppAreNotPosted() {
        // Built-in, also when it arrived as a document from a post.
        instruments.play(InstrumentDocument.fromSpec(InstrumentLibrary.scaleWheel), post)
        assertNull(instruments.custom.value)
        assertNull(instruments.source)
        assertNull(instruments.forPosting)

        // Bundled but not built in (the library's wide wheel).
        InstrumentLibrary.installFrom(SharedFiles.instrumentLibrary().map { it.readBytes() })
        val wide = InstrumentLibrary.all.single { it.id == "demo.wide-wheel" }
        instruments.play(wide)
        assertSame(wide, instruments.custom.value)
        assertNull(instruments.forPosting)

        // From the downloaded catalogue.
        InstalledInstruments.setCatalog(listOf(customWheel))
        instruments.play(customWheel)
        assertSame(customWheel, instruments.custom.value)
        assertNull(instruments.forPosting)
    }

    @Test fun aDocumentFromAPostWinsOverTheCatalogue() {
        // iOS checks the remembered source before the catalogue, so the post keeps its credit.
        InstalledInstruments.setCatalog(listOf(customWheel))
        val document = InstrumentDocument.fromSpec(customWheel)
        instruments.play(document, post)
        assertEquals(PostedInstrument(document, post), instruments.forPosting)
    }

    // ---- routeWheelSound ------------------------------------------------------------------

    @Test fun aPostedSoundRoutesOnlyTheWheelTheInstrumentRunsOn() {
        instruments.play(customWheel)
        instruments.routeWheelSound(useSoundFont = true)
        instruments.play(customSplitWheel)
        instruments.routeWheelSound(useSoundFont = false)
        assertEquals(listOf(StudioMode.SCALE to true, StudioMode.SPLIT to false), host.soundFont)

        // A surface instrument runs over Melodic mode: nothing to route.
        instruments.play(grid)
        instruments.routeWheelSound(useSoundFont = true)
        for (mode in StudioMode.entries.filter { it != StudioMode.SCALE && it != StudioMode.SPLIT }) {
            host.currentMode = mode
            instruments.routeWheelSound(useSoundFont = true)
        }
        assertEquals(2, host.soundFont.size)
    }
}
