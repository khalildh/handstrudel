package com.handstrudel.engine

import com.handstrudel.engine.notes.PerformanceNoteCapture
import com.handstrudel.models.NoteCaptureRole
import com.handstrudel.models.NoteTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The notes collected while a take records (iOS 1.0.2 #104, `NoteTrackTests` capture cases). */
class PerformanceNoteCaptureTest {
    private var now = 100.0
    private val notes = PerformanceNoteCapture { now }

    private fun note(t: Double, d: Double, m: Int, c: Boolean? = null) = NoteTrack.Note(t, d, m, c)

    @Test fun timesHeldNotesFromStartAndIgnoresOtherPlayers() {
        notes.noteOn("right", 60, NoteCaptureRole.MELODY) // before start: ignored
        notes.start()
        assertTrue(notes.isCapturing)
        now += 0.5
        notes.noteOn("right", 62, NoteCaptureRole.MELODY)
        notes.noteOn("jam-peer-1-0", 40, NoteCaptureRole.MELODY)
        notes.oneShot(50, 0.2, NoteCaptureRole.IGNORED)
        now += 0.25
        notes.noteOff("right")
        now += 0.25
        notes.oneShot(64, 0.3, NoteCaptureRole.MELODY)

        assertEquals(listOf(note(0.5, 0.25, 62), note(1.0, 0.3, 64)), notes.stop())
        assertFalse(notes.isCapturing)
        // A stopped capture has nothing left to return.
        assertEquals(emptyList<NoteTrack.Note>(), notes.stop())
    }

    @Test fun splitsSlidesAndClosesNotesStillHeldAtStop() {
        notes.start()
        notes.noteOn("pad0", 48, PerformanceNoteCapture.role("pad0"))
        notes.noteOn("left", 67, NoteCaptureRole.MELODY)
        now += 1
        notes.slide("left", 69)
        notes.slide("left", 69) // same pitch: no new note
        now += 0.5
        notes.noteOn("left", 71, NoteCaptureRole.MELODY) // re-strike closes the previous note
        now += 0.5

        assertEquals(
            listOf(note(0.0, 2.0, 48, true), note(0.0, 1.0, 67), note(1.0, 0.5, 69), note(1.5, 0.5, 71)),
            notes.stop(),
        )
    }

    @Test fun padVoicesAreChordsAndEveryOtherVoiceIsMelody() {
        for (voice in listOf("pad0", "pad3", "pad", "pad-touch-2")) {
            assertEquals(voice, NoteCaptureRole.CHORD, PerformanceNoteCapture.role(voice))
        }
        for (voice in listOf("left", "right", "melody", "touch-3", "wheel-chord-1", "Pad0", "")) {
            assertEquals(voice, NoteCaptureRole.MELODY, PerformanceNoteCapture.role(voice))
        }
    }

    @Test fun aSlideKeepsTheVoicesChordRole() {
        notes.start()
        notes.noteOn("pad1", 48, NoteCaptureRole.CHORD)
        now += 1
        notes.slide("pad1", 50)
        now += 1
        assertEquals(listOf(note(0.0, 1.0, 48, true), note(1.0, 1.0, 50, true)), notes.stop())
    }

    @Test fun aSlideOrNoteOffWithoutAnOpenNoteDoesNothing() {
        notes.start()
        notes.slide("left", 60)
        notes.noteOff("left")
        now += 1
        assertEquals(emptyList<NoteTrack.Note>(), notes.stop())
    }

    @Test fun ignoredAndPreviewVoicesAreNotCaptured() {
        notes.start()
        notes.noteOn("left", 60, NoteCaptureRole.IGNORED)
        notes.noteOn("studio-preview", 61, NoteCaptureRole.MELODY)
        notes.noteOn("jam-abc", 62, NoteCaptureRole.CHORD)
        notes.oneShot(63, 1.0, NoteCaptureRole.IGNORED)
        now += 1
        notes.noteOff("left")
        notes.noteOff("studio-preview")
        assertEquals(emptyList<NoteTrack.Note>(), notes.stop())
    }

    @Test fun heldNotesLastAtLeastFiftyMilliseconds() {
        notes.start()
        notes.noteOn("left", 60, NoteCaptureRole.MELODY)
        now += 0.015625
        notes.noteOff("left")
        notes.noteOn("right", 62, NoteCaptureRole.MELODY) // struck and released at the same instant
        notes.noteOff("right")
        assertEquals(listOf(note(0.0, 0.05, 60), note(0.015625, 0.05, 62)), notes.stop())
    }

    @Test fun oneShotDurationsAreClamped() {
        notes.start()
        notes.oneShot(60, 0.001, NoteCaptureRole.MELODY)
        notes.oneShot(61, 120.0, NoteCaptureRole.MELODY)
        notes.oneShot(62, Double.NaN, NoteCaptureRole.MELODY)
        notes.oneShot(63, Double.POSITIVE_INFINITY, NoteCaptureRole.CHORD)
        notes.oneShot(64, -1.0, NoteCaptureRole.MELODY)
        assertEquals(
            listOf(note(0.0, 0.05, 60), note(0.0, 60.0, 61), note(0.0, 0.3, 62), note(0.0, 0.3, 63, true), note(0.0, 0.05, 64)),
            notes.stop(),
        )
    }

    @Test fun rawNotesAreCappedAtTwiceThePostLimit() {
        notes.start()
        repeat(NoteTrack.MAX_NOTES * 2 + 50) {
            notes.oneShot(60, 0.1, NoteCaptureRole.MELODY)
            now += 0.015625
        }
        // A held note that closes after the cap is dropped too.
        notes.noteOn("left", 72, NoteCaptureRole.MELODY)
        now += 1
        val captured = notes.stop()
        assertEquals(1200, captured.size)
        assertTrue(captured.none { it.m == 72 })
    }

    @Test fun stopSortsByStartThenPitch() {
        notes.start()
        notes.noteOn("b", 67, NoteCaptureRole.MELODY)
        notes.noteOn("a", 60, NoteCaptureRole.MELODY)
        now += 1
        notes.oneShot(50, 0.2, NoteCaptureRole.MELODY)
        now += 1
        // Held notes are recorded when they close, yet come back in playing order.
        assertEquals(listOf(60, 67, 50), notes.stop().map { it.m })
    }

    @Test fun aNewTakeStartsEmptyAndFromZero() {
        notes.start()
        notes.noteOn("left", 60, NoteCaptureRole.MELODY)
        now += 5
        notes.start() // a new take while a note was held: the old note is forgotten
        now += 1
        notes.oneShot(64, 0.3, NoteCaptureRole.MELODY)
        assertEquals(listOf(note(1.0, 0.3, 64)), notes.stop())
    }
}
