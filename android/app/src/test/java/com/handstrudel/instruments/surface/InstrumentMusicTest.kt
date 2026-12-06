package com.handstrudel.instruments.surface

import com.handstrudel.instruments.InstrumentLayout.Drum
import com.handstrudel.instruments.InstrumentLayout.Expression
import com.handstrudel.instruments.InstrumentLayout.Labels
import com.handstrudel.instruments.InstrumentLayout.Role
import com.handstrudel.instruments.InstrumentLayout.Zone
import com.handstrudel.instruments.surface.SurfaceTestSupport.context
import com.handstrudel.models.ChordVoicing
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import org.junit.Assert.assertEquals
import org.junit.Test

// Owner: surfaces. `InstrumentMusic` (iOS `InstrumentMusic` in
// `iOS/Engine/InstrumentSurfacePlayer.swift`): what zones play and show with the player's music.
class InstrumentMusicTest {
    private val cMajor = context()

    private fun notes(zone: Zone, band: Int = 0, held: Int? = null, ctx: InstrumentMusicContext = cMajor): List<Int> =
        (InstrumentMusic.sound(zone, band, held, ctx) as ZoneSound.Notes).midis

    @Test
    fun testNotesFollowThePlayersKeyAndScale() {
        assertEquals(listOf(60), notes(Zone(Role.NOTE, degree = 0)))
        assertEquals("degree 8 = second degree an octave up", listOf(74), notes(Zone(Role.NOTE, degree = 8)))
        val dPentatonic = context(MusicKey.D, Scale.PENTATONIC)
        assertEquals(listOf(62), notes(Zone(Role.NOTE, degree = 0), ctx = dPentatonic))
        assertEquals("degree 8 of 5 = 4th degree up an octave", listOf(81), notes(Zone(Role.NOTE, degree = 8), ctx = dPentatonic))
        // The zone's octave and the band add up.
        assertEquals(listOf(60 - 12 + 12), notes(Zone(Role.NOTE, degree = 0, octave = -1), band = 1))
        assertEquals(listOf(48 - 12), notes(Zone(Role.NOTE, degree = 0, octave = -1), band = -1))
        // A missing degree is the root.
        assertEquals(listOf(60), notes(Zone(Role.NOTE)))
    }

    @Test
    fun testChordsFollowTheProgressionAndChordTonesFollowTheHeldChord() {
        assertEquals("slot 1 = V = G", listOf(55, 59, 62), notes(Zone(Role.CHORD, slot = 1)))
        assertEquals("slot 2 = vi = A minor", listOf(57, 60, 64), notes(Zone(Role.CHORD, slot = 2)))
        assertEquals("slots wrap around", notes(Zone(Role.CHORD, slot = 1)), notes(Zone(Role.CHORD, slot = 5)))
        assertEquals(listOf(60, 64, 67), notes(Zone(Role.CHORD, slot = 0), band = 1))
        // Chord tones: one octave above, the resting chord (I) when nothing is held.
        assertEquals(listOf(60), notes(Zone(Role.CHORD_TONE, tone = 0)))
        assertEquals(listOf(71), notes(Zone(Role.CHORD_TONE, tone = 1), held = 4))
        assertEquals("the seventh of G", listOf(77), notes(Zone(Role.CHORD_TONE, tone = 3), held = 4))
        assertEquals("tone clamps into the chord", listOf(77), notes(Zone(Role.CHORD_TONE, tone = 9), held = 4))
        // The engine never passes a voicing: triads. A seventh voicing adds the seventh.
        assertEquals(4, notes(Zone(Role.CHORD, slot = 0), ctx = cMajor.copy(voicing = ChordVoicing.SEVENTH)).size)
    }

    @Test
    fun chordDegreeWrapsAndAnEmptyProgressionIsTheRoot() {
        assertEquals(4, InstrumentMusic.chordDegree(5, cMajor))
        assertEquals(3, InstrumentMusic.chordDegree(-1, cMajor))
        assertEquals(0, InstrumentMusic.chordDegree(3, context(progression = emptyList())))
        assertEquals(0, InstrumentMusic.restingChordDegree(cMajor))
    }

    @Test
    fun drumsAndExpressionsAreNotNotes() {
        assertEquals(ZoneSound.Drum(Drum.SNARE), InstrumentMusic.sound(Zone(Role.DRUM, drum = Drum.SNARE), 0, null, cMajor))
        assertEquals(ZoneSound.Drum(Drum.KICK), InstrumentMusic.sound(Zone(Role.DRUM), 0, null, cMajor))
        assertEquals(ZoneSound.Expression(Expression.FILTER), InstrumentMusic.sound(Zone(Role.EXPRESSION), 0, null, cMajor))
    }

    @Test
    fun notesStyleLabels() {
        assertEquals("C", InstrumentMusic.label(Zone(Role.NOTE, degree = 0), Labels.NOTES, null, cMajor))
        assertEquals("D", InstrumentMusic.label(Zone(Role.NOTE, degree = 8), Labels.NOTES, null, cMajor))
        assertEquals("Gmaj", InstrumentMusic.label(Zone(Role.CHORD, slot = 1), Labels.NOTES, null, cMajor))
        assertEquals("Amin", InstrumentMusic.label(Zone(Role.CHORD, slot = 2), Labels.NOTES, null, cMajor))
        assertEquals("Gmaj⁷", InstrumentMusic.label(Zone(Role.CHORD, slot = 1), Labels.NOTES, null, cMajor.copy(voicing = ChordVoicing.SEVENTH)))
        assertEquals("B", InstrumentMusic.label(Zone(Role.CHORD_TONE, tone = 1), Labels.NOTES, 4, cMajor))
    }

    @Test
    fun degreeStyleLabels() {
        assertEquals("1", InstrumentMusic.label(Zone(Role.NOTE, degree = 0), Labels.DEGREES, null, cMajor))
        assertEquals("2", InstrumentMusic.label(Zone(Role.NOTE, degree = 8), Labels.DEGREES, null, cMajor))
        assertEquals("5", InstrumentMusic.label(Zone(Role.NOTE, degree = 4), Labels.DEGREES, null, context(scale = Scale.PENTATONIC)))
        assertEquals(listOf("I", "V", "VI", "IV"), (0..3).map { InstrumentMusic.label(Zone(Role.CHORD, slot = it), Labels.DEGREES, null, cMajor) })
        assertEquals("XII", InstrumentMusic.label(Zone(Role.CHORD, slot = 0), Labels.DEGREES, null, context(progression = listOf(15))))
        assertEquals(listOf("R", "3", "5", "7", "7"), listOf(0, 1, 2, 3, 6).map { InstrumentMusic.label(Zone(Role.CHORD_TONE, tone = it), Labels.DEGREES, null, cMajor) })
    }

    @Test
    fun titlesNoneAndCustomLabels() {
        val drumTitles = Drum.entries.map { InstrumentMusic.label(Zone(Role.DRUM, drum = it), Labels.DEGREES, null, cMajor) }
        assertEquals(listOf("Kick", "Snare", "Hi-hat", "Crash", "Ride", "Tom"), drumTitles)
        val expressionTitles = Expression.entries.map { InstrumentMusic.label(Zone(Role.EXPRESSION, parameter = it), Labels.NOTES, null, cMajor) }
        assertEquals(listOf("Filter", "Hi-pass", "Reverb", "Delay", "Volume", "Pan", "Drive", "Crush"), expressionTitles)
        for (zone in listOf(Zone(Role.NOTE, degree = 2), Zone(Role.CHORD, slot = 1), Zone(Role.DRUM, drum = Drum.RIDE), Zone(Role.EXPRESSION, parameter = Expression.PAN))) {
            assertEquals("", InstrumentMusic.label(zone, Labels.NONE, null, cMajor))
        }
        assertEquals("Boom", InstrumentMusic.label(Zone(Role.DRUM, drum = Drum.KICK, label = "Boom"), Labels.NONE, null, cMajor))
        assertEquals("Hi", InstrumentMusic.label(Zone(Role.NOTE, label = "Hi"), Labels.DEGREES, null, cMajor))
    }

    @Test
    fun soundDescriptions() {
        assertEquals("C4", InstrumentMusic.soundDescription(Zone(Role.NOTE, degree = 0), null, cMajor))
        assertEquals("A3 C4 E4", InstrumentMusic.soundDescription(Zone(Role.CHORD, slot = 2), null, cMajor))
        assertEquals("hihat", InstrumentMusic.soundDescription(Zone(Role.DRUM, drum = Drum.HIHAT), null, cMajor))
        assertEquals("lpf", InstrumentMusic.soundDescription(Zone(Role.EXPRESSION, parameter = Expression.FILTER), null, cMajor))
        assertEquals("shape", InstrumentMusic.soundDescription(Zone(Role.EXPRESSION, parameter = Expression.DRIVE), null, cMajor))
        assertEquals("gain", InstrumentMusic.soundDescription(Zone(Role.EXPRESSION, parameter = Expression.VOLUME), null, cMajor))
    }
}
