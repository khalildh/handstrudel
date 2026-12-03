package com.handstrudel.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A post's note track as a Learn-mode song (iOS 1.0.2 #104, `NoteTrack.learnSong`). */
class LearnSongFromTrackTest {
    private fun note(t: Double, d: Double, m: Int, c: Boolean? = null) = NoteTrack.Note(t, d, m, c)
    private val major = ScaleSelection.BuiltIn(Scale.MAJOR)

    @Test fun teachesMelodyOnScaleLanesAtTheSetupTempo() {
        val lanes = scaleNotes(MusicKey.C, major, baseOctave = 4, octaveRange = 1)
        val track = NoteTrack(
            listOf(
                note(0.0, 2.0, 48, true), // chord tone: skipped while there is melody
                note(0.0, 0.5, lanes[0]),
                note(0.5, 0.5, lanes[2]),
                note(0.52, 0.1, lanes[2]), // re-strike on top of the same lane: dropped
                note(1.0, 0.25, lanes[4] + 24), // two octaves up: folded into range
            ),
        )
        val song = track.learnSong("@maya's part", MusicKey.C, major, 120.0, lanes)!!
        assertEquals("@maya's part", song.name)
        assertEquals(120.0, song.bpm, 0.0)
        assertEquals(MusicKey.C, song.suggestedKey)
        assertEquals(major, song.suggestedScale)
        assertEquals(listOf(0, 2, 4), song.degreeNotes.map { it.degree })
        assertEquals(listOf(0.0, 1.0, 2.0), song.degreeNotes.map { it.startBeat })
        assertEquals(listOf(1.0, 1.0, 0.5), song.degreeNotes.map { it.durationBeats })
        assertEquals(listOf(lanes[0], lanes[2], lanes[4]), song.resolve(lanes).map { it.midi })
    }

    @Test fun anImportedSongLooksLikeIos() {
        val lanes = scaleNotes(MusicKey.D, ScaleSelection.PENTATONIC, baseOctave = 3, octaveRange = 2)
        val track = NoteTrack(listOf(note(0.0, 1.0, lanes[1])))
        val song = track.learnSong("This performance", MusicKey.D, ScaleSelection.PENTATONIC, 96.0, lanes)!!
        assertEquals("🎬", song.emoji) // U+1F3AC
        assertEquals(LearnSongCategory.IMPORTED, song.category)
        assertEquals(MusicKey.D, song.suggestedKey)
        assertEquals(ScaleSelection.PENTATONIC, song.suggestedScale)
        assertTrue(song.id.startsWith(NoteTrack.IMPORTED_SONG_ID_PREFIX))
        // Every lesson is its own song, as iOS gives each a fresh UUID.
        assertNotEquals(song.id, track.learnSong("This performance", MusicKey.D, ScaleSelection.PENTATONIC, 96.0, lanes)!!.id)
    }

    @Test fun fallsBackToChordRootsWhenATakeHasNoMelody() {
        val lanes = scaleNotes(MusicKey.C, major, baseOctave = 4, octaveRange = 2)
        val track = NoteTrack(
            listOf(
                note(0.0, 1.0, 64, true), note(0.01, 1.0, 60, true), note(0.02, 1.0, 67, true),
                note(1.0, 1.0, 65, true), note(1.0, 1.0, 69, true),
            ),
        )
        val song = track.learnSong("Chords", MusicKey.C, major, 60.0, lanes)!!
        // Each chord is taught by the first tone struck, once.
        assertEquals(listOf(64, 65), song.resolve(lanes).map { it.midi })
        assertNull(NoteTrack(emptyList()).learnSong("Empty", MusicKey.C, major, 60.0, lanes))
        assertNull(track.learnSong("No lanes", MusicKey.C, major, 60.0, emptyList()))
    }

    @Test fun chordTonesWithinThirtyMillisecondsAreOneChord() {
        val lanes = scaleNotes(MusicKey.C, major, baseOctave = 4, octaveRange = 2)
        fun roots(vararg notes: NoteTrack.Note) =
            NoteTrack(notes.toList()).learnSong("Chords", MusicKey.C, major, 60.0, lanes)!!.resolve(lanes).map { it.midi }
        // Struck together: the lowest tone is the root.
        assertEquals(listOf(60), roots(note(0.0, 1.0, 67, true), note(0.0, 1.0, 60, true), note(0.0, 1.0, 64, true)))
        // 29 ms apart is still one chord; a later tone is the next strike.
        assertEquals(listOf(60), roots(note(0.0, 1.0, 60, true), note(0.029, 1.0, 64, true)))
        assertEquals(listOf(60, 64), roots(note(0.0, 1.0, 60, true), note(0.2, 1.0, 64, true)))
        // The window is measured from the kept root, not from the previous tone.
        assertEquals(listOf(60, 67), roots(note(0.0, 1.0, 60, true), note(0.02, 1.0, 64, true), note(0.04, 1.0, 67, true)))
    }

    @Test fun aRestrikeOfTheSameLaneIsDroppedOnlyUnderAnEighthOfABeat() {
        val lanes = scaleNotes(MusicKey.C, major, baseOctave = 4, octaveRange = 1)
        fun starts(bpm: Double, vararg notes: NoteTrack.Note) =
            NoteTrack(notes.toList()).learnSong("x", MusicKey.C, major, bpm, lanes)!!.degreeNotes.map { it.startBeat }
        // 60 BPM: one beat per second, so 0.125 beats is 125 ms.
        assertEquals(listOf(0.0), starts(60.0, note(0.0, 0.1, lanes[0]), note(0.12, 0.1, lanes[0])))
        assertEquals(listOf(0.0, 0.125), starts(60.0, note(0.0, 0.1, lanes[0]), note(0.125, 0.1, lanes[0])))
        // Another lane in between does not reset it: the check is against the lane's own last note.
        assertEquals(
            listOf(0.0, 0.05),
            starts(60.0, note(0.0, 0.1, lanes[0]), note(0.05, 0.1, lanes[3]), note(0.1, 0.1, lanes[0])),
        )
        // Different lanes at the same instant are both taught.
        assertEquals(listOf(0.0, 0.0), starts(60.0, note(0.0, 0.1, lanes[0]), note(0.0, 0.1, lanes[2])))
    }

    @Test fun shortNotesLastAQuarterBeatAndLongOnesKeepTheirLength() {
        val lanes = scaleNotes(MusicKey.C, major, baseOctave = 4, octaveRange = 1)
        val song = NoteTrack(listOf(note(0.0, 0.05, lanes[0]), note(1.0, 3.0, lanes[1])))
            .learnSong("x", MusicKey.C, major, 60.0, lanes)!!
        assertEquals(listOf(0.25, 3.0), song.degreeNotes.map { it.durationBeats })
    }

    @Test fun aTempoOutOfRangeFallsBackToOneHundred() {
        val lanes = scaleNotes(MusicKey.C, major, baseOctave = 4, octaveRange = 1)
        val track = NoteTrack(listOf(note(0.6, 0.6, lanes[0])))
        for (bpm in listOf(19.9, 400.5, 0.0, -120.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val song = track.learnSong("x", MusicKey.C, major, bpm, lanes)!!
            assertEquals(100.0, song.bpm, 0.0)
            assertEquals(1.0, song.degreeNotes[0].startBeat, 1e-9)
        }
        assertEquals(20.0, track.learnSong("x", MusicKey.C, major, 20.0, lanes)!!.bpm, 0.0)
        assertEquals(400.0, track.learnSong("x", MusicKey.C, major, 400.0, lanes)!!.bpm, 0.0)
    }

    @Test fun pitchesAreFoldedByOctavesThenSnappedToTheNearestLane() {
        // One octave of C major from C4: lanes 60…71, so pitches fold into 54…77.
        val lanes = scaleNotes(MusicKey.C, major, baseOctave = 4, octaveRange = 1)
        assertEquals(listOf(60, 62, 64, 65, 67, 69, 71), lanes)
        fun degrees(vararg midi: Int) = NoteTrack(midi.mapIndexed { i, m -> note(i.toDouble(), 0.5, m) })
            .learnSong("x", MusicKey.C, major, 60.0, lanes)!!.degreeNotes.map { it.degree }
        assertEquals(listOf(0, 0), degrees(36, 60)) // C2 folds up to C4
        assertEquals(listOf(6), degrees(84)) // C6 folds down to C5, nearest the top lane (B4)
        assertEquals(listOf(0), degrees(61)) // C#4: a tie goes to the lower lane
        assertEquals(listOf(6, 0), degrees(71, 47)) // B4 is the top lane; B2 folds to B3, nearest C4
        assertEquals(listOf(2, 3, 4), degrees(64, 65, 67)) // in range: its own lane
    }

    @Test fun anInvalidTrackTeachesNothing() {
        val lanes = scaleNotes(MusicKey.C, major, baseOctave = 4, octaveRange = 1)
        assertNull(NoteTrack(2, listOf(note(0.0, 1.0, 60))).learnSong("x", MusicKey.C, major, 100.0, lanes))
        assertNull(NoteTrack(listOf(note(0.0, 0.0, 60))).learnSong("x", MusicKey.C, major, 100.0, lanes))
    }
}
