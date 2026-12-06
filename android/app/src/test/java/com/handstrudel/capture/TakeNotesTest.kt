package com.handstrudel.capture

import com.handstrudel.capture.drafts.RecordingDraft
import com.handstrudel.capture.drafts.RecordingDrafts
import com.handstrudel.capture.upload.PostSharingOptions
import com.handstrudel.engine.StudioEngine
import com.handstrudel.engine.notes.PerformanceNoteCapture
import com.handstrudel.models.MusicKey
import com.handstrudel.models.NoteCaptureRole
import com.handstrudel.models.NoteTrack
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.SoundSetup
import com.handstrudel.models.SoundSetupMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy
import java.util.UUID

/**
 * The notes of a take, from the recorder starting to the draft ([TakeNotes], 1.0.2 #104; iOS
 * `ContentView` recording start, `stopRecording` and `finishRecordingUI`). The capture
 * controller runs these same three steps; here they run against a real capture on a test clock.
 * Owner: stage.
 */
class TakeNotesTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 100.0
    private val capture = PerformanceNoteCapture { now }

    /** A studio engine that only has its note capture; the synths report to it as in the app. */
    private val engine: StudioEngine = Proxy.newProxyInstance(
        StudioEngine::class.java.classLoader, arrayOf(StudioEngine::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getNoteCapture" -> capture
            else -> error("unexpected engine call ${method.name}")
        }
    } as StudioEngine

    private val takeNotes = TakeNotes(engine)
    private fun note(t: Double, d: Double, m: Int, c: Boolean? = null) = NoteTrack.Note(t, d, m, c)
    private fun draft() = RecordingDraft(id = UUID.randomUUID(), createdAt = 0, instrument = "Piano", mode = "scale")

    private val setup = SoundSetup(
        instrument = "grand_piano", waveform = "sawtooth", key = MusicKey.C, scale = ScaleSelection.PENTATONIC,
        progression = "free", mode = SoundSetupMode.SCALE_CHORD_MELODY, bpm = 120.0, useSoundFont = true,
        autoStrum = false, padVolume = 0.6, gridOctave = 3, gridRange = 2,
    )

    /** A melody note held from 0.5 s to 1 s and a chord accent at 1.25 s, as the synths report them. */
    private fun play() {
        now += 0.5
        capture.noteOn("right", 60, NoteCaptureRole.MELODY)
        now += 0.5
        capture.noteOff("right")
        now += 0.25
        capture.oneShot(48, 0.5, NoteCaptureRole.CHORD)
    }

    private val played = listOf(note(0.5, 0.5, 60), note(1.25, 0.5, 48, true))

    @Test fun aStoppedTakesDraftCarriesTheNotesPlayedWhileItRecorded() {
        val begun = draft()
        takeNotes.begin()
        assertTrue(capture.isCapturing)
        play()

        val stopped = takeNotes.harvest(begun)
        // Timed from the moment the recorder started, whatever the clock read then.
        assertEquals(played, stopped.capturedNotes)
        // Everything else about the take is untouched.
        assertEquals(begun, stopped.copy(capturedNotes = null))
        assertFalse(capture.isCapturing)

        // iOS `finishRecordingUI` runs after every take; by then there is nothing left to drop.
        takeNotes.drop()
        assertEquals(played, stopped.capturedNotes)
        assertFalse(capture.isCapturing)
    }

    @Test fun aNoteStillHeldWhenTheTakeStopsEndsWithIt() {
        takeNotes.begin()
        now += 1.0
        capture.noteOn("left", 72, NoteCaptureRole.MELODY)
        now += 2.0
        assertEquals(listOf(note(1.0, 2.0, 72)), takeNotes.harvest(draft()).capturedNotes)
    }

    @Test fun aTakeNobodyPlayedInCarriesNoNotes() {
        takeNotes.begin()
        now += 3.0
        val stopped = takeNotes.harvest(draft())
        // iOS `notes.isEmpty ? nil : notes`: no `capturedNotes` in the draft, no `note_track` on the post.
        assertNull(stopped.capturedNotes)
        assertNull(stopped.postedNoteTrack)
    }

    @Test fun aRecorderThatFailedToStartLeavesTheCaptureIdle() {
        // The capture only starts once the recorder runs, so a failed start never began one;
        // the controller still runs `finishRecordingUI`.
        takeNotes.drop()
        assertFalse(capture.isCapturing)
        // Notes played afterwards belong to no take.
        play()
        assertNull(takeNotes.harvest(draft()).capturedNotes)
        assertFalse(capture.isCapturing)
    }

    @Test fun aTakeThatIsDroppedLosesItsNotesAndTheNextOneStartsClean() {
        takeNotes.begin()
        play()
        takeNotes.drop()
        assertFalse(capture.isCapturing)
        assertNull(takeNotes.harvest(draft()).capturedNotes)

        // The retake is timed from its own start and has none of the first take's notes.
        now += 30.0
        takeNotes.begin()
        now += 0.25
        capture.oneShot(67, 0.3, NoteCaptureRole.MELODY)
        assertEquals(listOf(note(0.25, 0.3, 67)), takeNotes.harvest(draft()).capturedNotes)
    }

    @Test fun notesPlayedBeforeTheRecorderStartedAreNotInTheTake() {
        // Count-in and the wait for the recorder: the player is already playing.
        capture.noteOn("right", 60, NoteCaptureRole.MELODY)
        now += 1.0
        capture.noteOff("right")
        capture.oneShot(64, 0.3, NoteCaptureRole.MELODY)
        takeNotes.begin()
        now += 1.0
        capture.oneShot(67, 0.3, NoteCaptureRole.MELODY)
        assertEquals(listOf(note(1.0, 0.3, 67)), takeNotes.harvest(draft()).capturedNotes)
    }

    /** The controller's order: begin the draft, start the recorder, harvest, complete; then the post. */
    @Test fun aRecordedTakeKeepsWhatWasPlayedThroughToThePost() {
        val folder = tmp.newFolder()
        val store = RecordingDrafts(folder)
        val begun = store.begin("Piano", "scale", setup, halfSpeed = true)
        store.videoFile(begun.id).writeBytes(byteArrayOf(1))
        takeNotes.begin()
        play()
        val stopped = takeNotes.harvest(begun)
        store.complete(stopped)
        takeNotes.drop()

        // On disk with the take, and back after a relaunch.
        val reloaded = RecordingDrafts(folder).apply { reload() }.draft(begun.id)!!
        assertEquals(played, reloaded.capturedNotes)
        // A half-speed take plays back twice as fast, so its notes land at half their times.
        val track = reloaded.postedNoteTrack!!
        assertEquals(listOf(note(0.25, 0.25, 60), note(0.625, 0.25, 48, true)), track.notes)
        // Posted with the playable preset, never without it.
        assertEquals(track, PostSharingOptions().sharedNotes(track, reloaded.soundSetup))
        assertNull(PostSharingOptions(sharePlayablePreset = false).sharedNotes(track, reloaded.soundSetup))
    }
}
