package com.handstrudel.capture

import com.handstrudel.capture.drafts.RecordingDraft
import com.handstrudel.engine.StudioEngine

/**
 * The notes of the take being recorded (1.0.2, #104): what iOS `ContentView` does with
 * `engine.noteCapture` when a recording starts, stops and is abandoned.
 *
 * [CaptureControllerImpl] cannot run in a JVM test (screen capture, media codecs), so the
 * three steps live here, where `AT/capture/TakeNotesTest` runs them against a real
 * [com.handstrudel.engine.notes.PerformanceNoteCapture].
 */
internal class TakeNotes(private val engine: StudioEngine) {

    /** The recorder is running (iOS `isRecording = true; engine.noteCapture.start()`): notes are timed from now. */
    fun begin() = engine.noteCapture.start()

    /**
     * The take stops (iOS `stopRecording`): [draft] with the notes played since [begin], in
     * seconds from it. A take nobody played a note in carries none (iOS
     * `notes.isEmpty ? nil : notes`), so its draft has no `capturedNotes` and its post no
     * `note_track`.
     */
    fun harvest(draft: RecordingDraft): RecordingDraft =
        draft.copy(capturedNotes = engine.noteCapture.stop().ifEmpty { null })

    /**
     * iOS `finishRecordingUI` (`_ = engine.noteCapture.stop()`): a take that ends any other way,
     * such as a recorder that failed to start, drops its notes and leaves the capture idle.
     * Harmless after [harvest].
     */
    fun drop() {
        engine.noteCapture.stop()
    }
}
