package com.handstrudel.engine

import com.handstrudel.engine.instruments.WheelManagerRules
import com.handstrudel.instruments.InstrumentLibrary
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.instruments.InstrumentWheelGeometry
import com.handstrudel.models.ChordVoicing
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import com.handstrudel.models.ScaleSelection
import com.handstrudel.support.SharedFiles
import com.handstrudel.ui.studio.common.StudioMusic
import com.handstrudel.ui.studio.common.WheelGeometry
import com.handstrudel.ui.studio.common.WheelGeometry.ChordSubzone
import com.handstrudel.ui.studio.common.WheelGeometry.Zone
import com.handstrudel.ui.studio.overlays.WheelOverlayLabels
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * The Scale/Split wheel playing an instrument file (1.0.3, #107): the manager configuration
 * (iOS `configureWheelManager`), the tone tables (`chordMelodyTones`), the overlay's touch
 * geometry (`SplitTouchUIView.geometry`) and labels, and the note a finger plays. The built-in
 * files must give exactly the 1.0.2 wheels.
 */
class WheelRulesTouchTest {
    private val c = MusicKey.C
    private val major: ScaleSelection = ScaleSelection.BuiltIn(Scale.MAJOR)
    private val minor: ScaleSelection = ScaleSelection.BuiltIn(Scale.MINOR)

    @Before fun installLibrary() {
        InstrumentLibrary.installFrom(SharedFiles.instrumentLibrary().map { it.readBytes() })
    }

    @After fun resetLibrary() {
        InstrumentLibrary.resetForTests()
    }

    /** The engine's `wheelRules`: the file's rules with the player's voicing. */
    private fun rulesOf(spec: InstrumentSpec, voicing: ChordVoicing) = spec.rules.copy(voicing = voicing)

    private val wideWheel: InstrumentSpec
        get() = InstrumentLibrary.all.first { it.id == "demo.wide-wheel" }

    /** A chord-tone wheel with a note octave band, chords on the right. */
    private val bandedToneWheel = InstrumentLibrary.splitWheel.copy(
        id = "community.banded", name = "Banded",
        surface = InstrumentSpec.SplitWheel(radius = 0.9, restRadius = 0.45, octaveBandRadius = 0.7),
        chords = InstrumentSpec.Chords(InstrumentSpec.Side.RIGHT),
        notes = InstrumentSpec.Notes(InstrumentSpec.NoteSource.CHORD_TONES_THREE_OCTAVES, octaveBand = true),
    )

    // ---- configureWheelManager ----

    @Test fun builtInWheelsConfigureTheManagerAsIn102() {
        for (swap in listOf(false, true)) {
            val scale = WheelManagerRules.configure(StudioMode.SCALE, rulesOf(InstrumentLibrary.scaleWheel, ChordVoicing.SEVENTH), swap)
            assertEquals(WheelManagerRules.Config(WheelManagerRules.Layout.SCALE, InstrumentWheelGeometry.STANDARD, true, swap), scale)
            val split = WheelManagerRules.configure(StudioMode.SPLIT, rulesOf(InstrumentLibrary.splitWheel, ChordVoicing.TRIAD), swap)
            // Split's band flag is false, which the manager ignores in the Split layout.
            assertEquals(WheelManagerRules.Config(WheelManagerRules.Layout.SPLIT, InstrumentWheelGeometry.STANDARD, false, swap), split)
        }
        // The standard geometry is the core's and the overlay's constants.
        assertEquals(WheelGeometry.SPLIT_RADIUS_FRACTION, InstrumentWheelGeometry.STANDARD.radius, 0.0)
        assertEquals(WheelGeometry.SPLIT_DEADZONE, InstrumentWheelGeometry.STANDARD.restRadius, 0.0)
        assertEquals(WheelGeometry.SPLIT_OCTAVE_BAND_THRESHOLD, InstrumentWheelGeometry.STANDARD.octaveBandRadius, 0.0)
    }

    @Test fun otherModesKeepTheStandardWheelAndThePlayersSwap() {
        val custom = rulesOf(bandedToneWheel, ChordVoicing.TRIAD)
        for (mode in StudioMode.entries.filter { it != StudioMode.SPLIT && it != StudioMode.SCALE }) {
            for (swap in listOf(false, true)) {
                val config = WheelManagerRules.configure(mode, custom, swap)
                val layout = if (mode == StudioMode.RADIAL) WheelManagerRules.Layout.RADIAL else WheelManagerRules.Layout.GRID
                assertEquals(WheelManagerRules.Config(layout, InstrumentWheelGeometry.STANDARD, true, swap), config)
            }
        }
    }

    @Test fun aCustomWheelGivesTheManagerItsRadiiBandAndChordSide() {
        val rules = rulesOf(bandedToneWheel, ChordVoicing.TRIAD)
        val config = WheelManagerRules.configure(StudioMode.SPLIT, rules, playerSwap = false)
        // Chord tones with a note band run on the Scale layout, which has the band.
        assertEquals(WheelManagerRules.Layout.SCALE, config.layout)
        assertEquals(InstrumentWheelGeometry(0.9, 0.45, 0.7), config.geometry)
        assertTrue(config.melodyOctaveBand)
        // Chords on the right; the player's swap mirrors that.
        assertTrue(config.swapHands)
        assertFalse(WheelManagerRules.configure(StudioMode.SPLIT, rules, playerSwap = true).swapHands)

        // The Wide Wheel (a Scale-source file without changes to the band) keeps the Scale layout.
        val wide = WheelManagerRules.configure(StudioMode.SCALE, rulesOf(wideWheel, ChordVoicing.SEVENTH), false)
        assertEquals(WheelManagerRules.Layout.SCALE, wide.layout)
        assertEquals(wideWheel.rules.geometry, wide.geometry)
    }

    // ---- chordMelodyTones ----

    @Test fun toneRulesFollowTheWheelInWheelModesAndTheSplitBuiltInElsewhere() {
        val wheel = rulesOf(InstrumentLibrary.scaleWheel, ChordVoicing.TRIAD)
        assertEquals(wheel, WheelManagerRules.toneRules(StudioMode.SCALE, wheel, ChordVoicing.TRIAD))
        for (mode in listOf(StudioMode.RADIAL, StudioMode.CHORD_MELODY, StudioMode.SOUNDFONT, StudioMode.GRID)) {
            val rules = WheelManagerRules.toneRules(mode, wheel, ChordVoicing.SEVENTH)
            assertEquals(InstrumentSpec.NoteSource.CHORD_TONES_THREE_OCTAVES, rules.noteSource)
            assertEquals(ChordVoicing.SEVENTH, rules.voicing)
            // The 1.0.2 tables: the voiced chord, and that chord across three octaves.
            for (degree in 0 until 7) {
                assertEquals(ChordVoicing.SEVENTH.notes(c, major, degree), rules.chordTones(c, major, degree))
                assertEquals(
                    com.handstrudel.models.wheelMelodyLanes(c, major.intervals, degree, ChordVoicing.SEVENTH),
                    rules.noteLanes(c, major, degree),
                )
            }
        }
    }

    @Test fun builtInWheelsDrawAndLabelAsIn102() {
        for (voicing in ChordVoicing.entries) for (scale in listOf(major, minor)) for (degree in 0 until 7) {
            val intervals = scale.intervals
            for (scaleMode in listOf(true, false)) {
                val spec = if (scaleMode) InstrumentLibrary.scaleWheel else InstrumentLibrary.splitWheel
                val rules = rulesOf(spec, voicing)
                val lanes = rules.noteLanes(c, scale, degree)
                assertEquals(StudioMusic.splitMelodyMidis(c, intervals, degree, scaleMode, voicing), lanes)
                assertEquals(
                    StudioMusic.splitChordToneLanes(c, intervals, lanes, degree, scaleMode, voicing),
                    rules.chordToneLanes(c, scale, degree, lanes),
                )
                assertEquals(
                    StudioMusic.splitChordNames(c, intervals, listOf(0, 4, 5, 3), voicing),
                    WheelOverlayLabels.chordNames(c, intervals, listOf(0, 4, 5, 3), rules),
                )
                val chordTones = rules.chordToneLanes(c, scale, degree, lanes)
                // 1.0.2 drew the note band in Scale mode only.
                assertEquals(scaleMode, WheelOverlayLabels.drawsNoteBand(rules.notesOctaveBand, chordTones, 0))
            }
        }
    }

    @Test fun radialChordNamesCarryTheSeventhMark() {
        // Release 1.0.3 commit 951ef38: Radial names chords with the voicing-aware helper.
        val sevenths = StudioMusic.splitChordNames(c, major.intervals, listOf(0, 4, 5, 3), ChordVoicing.SEVENTH)
        assertEquals(listOf("Cmaj⁷", "Gmaj⁷", "Amin⁷", "Fmaj⁷"), sevenths)
        val triads = StudioMusic.splitChordNames(c, major.intervals, listOf(0, 4, 5, 3), ChordVoicing.TRIAD)
        assertEquals(listOf("Cmaj", "Gmaj", "Amin", "Fmaj"), triads)
    }

    // ---- touch ----

    /** A point at [radius] (fraction of the 1000 px wheel's outer radius × [wheelRadius]) and [angle] degrees from the top. */
    private fun point(angle: Double, radius: Double, wheelRadius: Double = 1.0): Pair<Float, Float> {
        val r = 500.0 * wheelRadius * radius
        val a = Math.toRadians(angle)
        return (500 + r * sin(a)).toFloat() to (500 - r * cos(a)).toFloat()
    }

    private fun zone(angle: Double, radius: Double, rules: com.handstrudel.instruments.WheelRules, swap: Boolean = false): Zone? {
        val (x, y) = point(angle, radius, rules.geometry.radius)
        val g = rules.geometry
        return WheelGeometry.splitZoneForPoint(
            x, y, 1000f, 1000f, zoneCount = 4, melodyCount = 9, swapHands = swap, melodyOctaveBand = rules.notesOctaveBand,
            wheelRadius = g.radius, restRadius = g.restRadius, octaveBandRadius = g.octaveBandRadius,
        )
    }

    @Test fun touchUsesTheInstrumentsRestHoleAndOctaveRim() {
        val standard = rulesOf(InstrumentLibrary.splitWheel, ChordVoicing.TRIAD)
        val custom = rulesOf(bandedToneWheel, ChordVoicing.TRIAD).copy(chordsOnRight = false)
        // Radius 0.40 is a chord on the standard wheel and rests in the custom wheel's 0.45 hole.
        assertEquals(Zone.Chord(ChordSubzone(0, 0)), zone(340.0, 0.40, standard))
        assertNull(zone(340.0, 0.40, custom))
        // Radius 0.75 is on the custom wheel's 0.70 rim (upper half of the wedge → +1), not the standard 0.80.
        assertEquals(Zone.Chord(ChordSubzone(0, 0)), zone(340.0, 0.75, standard))
        assertEquals(Zone.Chord(ChordSubzone(0, 1)), zone(340.0, 0.75, custom))
        // The notes side has a rim only when the file has a note octave band.
        assertEquals(Zone.Melody(8, 0), zone(5.0, 0.95, standard))
        assertEquals(Zone.Melody(8, 1), zone(5.0, 0.95, custom))
    }

    @Test fun defaultGeometryParametersAreTheBuiltInWheel() {
        for (angle in listOf(5.0, 60.0, 170.0, 200.0, 300.0, 355.0)) for (radius in listOf(0.2, 0.37, 0.6, 0.81, 0.99)) {
            val (x, y) = point(angle, radius)
            for (band in listOf(false, true)) {
                val legacy = WheelGeometry.splitZoneForPoint(x, y, 1000f, 1000f, 4, 7, false, melodyOctaveBand = band)
                val explicit = WheelGeometry.splitZoneForPoint(
                    x, y, 1000f, 1000f, 4, 7, false, melodyOctaveBand = band,
                    wheelRadius = 1.0, restRadius = 0.36, octaveBandRadius = 0.80,
                )
                assertEquals(legacy, explicit)
            }
        }
        val labels = listOf("A", "B", "C")
        assertEquals(
            WheelGeometry.splitAccessibleWedges(1000f, 800f, labels, labels, false, 22f, 44f),
            WheelGeometry.splitAccessibleWedges(1000f, 800f, labels, labels, false, 22f, 44f, 1.0, 0.36, 0.80),
        )
    }

    @Test fun accessibleWedgesSitOnTheInstrumentsBaseBand() {
        val wedges = WheelGeometry.splitAccessibleWedges(
            1000f, 1000f, listOf("C"), listOf("E"), swapHands = false, minSize = 22f, maxSize = 44f,
            wheelRadius = 0.8, restRadius = 0.4, octaveBandRadius = 0.7,
        )
        // outer 400 px; anchor radius 400 × (0.4 + 0.7) / 2 = 220 px from the centre.
        for (w in wedges) {
            val d = Math.hypot((w.x - 500f).toDouble(), (w.y - 500f).toDouble())
            assertEquals(220.0, d, 0.01)
        }
    }

    @Test fun aNoteTouchShiftsTheOctaveOnlyWithANoteBand() {
        val banded = rulesOf(bandedToneWheel, ChordVoicing.TRIAD)
        val plain = rulesOf(InstrumentLibrary.splitWheel, ChordVoicing.TRIAD)
        val lanes = banded.noteLanes(c, major, 0)
        assertEquals(listOf(48, 52, 55, 60, 64, 67, 72, 76, 79), lanes)
        assertEquals(WheelTouch.Melody(64 + 12, MelodySubzone(4, 1)), WheelTouch.melody(lanes, 4, 1, banded.notesOctaveBand))
        assertEquals(WheelTouch.Melody(64, MelodySubzone(4, 0)), WheelTouch.melody(lanes, 4, 1, plain.notesOctaveBand))
        // The Scale wheel's lanes are one scale octave whatever chord is held.
        val scaleRules = rulesOf(InstrumentLibrary.scaleWheel, ChordVoicing.SEVENTH)
        assertEquals(listOf(60, 62, 64, 65, 67, 69, 71), scaleRules.noteLanes(c, major, 4))
        assertEquals(WheelTouch.Melody(62 - 12, MelodySubzone(1, -1)), WheelTouch.melody(scaleRules.noteLanes(c, major, 4), 1, -1, true))
    }

    @Test fun chordToneHighlightFollowsTheInstrument() {
        val withHighlight = rulesOf(InstrumentLibrary.scaleWheel, ChordVoicing.TRIAD)
        val lanes = withHighlight.noteLanes(c, major, 0)
        assertEquals(setOf(0, 2, 4), withHighlight.chordToneLanes(c, major, 0, lanes))
        val without = withHighlight.copy(highlightChordTones = false)
        assertEquals(emptySet<Int>(), without.chordToneLanes(c, major, 0, lanes))
        assertFalse(WheelOverlayLabels.drawsNoteBand(false, emptySet(), 0))
        assertTrue(WheelOverlayLabels.drawsNoteBand(false, setOf(1), 0))
        assertTrue(WheelOverlayLabels.drawsNoteBand(false, emptySet(), -1))
    }

    /** Port of iOS `testTouchUsesTheInstrumentsRestHoleAndOctaveRim` (a 400 × 400 wheel, 5 notes, note band on). */
    @Test fun testTouchUsesTheInstrumentsRestHoleAndOctaveRim() {
        fun zoneAt(degrees: Double, fraction: Double, radius: Double, g: InstrumentWheelGeometry): Zone? {
            val a = Math.toRadians(degrees)
            val x = (200 + sin(a) * 200 * radius * fraction).toFloat()
            val y = (200 - cos(a) * 200 * radius * fraction).toFloat()
            return WheelGeometry.splitZoneForPoint(
                x, y, 400f, 400f, zoneCount = 4, melodyCount = 5, swapHands = false, melodyOctaveBand = true,
                wheelRadius = g.radius, restRadius = g.restRadius, octaveBandRadius = g.octaveBandRadius,
            )
        }
        val wedge = 180.0 / 5
        // Standard wheel: 0.32 of the radius is still the rest hole.
        assertNull(zoneAt(0.5 * wedge, 0.32, 1.0, InstrumentWheelGeometry.STANDARD))

        val g = InstrumentWheelGeometry(radius = 0.94, restRadius = 0.28, octaveBandRadius = 0.74)
        assertEquals(Zone.Melody(4, 0), zoneAt(0.5 * wedge, 0.32, 0.94, g))
        assertEquals(Zone.Melody(4, 1), zoneAt(0.25 * wedge, 0.77, 0.94, g))
        assertEquals(Zone.Melody(4, -1), zoneAt(0.75 * wedge, 0.77, 0.94, g))
        assertNull(zoneAt(0.5 * wedge, 0.25, 0.94, g))
    }

    /**
     * The manager half of iOS `testPlayingAnInstrumentKeepsThePlayersSoundAndAdaptsToIt`: the Wide
     * Wheel in D pentatonic configures the Scale layout with its radii, fans one wedge per scale
     * note and keeps the player's 7ths. (The engine half is in `EngineInstrumentsTest`.)
     */
    @Test fun theWideWheelAdaptsToThePlayersMusic() {
        val rules = rulesOf(wideWheel, ChordVoicing.SEVENTH)
        val config = WheelManagerRules.configure(StudioMode.SCALE, rules, playerSwap = false)
        assertEquals(WheelManagerRules.Layout.SCALE, config.layout)
        assertEquals(InstrumentWheelGeometry(1.0, 0.26, 0.7), config.geometry)
        val pentatonic = ScaleSelection.BuiltIn(Scale.PENTATONIC)
        val tones = WheelManagerRules.toneRules(StudioMode.SCALE, rules, ChordVoicing.SEVENTH)
        assertEquals(5, tones.noteLanes(MusicKey.D, pentatonic, 0).size)
        assertEquals(
            com.handstrudel.models.chordNotesWithSeventh(MusicKey.D, pentatonic, 0),
            tones.chordTones(MusicKey.D, pentatonic, 0),
        )
        // Changing the player's scale reshapes the same instrument.
        assertEquals(7, tones.noteLanes(MusicKey.D, major, 0).size)
    }
}
