package com.handstrudel.engine

import com.handstrudel.engine.notes.PerformanceNoteCapture
import com.handstrudel.models.ChordVoicing
import com.handstrudel.models.MusicKey
import com.handstrudel.models.NoteCaptureRole
import com.handstrudel.models.NoteTrack
import com.handstrudel.models.Scale
import com.handstrudel.models.scaleNotesOneOctave
import com.handstrudel.models.wheelMelodyLanes
import com.handstrudel.ui.studio.common.WheelGeometry
import com.handstrudel.ui.studio.common.WheelGeometry.Zone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * What a finger on a chord+melody wheel plays ([WheelTouch], the decisions of iOS
 * `ContentView.splitTouchEnter`). The engine's touch handlers call these same functions.
 *
 * #106: in Scale mode a note touch in the outer band plays the lane's note an octave up or
 * down; every other layout plays the lane's own note. #108: touched chords use the voiced chord.
 */
class WheelTouchTest {
    private val major = Scale.MAJOR.intervals

    /** C major from C4, the Scale wheel's seven lanes. */
    private val scaleLanes = scaleNotesOneOctave(MusicKey.C, major)

    // ---- #106: the note a melody touch plays ----

    @Test fun scaleModePlaysTheLaneInItsOctaveBand() {
        assertEquals(listOf(60, 62, 64, 65, 67, 69, 71), scaleLanes)
        for ((lane, note) in scaleLanes.withIndex()) {
            assertEquals(WheelTouch.Melody(note, MelodySubzone(lane, 0)), WheelTouch.melody(scaleLanes, lane, 0, scaleMode = true))
            assertEquals(WheelTouch.Melody(note + 12, MelodySubzone(lane, 1)), WheelTouch.melody(scaleLanes, lane, 1, scaleMode = true))
            assertEquals(WheelTouch.Melody(note - 12, MelodySubzone(lane, -1)), WheelTouch.melody(scaleLanes, lane, -1, scaleMode = true))
        }
    }

    @Test fun otherLayoutsPlayTheLanesOwnNoteWhateverTheOctave() {
        // Split, Radial and Zones: the voiced chord across three octaves, and no band.
        val lanes = wheelMelodyLanes(MusicKey.C, major, 0, ChordVoicing.TRIAD)
        assertEquals(listOf(48, 52, 55, 60, 64, 67, 72, 76, 79), lanes)
        for (octave in listOf(-1, 0, 1)) {
            assertEquals(WheelTouch.Melody(64, MelodySubzone(4, 0)), WheelTouch.melody(lanes, 4, octave, scaleMode = false))
        }
        // The lit zone is the base band too, so the overlay never lights a band it does not draw.
        assertEquals(0, WheelTouch.melody(lanes, 4, 1, scaleMode = false)?.zone?.octave)
    }

    @Test fun aLaneOutsideTheWheelPlaysTheNearestLane() {
        assertEquals(60, WheelTouch.melody(scaleLanes, -3, 0, scaleMode = true)?.midi)
        assertEquals(71, WheelTouch.melody(scaleLanes, 7, 0, scaleMode = true)?.midi)
        assertEquals(83, WheelTouch.melody(scaleLanes, 99, 1, scaleMode = true)?.midi)
        // The zone keeps the lane the overlay reported (iOS lights what the touch view tracks).
        assertEquals(MelodySubzone(99, 1), WheelTouch.melody(scaleLanes, 99, 1, scaleMode = true)?.zone)
    }

    @Test fun withoutLanesNothingPlays() {
        assertNull(WheelTouch.melody(emptyList(), 0, 0, scaleMode = true))
        assertNull(WheelTouch.melody(emptyList(), 0, 0, scaleMode = false))
    }

    @Test fun theBandIsNeverMoreThanOneOctave() {
        // The overlay only reports −1, 0 and +1; anything else is held to the wheel's two bands.
        assertEquals(WheelTouch.Melody(72, MelodySubzone(0, 1)), WheelTouch.melody(scaleLanes, 0, 5, scaleMode = true))
        assertEquals(WheelTouch.Melody(48, MelodySubzone(0, -1)), WheelTouch.melody(scaleLanes, 0, -5, scaleMode = true))
    }

    /** A finger on the 390×844 Scale wheel of iOS `WheelTouchOctaveTests`, through to the pitch. */
    @Test fun aFingerInTheOuterBandOfTheScaleWheelPlaysAnOctaveAway() {
        val wedge = 180.0 / 7
        fun played(degrees: Double, radius: Double, scaleMode: Boolean): Int? {
            val a = Math.toRadians(degrees)
            val x = (195.0 + sin(a) * 195 * radius).toFloat()
            val y = (422.0 - cos(a) * 195 * radius).toFloat()
            // The overlay asks for the band only in Scale mode (`melodyOctaveBand = scaleMode`).
            val zone = WheelGeometry.splitZoneForPoint(x, y, 390f, 844f, 7, 7, false, melodyOctaveBand = scaleMode) as Zone.Melody
            return WheelTouch.melody(scaleLanes, zone.lane, zone.octave, scaleMode)?.midi
        }
        // Wedge 2 from the top is lane 4: G4.
        assertEquals(67, played(2.5 * wedge, 0.6, scaleMode = true))
        assertEquals(79, played(2.25 * wedge, 0.9, scaleMode = true))
        assertEquals(55, played(2.75 * wedge, 0.9, scaleMode = true))
        // The same finger on a wheel without a note band plays the base note.
        assertEquals(67, played(2.25 * wedge, 0.9, scaleMode = false))
        assertEquals(67, played(2.75 * wedge, 0.9, scaleMode = false))
    }

    // ---- The chord a melody touch snaps to (iOS `splitMelodySnapDegree`) ----

    @Test fun melodyTouchesSnapToTheTouchedChordThenTheCameraChordThenTheFirstZone() {
        var asked = 0
        val zones = { asked++; listOf(3, 4, 0) }
        assertEquals(5, WheelTouch.snapDegree(touchedChord = 5, currentDegree = 2, zoneDegrees = zones))
        assertEquals(2, WheelTouch.snapDegree(touchedChord = null, currentDegree = 2, zoneDegrees = zones))
        // The zones (a call into the Rust core) are only read when nothing is held.
        assertEquals(0, asked)
        assertEquals(3, WheelTouch.snapDegree(touchedChord = null, currentDegree = null, zoneDegrees = zones))
        assertEquals(1, asked)
        assertEquals(0, WheelTouch.snapDegree(null, null) { emptyList() })
        // Degree 0 is a chord like any other, not "nothing held".
        assertEquals(0, WheelTouch.snapDegree(touchedChord = 0, currentDegree = 4, zoneDegrees = zones))
    }

    // ---- #108: a touched chord ----

    @Test fun aTouchedChordIsTheVoicedChordInItsOctaveBand() {
        val triad = ChordVoicing.TRIAD.notes(MusicKey.C, major, 4) // G B D
        val seventh = ChordVoicing.SEVENTH.notes(MusicKey.C, major, 4) // G B D F
        assertEquals(listOf(55, 59, 62), WheelTouch.chordTones(triad, 0))
        assertEquals(listOf(55, 59, 62, 65), WheelTouch.chordTones(seventh, 0))
        assertEquals(listOf(67, 71, 74, 77), WheelTouch.chordTones(seventh, 1))
        assertEquals(listOf(43, 47, 50), WheelTouch.chordTones(triad, -1))
        assertTrue(WheelTouch.chordTones(emptyList(), 1).isEmpty())
    }

    // ---- #104: how a take remembers touched notes ----

    @Test fun touchVoicesAreNamedAsOnIos() {
        assertEquals("touch-3-c0", WheelTouch.chordVoice("touch-3", 0))
        assertEquals("touch-3-c3", WheelTouch.chordVoice("touch-3", 3))
        assertEquals("touch-3-m", WheelTouch.melodyVoice("touch-3"))
    }

    /**
     * iOS `PerformanceNoteCapture.role(forVoice:)` gives the chord role to `pad` voices only, so
     * a chord played with a finger is remembered as melody notes, tone by tone.
     */
    @Test fun aTakeRemembersTouchedChordsAndNotesAsMelody() {
        // Touch ids: fingers, the wheels' accessibility previews, the Grid's two touch voices.
        for (touchId in listOf("touch-0", "touch-12", "splittouch-a11y-4")) {
            assertEquals(NoteCaptureRole.MELODY, PerformanceNoteCapture.role(WheelTouch.melodyVoice(touchId)))
            for (i in 0 until 4) assertEquals(NoteCaptureRole.MELODY, PerformanceNoteCapture.role(WheelTouch.chordVoice(touchId, i)))
        }
        // The hand-tracked pad is the chord.
        for (i in 0 until 4) assertEquals(NoteCaptureRole.CHORD, PerformanceNoteCapture.role("pad$i"))

        var now = 0.0
        val capture = PerformanceNoteCapture { now }
        capture.start()
        val tones = WheelTouch.chordTones(ChordVoicing.SEVENTH.notes(MusicKey.C, major, 0), 0)
        tones.forEachIndexed { i, midi ->
            val voice = WheelTouch.chordVoice("touch-1", i)
            capture.noteOn(voice, midi, PerformanceNoteCapture.role(voice))
        }
        now = 1.0
        val note = WheelTouch.melody(scaleLanes, 4, 1, scaleMode = true)!!
        val melodyVoice = WheelTouch.melodyVoice("touch-2")
        capture.noteOn(melodyVoice, note.midi, PerformanceNoteCapture.role(melodyVoice))
        now = 2.0
        assertEquals(
            listOf(
                NoteTrack.Note(0.0, 2.0, 48), NoteTrack.Note(0.0, 2.0, 52), NoteTrack.Note(0.0, 2.0, 55),
                NoteTrack.Note(0.0, 2.0, 59), NoteTrack.Note(1.0, 1.0, 79),
            ),
            capture.stop(),
        )
    }
}
