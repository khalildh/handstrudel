package com.handstrudel.instruments

import com.handstrudel.engine.StudioMode
import com.handstrudel.models.ChordVoicing
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.chordNotes
import com.handstrudel.models.chordNotesWithSeventh
import com.handstrudel.models.scaleNotesOneOctave
import com.handstrudel.ui.studio.common.WheelGeometry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * iOS `InstrumentSpecTests`: the loader's own rules and what the wheel takes from an instrument
 * file. The built-in wheels are the files of `shared/instruments/library`.
 */
class InstrumentSpecTest {
    private val major: ScaleSelection = ScaleSelection.BuiltIn(Scale.MAJOR)
    private val minor: ScaleSelection = ScaleSelection.BuiltIn(Scale.MINOR)
    private val pentatonic: ScaleSelection = ScaleSelection.BuiltIn(Scale.PENTATONIC)

    private val scaleWheel = InstrumentTestSupport.library("scale-wheel")
    private val splitWheel = InstrumentTestSupport.library("split-wheel")

    private fun wheel(vararg changes: Pair<String, Any>): JsonObject {
        var json = InstrumentTestSupport.fixtureInput("valid-scale-wheel")
        for ((path, value) in changes) {
            val element = when (value) {
                is String -> JsonPrimitive(value)
                is Number -> JsonPrimitive(value)
                is Boolean -> JsonPrimitive(value)
                else -> error("unsupported $value")
            }
            val keys = path.split('.')
            json = if (keys.size == 1) JsonObject(json + (keys[0] to element))
            else JsonObject(json + (keys[0] to JsonObject((json.getValue(keys[0]) as JsonObject) + (keys[1] to element))))
        }
        return json
    }

    // ---- Loading ----

    @Test fun oversizedAndNonJsonFilesAreRejected() {
        assertEquals(listOf(InstrumentIssue.TOO_LARGE), InstrumentSpec.load(ByteArray(InstrumentSpec.BYTE_LIMIT + 1) { 32 }).issues)
        assertEquals(listOf(InstrumentIssue.MALFORMED), InstrumentSpec.load("not json".toByteArray()).issues)
        assertEquals(listOf(InstrumentIssue.MALFORMED), InstrumentSpec.load("[]".toByteArray()).issues)
        assertEquals(listOf(InstrumentIssue.MALFORMED), InstrumentSpec.load(ByteArray(0)).issues)
        // Exactly at the limit the size is fine; what is inside decides.
        assertEquals(listOf(InstrumentIssue.MALFORMED), InstrumentSpec.load(ByteArray(InstrumentSpec.BYTE_LIMIT) { 32 }).issues)
        assertEquals(16 * 1024, InstrumentSpec.BYTE_LIMIT)
        assertNull(InstrumentSpec.load("not json".toByteArray()).spec)
    }

    @Test fun limitsAndNamesMatchTheFormat() {
        assertEquals("handstrudel.instrument", InstrumentSpec.FORMAT_NAME)
        assertEquals(2, InstrumentSpec.FORMAT_VERSION)
        assertEquals(1..2, InstrumentSpec.SUPPORTED_VERSIONS)
        assertEquals(40, InstrumentSpec.NAME_LIMIT)
        assertEquals(200, InstrumentSpec.DESCRIPTION_LIMIT)
        assertEquals("split_wheel", InstrumentSpec.SplitWheel.TYPE)
        assertEquals(0.7..1.0, InstrumentSpec.SplitWheel.RADIUS_RANGE)
        assertEquals(0.2..0.5, InstrumentSpec.SplitWheel.REST_RADIUS_RANGE)
        assertEquals(0.6, InstrumentSpec.SplitWheel.OCTAVE_BAND_RADIUS_MIN, 0.0)
        assertEquals(0.92, InstrumentSpec.SplitWheel.OCTAVE_BAND_RADIUS_MAX, 0.0)
        assertEquals(0.25, InstrumentSpec.SplitWheel.MINIMUM_BASE_BAND, 0.0)
    }

    @Test fun idsAreLowercaseSlugsOfAtMostEightyCharacters() {
        for (id in listOf("a", "builtin.scale-wheel", "gen.orbit_2", "0abc", "a".repeat(80))) assertTrue(id, InstrumentSpec.isValidId(id))
        for (id in listOf("", "Not An Id", ".hidden", "-dash", "_under", "UPPER", "a b", "a/b", "é", "a".repeat(81), "a\n")) {
            assertFalse(id, InstrumentSpec.isValidId(id))
        }
        assertEquals(listOf(InstrumentIssue.ID_INVALID), InstrumentTestSupport.load(wheel("id" to "Scale Wheel")).issues)
    }

    @Test fun roundedIsSixDecimalsHalfAwayFromZero() {
        assertEquals(0.75, InstrumentSpec.rounded(0.5 + 0.25), 0.0)
        assertEquals(0.3, InstrumentSpec.rounded(0.1 + 0.2), 0.0) // 0.30000000000000004
        assertEquals(0.4, InstrumentSpec.rounded(0.7 - 0.3), 0.0) // 0.39999999999999997
        assertEquals(0.123457, InstrumentSpec.rounded(0.1234567), 0.0)
        assertEquals(0.123456, InstrumentSpec.rounded(0.1234564), 0.0)
        assertEquals(-0.123457, InstrumentSpec.rounded(-0.1234567), 0.0)
        assertEquals(-0.054706, InstrumentSpec.rounded(-0.0547064), 0.0)

        // Halves go away from zero, never to the even neighbour (Swift's `rounded()`; Kotlin's
        // `round` goes to even). Only values whose millionths are exactly k + 0.5 are halves.
        var halves = 0
        var evenHalves = 0
        for (k in 0..4000) {
            val value = (k + 0.5) / 1_000_000
            if (value * 1_000_000 != k + 0.5) continue
            halves += 1
            if (k % 2 == 0) evenHalves += 1
            assertEquals("$k.5 millionths", (k + 1).toDouble() / 1_000_000, InstrumentSpec.rounded(value), 0.0)
            assertEquals("-$k.5 millionths", -(k + 1).toDouble() / 1_000_000, InstrumentSpec.rounded(-value), 0.0)
        }
        assertTrue("only $halves exact halves, $evenHalves of them even", halves > 1000 && evenHalves > 500)

        // The largest value under half a millionth stays down (adding 0.5 before flooring
        // would carry it up to one).
        var under = 0.5e-6
        while (under * 1_000_000 >= 0.5) under = Math.nextDown(under)
        assertEquals(0.0, InstrumentSpec.rounded(under), 0.0)
        assertEquals(0.0, InstrumentSpec.rounded(-under), 0.0)
        assertEquals(0.0, InstrumentSpec.rounded(0.0), 0.0)
        assertEquals(1.0, InstrumentSpec.rounded(1.0), 0.0)
        assertEquals(-100.0, InstrumentSpec.rounded(-100.0), 0.0)
        // Whole numbers too large to have a fraction pass through.
        assertEquals(1e300, InstrumentSpec.rounded(1e300), 1e285)
    }

    @Test fun namesAreTrimmedAndCutByCharacterNotByCodeUnit() {
        assertEquals("Wheel", InstrumentSpec.trim("  Wheel \n", 40))
        assertEquals("", InstrumentSpec.trim(" \t ", 40))
        // 40 characters, then trimmed again when the cut lands after a space.
        assertEquals("a".repeat(39), InstrumentSpec.trim("a".repeat(39) + " b", 40))
        // An emoji is one character in two UTF-16 units: it is kept whole or dropped whole.
        val emoji = "🎵"
        assertEquals("a".repeat(39) + emoji, InstrumentSpec.trim("a".repeat(39) + emoji + "tail", 40))
        assertEquals("a".repeat(40), InstrumentSpec.trim("a".repeat(40) + emoji, 40))
        assertEquals(emoji.repeat(40), InstrumentSpec.trim(emoji.repeat(45), 40))
        // A letter and its combining accent are one character.
        val accented = "é"
        assertEquals(accented.repeat(3), InstrumentSpec.trim(accented.repeat(5), 3))

        val long = InstrumentTestSupport.load(wheel("name" to "  " + emoji.repeat(45) + "  "))
        assertEquals(listOf(InstrumentIssue.NAME_TRIMMED), long.issues)
        assertEquals(emoji.repeat(40), long.spec!!.name)
        assertEquals(listOf(InstrumentIssue.NAME_MISSING), InstrumentTestSupport.load(wheel("name" to "   ")).issues)

        val described = InstrumentTestSupport.load(wheel("description" to "d".repeat(250)))
        assertEquals(listOf(InstrumentIssue.DESCRIPTION_TRIMMED), described.issues)
        assertEquals(200, described.spec!!.description!!.length)
        // A description of spaces is removed.
        val blank = InstrumentTestSupport.load(wheel("description" to "  "))
        assertEquals(listOf(InstrumentIssue.DESCRIPTION_TRIMMED), blank.issues)
        assertNull(blank.spec!!.description)
    }

    @Test fun theOctaveRimStaysOutsideTheRestHole() {
        // The base band (rim − rest hole) is at least 0.25 deep.
        val close = InstrumentTestSupport.load(wheel("surface.rest_radius" to 0.5, "surface.octave_band_radius" to 0.6))
        assertEquals(listOf(InstrumentIssue.OCTAVE_BAND_RADIUS_CLAMPED), close.issues)
        assertEquals(InstrumentSpec.SplitWheel(1.0, 0.5, 0.75), close.spec!!.surface)
        // Every radius out of range: reported in a fixed order, the rim measured from the clamped hole.
        val all = InstrumentTestSupport.load(
            wheel("surface.radius" to 0.2, "surface.rest_radius" to 0.9, "surface.octave_band_radius" to 0.99),
        )
        assertEquals(
            listOf(InstrumentIssue.RADIUS_CLAMPED, InstrumentIssue.REST_RADIUS_CLAMPED, InstrumentIssue.OCTAVE_BAND_RADIUS_CLAMPED),
            all.issues,
        )
        assertEquals(InstrumentSpec.SplitWheel(0.7, 0.5, 0.92), all.spec!!.surface)
        // In range: nothing to repair.
        val fine = InstrumentTestSupport.load(wheel("surface.radius" to 0.94, "surface.rest_radius" to 0.28, "surface.octave_band_radius" to 0.74))
        assertTrue(fine.issues.isEmpty())
        assertEquals(InstrumentWheelGeometry(0.94, 0.28, 0.74), fine.spec!!.rules.geometry)
    }

    @Test fun fieldsTheLoaderDoesNotKnowAreIgnoredButAnUnknownVocabularyIsRefused() {
        val future = InstrumentTestSupport.load(wheel("x_future" to "anything", "surface.x_glow" to 3))
        assertTrue(future.issues.isEmpty())
        assertEquals(InstrumentTestSupport.load(wheel()).spec, future.spec)
        assertEquals(listOf(InstrumentIssue.MALFORMED), InstrumentTestSupport.load(wheel("chords.side" to "top")).issues)
        assertEquals(listOf(InstrumentIssue.MALFORMED), InstrumentTestSupport.load(wheel("notes.source" to "whole_tone")).issues)
        assertEquals(listOf(InstrumentIssue.MALFORMED), InstrumentTestSupport.load(wheel("surface.type" to "hexagon")).issues)
        assertEquals(listOf(InstrumentIssue.MALFORMED), InstrumentTestSupport.load(wheel("surface.radius" to "wide")).issues)
        // A wheel is a wheel in either format version.
        val v2 = InstrumentTestSupport.load(wheel("format_version" to 2))
        assertTrue(v2.issues.isEmpty())
        assertFalse(v2.spec!!.isSurfaceInstrument)
        assertEquals(2, v2.spec!!.toJson().getValue("format_version").let { (it as JsonPrimitive).content.toInt() })
    }

    @Test fun derivedPropertiesFollowTheFile() {
        assertTrue(scaleWheel.isBuiltIn)
        assertFalse(InstrumentTestSupport.library("wide-wheel").isBuiltIn)
        assertFalse(scaleWheel.isAIGenerated)
        assertTrue(InstrumentTestSupport.load(wheel("ai_generated" to true)).spec!!.isAIGenerated)
        assertFalse(InstrumentTestSupport.load(wheel("ai_generated" to false)).spec!!.isAIGenerated)
        assertEquals("split_wheel", scaleWheel.surfaceType)
        assertEquals("grid", InstrumentTestSupport.library("note-grid").surfaceType)
        // Scale-note instruments run in Scale mode, chord-tone ones in Split.
        assertEquals(StudioMode.SCALE, scaleWheel.baseMode)
        assertEquals(StudioMode.SPLIT, splitWheel.baseMode)
        assertEquals(StudioMode.SCALE, InstrumentTestSupport.library("wide-wheel").baseMode)
    }

    // ---- The built-in wheels ----

    /** The built-in wheels now come from files; they must describe exactly the behaviour that used to be hard-coded. */
    @Test fun builtInWheelFilesMatchTheOriginalWheels() {
        val scale = scaleWheel.rules
        assertEquals(
            WheelRules(
                geometry = InstrumentWheelGeometry.STANDARD, chordsOnRight = false, voicing = ChordVoicing.SEVENTH,
                noteSource = InstrumentSpec.NoteSource.SCALE_ONE_OCTAVE, notesOctaveBand = true, highlightChordTones = true,
            ),
            scale,
        )
        val split = splitWheel.rules
        assertEquals(
            WheelRules(
                geometry = InstrumentWheelGeometry.STANDARD, chordsOnRight = false, voicing = ChordVoicing.TRIAD,
                noteSource = InstrumentSpec.NoteSource.CHORD_TONES_THREE_OCTAVES, notesOctaveBand = false, highlightChordTones = false,
            ),
            split,
        )
        assertEquals(InstrumentWheelGeometry(radius = 1.0, restRadius = 0.36, octaveBandRadius = 0.80), InstrumentWheelGeometry.STANDARD)
        // The same numbers the 1.0.2 overlay and touch code had as constants.
        assertEquals(WheelGeometry.SPLIT_RADIUS_FRACTION, InstrumentWheelGeometry.STANDARD.radius, 0.0)
        assertEquals(WheelGeometry.SPLIT_DEADZONE, InstrumentWheelGeometry.STANDARD.restRadius, 0.0)
        assertEquals(WheelGeometry.SPLIT_OCTAVE_BAND_THRESHOLD, InstrumentWheelGeometry.STANDARD.octaveBandRadius, 0.0)

        for ((key, mode) in listOf(MusicKey.C to major, MusicKey.D to minor, MusicKey.Eb to pentatonic)) {
            for (degree in 0 until 7) {
                assertEquals(chordNotesWithSeventh(key, mode, degree), scale.chordTones(key, mode, degree))
                assertEquals(scaleNotesOneOctave(key, mode), scale.noteLanes(key, mode, degree))
                val triad = chordNotes(key, mode, degree)
                assertEquals(triad, split.chordTones(key, mode, degree))
                assertEquals((0 until 3).flatMap { octave -> triad.map { it + octave * 12 } }.sorted(), split.noteLanes(key, mode, degree))
            }
        }
        assertEquals("⁷", scale.chordNameSuffix)
        assertEquals("", split.chordNameSuffix)
    }

    @Test fun theVoicingIsThePlayersNotTheFiles() {
        // A file only implies the default; the engine replaces it with the player's setting.
        val triads = scaleWheel.rules.copy(voicing = ChordVoicing.TRIAD)
        assertEquals(chordNotes(MusicKey.C, major, 0), triads.chordTones(MusicKey.C, major, 0))
        assertEquals("", triads.chordNameSuffix)
        // The Scale wheel's notes do not depend on the voicing; the highlighted lanes do.
        assertEquals(scaleWheel.rules.noteLanes(MusicKey.C, major, 0), triads.noteLanes(MusicKey.C, major, 0))
        val lanes = triads.noteLanes(MusicKey.C, major, 0)
        assertEquals(setOf(0, 2, 4), triads.chordToneLanes(MusicKey.C, major, 0, lanes))
        // Chord tones with sevenths: twelve lanes (four tones across three octaves).
        val sevenths = splitWheel.rules.copy(voicing = ChordVoicing.SEVENTH)
        assertEquals(12, sevenths.noteLanes(MusicKey.C, major, 0).size)
        assertEquals(9, splitWheel.rules.noteLanes(MusicKey.C, major, 0).size)
        // On a six-note scale the seventh lands on the next octave's root: no doubled lane.
        val blues: ScaleSelection = ScaleSelection.BuiltIn(Scale.BLUES)
        val bluesLanes = sevenths.noteLanes(MusicKey.C, blues, 0)
        assertEquals(bluesLanes.distinct(), bluesLanes)
        assertEquals(bluesLanes.sorted(), bluesLanes)
    }

    @Test fun chordToneHighlightFollowsTheInstrument() {
        val scale = scaleWheel.rules
        val lanes = scale.noteLanes(MusicKey.C, major, 0) // C D E F G A B
        assertEquals(setOf(0, 2, 4, 6), scale.chordToneLanes(MusicKey.C, major, 0, lanes))
        assertEquals(emptySet<Int>(), splitWheel.rules.chordToneLanes(MusicKey.C, major, 0, lanes))
        // The held chord decides: on V (G B D F) the lanes are D, F, G, B.
        assertEquals(setOf(1, 3, 4, 6), scale.chordToneLanes(MusicKey.C, major, 4, lanes))
    }

    @Test fun chordSideIsMirroredBySwapHands() {
        var rightHanded = scaleWheel.rules
        assertFalse(rightHanded.swapHands(playerSwap = false))
        assertTrue(rightHanded.swapHands(playerSwap = true))
        rightHanded = rightHanded.copy(chordsOnRight = true)
        assertTrue(rightHanded.swapHands(playerSwap = false))
        assertFalse(rightHanded.swapHands(playerSwap = true))
        // From a file.
        assertTrue(InstrumentTestSupport.load(wheel("chords.side" to "right")).spec!!.rules.chordsOnRight)
    }

    @Test fun theWideWheelIsAScaleWheelWithBiggerZones() {
        val wide = InstrumentTestSupport.library("wide-wheel")
        assertEquals("demo.wide-wheel", wide.id)
        assertEquals(InstrumentWheelGeometry(radius = 1.0, restRadius = 0.26, octaveBandRadius = 0.7), wide.rules.geometry)
        assertEquals(InstrumentSpec.NoteSource.SCALE_ONE_OCTAVE, wide.rules.noteSource)
        // One wedge per note of the player's scale, whatever the scale.
        assertEquals(5, wide.rules.noteLanes(MusicKey.D, pentatonic, 0).size)
        assertEquals(7, wide.rules.noteLanes(MusicKey.D, major, 0).size)
        assertEquals(chordNotesWithSeventh(MusicKey.D, pentatonic, 0), wide.rules.chordTones(MusicKey.D, pentatonic, 0))
    }
}
