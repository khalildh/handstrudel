package com.handstrudel.engine

import com.handstrudel.engine.instruments.WheelManagerCache
import com.handstrudel.engine.instruments.WheelManagerPreparer
import com.handstrudel.engine.instruments.WheelManagerRules
import com.handstrudel.engine.instruments.WheelManagerSink
import com.handstrudel.instruments.InstalledInstruments
import com.handstrudel.instruments.InstrumentLibrary
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.instruments.InstrumentWheelGeometry
import com.handstrudel.models.ChordVoicing
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.wheelMelodyLanes
import com.handstrudel.support.SharedFiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

// Owner: format. The glue that points the native chord+melody manager at the playing instrument
// (iOS `configureWheelManager()`, `iOST/InstrumentSpecTests.swift`
// `testPlayingAnInstrumentKeepsThePlayersSoundAndAdaptsToIt`): which setters reach the manager,
// when, and with what; and the per-frame memo of the rules the engine hands it.

class WheelManagerWiringTest {
    private class RecordingSink : WheelManagerSink {
        val calls = mutableListOf<String>()
        override fun setLayout(layout: WheelManagerRules.Layout) { calls += "layout $layout" }
        override fun setGeometry(restRadius: Double, octaveBandRadius: Double) { calls += "geometry $restRadius $octaveBandRadius" }
        override fun setMelodyOctaveBand(enabled: Boolean) { calls += "band $enabled" }
        override fun setSwapHands(swap: Boolean) { calls += "swap $swap" }
        override fun setAspects(videoAspect: Double, screenAspect: Double) { calls += "aspects $videoAspect $screenAspect" }
    }

    @Before @After fun restore() {
        InstalledInstruments.setCatalog(emptyList())
        InstrumentLibrary.resetForTests()
    }

    private fun installShared() = InstrumentLibrary.installFrom(SharedFiles.instrumentLibrary().map { it.readBytes() })

    private val wide: InstrumentSpec get() = InstrumentLibrary.all.first { it.id == "demo.wide-wheel" }

    private val cMajor = ScaleSelection.BuiltIn(Scale.MAJOR)

    // ---- WheelManagerPreparer -------------------------------------------------------------

    @Test fun theFirstTickPushesEverySetterOnceAndAnUnchangedTickPushesNothing() {
        installShared()
        val preparer = WheelManagerPreparer()
        val sink = RecordingSink()
        val manager = Any()
        val config = WheelManagerRules.configure(StudioMode.SCALE, InstrumentLibrary.scaleWheel.rules, playerSwap = false)
        preparer.prepare(manager, sink, config, 0.75, 0.5)
        assertEquals(
            listOf("layout SCALE", "geometry 0.36 0.8", "band true", "swap false", "aspects 0.75 0.5"),
            sink.calls,
        )
        sink.calls.clear()
        preparer.prepare(manager, sink, config, 0.75, 0.5)
        preparer.prepare(manager, sink, config.copy(), 0.75, 0.5)
        assertEquals(emptyList<String>(), sink.calls)
    }

    @Test fun playingTheWideWheelPushesOnlyItsGeometryAndThePlayersSwapOnlyTheSwap() {
        installShared()
        val preparer = WheelManagerPreparer()
        val sink = RecordingSink()
        val manager = Any()
        val split = WheelManagerRules.configure(StudioMode.SPLIT, InstrumentLibrary.splitWheel.rules, playerSwap = false)
        preparer.prepare(manager, sink, split, 0.75, 0.5)
        sink.calls.clear()

        val wideConfig = WheelManagerRules.configure(StudioMode.SPLIT, wide.rules, playerSwap = false)
        preparer.prepare(manager, sink, wideConfig, 0.75, 0.5)
        val g = wide.rules.geometry
        assertEquals(listOf("geometry ${g.restRadius} ${g.octaveBandRadius}"), sink.calls.filterNot { it.startsWith("layout") || it.startsWith("band") })
        assertEquals(0.26, g.restRadius, 1e-9)
        assertEquals(0.70, g.octaveBandRadius, 1e-9)
        sink.calls.clear()

        preparer.prepare(manager, sink, WheelManagerRules.configure(StudioMode.SPLIT, wide.rules, playerSwap = true), 0.75, 0.5)
        assertEquals(listOf("swap true"), sink.calls)
        sink.calls.clear()

        // Back to the built-in: the standard radii again.
        preparer.prepare(manager, sink, split.copy(swapHands = true), 0.75, 0.5)
        assertEquals(listOf("geometry 0.36 0.8"), sink.calls.filterNot { it.startsWith("layout") || it.startsWith("band") })
    }

    @Test fun aNewManagerGetsEveryValueAgain() {
        val preparer = WheelManagerPreparer()
        val sink = RecordingSink()
        val config = WheelManagerRules.Config(WheelManagerRules.Layout.SPLIT, InstrumentWheelGeometry.STANDARD, false, false)
        preparer.prepare(Any(), sink, config, 0.75, 0.5)
        sink.calls.clear()
        preparer.prepare(Any(), sink, config, 0.75, 0.5)
        assertEquals(
            listOf("layout SPLIT", "geometry 0.36 0.8", "band false", "swap false", "aspects 0.75 0.5"),
            sink.calls,
        )
    }

    @Test fun aspectsArePushedWhenEitherChanges() {
        val preparer = WheelManagerPreparer()
        val sink = RecordingSink()
        val manager = Any()
        val config = WheelManagerRules.Config(WheelManagerRules.Layout.RADIAL, InstrumentWheelGeometry.STANDARD, true, false)
        preparer.prepare(manager, sink, config, 0.75, 0.5)
        sink.calls.clear()
        preparer.prepare(manager, sink, config, 0.75, 0.6)
        preparer.prepare(manager, sink, config, 1.0, 0.6)
        assertEquals(listOf("aspects 0.75 0.6", "aspects 1.0 0.6"), sink.calls)
    }

    @Test fun aChordsOnRightFileMirrorsThePlayersSwap() {
        installShared()
        val right = InstrumentLibrary.splitWheel.copy(chords = InstrumentSpec.Chords(InstrumentSpec.Side.RIGHT))
        val preparer = WheelManagerPreparer()
        val sink = RecordingSink()
        preparer.prepare(Any(), sink, WheelManagerRules.configure(StudioMode.SPLIT, right.rules, playerSwap = false), 0.75, 0.5)
        assertEquals(true, sink.calls.contains("swap true"))
        // Outside the wheel modes the file is ignored: the player's swap.
        assertEquals(false, WheelManagerRules.configure(StudioMode.RADIAL, right.rules, playerSwap = false).swapHands)
    }

    // ---- WheelManagerCache ----------------------------------------------------------------

    @Test fun theConfigIsRememberedUntilTheModeInstrumentOrSwapChanges() {
        installShared()
        val cache = WheelManagerCache()
        val scale = InstrumentLibrary.scaleWheel
        val first = cache.config(StudioMode.SCALE, scale, false)
        assertEquals(WheelManagerRules.configure(StudioMode.SCALE, scale.rules, false), first)
        assertSame(first, cache.config(StudioMode.SCALE, scale, false))

        val swapped = cache.config(StudioMode.SCALE, scale, true)
        assertNotSame(first, swapped)
        assertEquals(true, swapped.swapHands)

        val wideConfig = cache.config(StudioMode.SPLIT, wide, true)
        assertEquals(wide.rules.geometry, wideConfig.geometry)
        // A scale-octave file runs the Scale layout even in Split mode, as on iOS.
        assertEquals(WheelManagerRules.Layout.SCALE, wideConfig.layout)

        val radial = cache.config(StudioMode.RADIAL, wide, true)
        assertEquals(WheelManagerRules.Layout.RADIAL, radial.layout)
        assertEquals(InstrumentWheelGeometry.STANDARD, radial.geometry)
    }

    @Test fun theToneRulesAreRememberedAndFollowTheVoicing() {
        installShared()
        val cache = WheelManagerCache()
        val scale = InstrumentLibrary.scaleWheel
        val triads = cache.toneRules(StudioMode.SCALE, scale, ChordVoicing.TRIAD)
        assertEquals(WheelManagerRules.toneRules(StudioMode.SCALE, scale.rules, ChordVoicing.TRIAD), triads)
        assertSame(triads, cache.toneRules(StudioMode.SCALE, scale, ChordVoicing.TRIAD))
        assertEquals(ChordVoicing.SEVENTH, cache.toneRules(StudioMode.SCALE, scale, ChordVoicing.SEVENTH).voicing)
        // Outside Split and Scale the Split built-in's rules, whatever the wheel instrument.
        assertEquals(
            InstrumentSpec.NoteSource.CHORD_TONES_THREE_OCTAVES,
            cache.toneRules(StudioMode.RADIAL, scale, ChordVoicing.SEVENTH).noteSource,
        )
    }

    @Test fun aNewLibraryPublishInvalidatesTheMemo() {
        val cache = WheelManagerCache()
        val before = InstrumentLibrary.scaleWheel
        cache.config(StudioMode.SCALE, before, false)
        installShared()
        val after = InstrumentLibrary.scaleWheel
        assertNotSame(before, after)
        // The wheels are resolved once per publish, not searched on every read.
        assertSame(after, InstrumentLibrary.scaleWheel)
        assertSame(InstrumentLibrary.splitWheel, InstrumentLibrary.splitWheel)
        assertEquals(WheelManagerRules.configure(StudioMode.SCALE, after.rules, false), cache.config(StudioMode.SCALE, after, false))
    }

    // ---- wheelMelodyLanes keeps its iOS meaning ----------------------------------------------

    /**
     * iOS `EngineController.wheelMelodyLanes(degree:)` is the voiced chord across three octaves in
     * every mode; the Scale wheel's one scale octave reaches the manager only through
     * `chordMelodyTones` (the engine's `toneRules.noteLanes`, `wheelNoteLanes`).
     */
    @Test fun inScaleModeTheMelodyLanesStayTheChordWhileTheNoteLanesAreTheScale() {
        installShared()
        val rules = WheelManagerCache().toneRules(StudioMode.SCALE, InstrumentLibrary.scaleWheel, ChordVoicing.TRIAD)
        assertEquals(listOf(60, 62, 64, 65, 67, 69, 71), rules.noteLanes(MusicKey.C, cMajor, 0))
        val chord = wheelMelodyLanes(MusicKey.C, cMajor.intervals, 0, ChordVoicing.TRIAD)
        assertEquals(9, chord.size)
        assertEquals(12, wheelMelodyLanes(MusicKey.C, cMajor.intervals, 0, ChordVoicing.SEVENTH).size)
    }
}
