package com.handstrudel.engine.notes

import com.handstrudel.models.NoteCaptureRole
import com.handstrudel.models.NoteTrack
import kotlin.math.max
import kotlin.math.min

/**
 * Port of iOS `PerformanceNoteCapture` (`Models/NoteTrack.swift`, 1.0.2 #104): collects the
 * notes played while a video take is recording.
 *
 * The synth ([com.handstrudel.engine.strudel.StrudelBridge]) and the sampler
 * ([com.handstrudel.engine.audio.SoundFontEngine]) report every note they sound; this keeps
 * only what happens between [start] and [stop]. Sustained voices are matched by voice name.
 * Thread-safe: every method takes the same lock.
 *
 * @param clock seconds on a monotonic clock (iOS `CACurrentMediaTime`).
 */
class PerformanceNoteCapture(private val clock: () -> Double = { System.nanoTime() / 1e9 }) {
    private data class OpenNote(val midi: Int, val start: Double, val chord: Boolean)

    private val lock = Any()
    private var origin: Double? = null
    private val open = LinkedHashMap<String, OpenNote>()
    private val notes = ArrayList<NoteTrack.Note>()

    val isCapturing: Boolean get() = synchronized(lock) { origin != null }

    fun start() {
        synchronized(lock) {
            origin = clock()
            open.clear()
            notes.clear()
        }
    }

    /** Ends the take and returns its notes, timed from [start]. Empty when no take was running. */
    fun stop(): List<NoteTrack.Note> {
        synchronized(lock) {
            val origin = origin ?: return emptyList()
            val now = clock() - origin
            for (voice in open.keys.toList()) close(voice, now)
            this.origin = null
            val result = notes.sortedWith(NoteTrack.NOTE_ORDER)
            notes.clear()
            return result
        }
    }

    fun noteOn(voice: String, midi: Int, role: NoteCaptureRole) {
        if (role == NoteCaptureRole.IGNORED || isRemote(voice)) return
        synchronized(lock) {
            val now = elapsed() ?: return
            close(voice, now)
            open[voice] = OpenNote(midi, now, role == NoteCaptureRole.CHORD)
        }
    }

    fun slide(voice: String, midi: Int) {
        synchronized(lock) {
            val now = elapsed() ?: return
            val current = open[voice] ?: return
            if (current.midi == midi) return
            close(voice, now)
            open[voice] = OpenNote(midi, now, current.chord)
        }
    }

    fun noteOff(voice: String) {
        synchronized(lock) {
            val now = elapsed() ?: return
            close(voice, now)
        }
    }

    fun oneShot(midi: Int, duration: Double, role: NoteCaptureRole) {
        if (role == NoteCaptureRole.IGNORED) return
        synchronized(lock) {
            val now = elapsed() ?: return
            if (notes.size >= NoteTrack.MAX_NOTES * 2) return
            val length = if (duration.isFinite()) min(60.0, max(0.05, duration)) else 0.3
            notes += NoteTrack.Note(t = now, d = length, m = midi, c = if (role == NoteCaptureRole.CHORD) true else null)
        }
    }

    private fun elapsed(): Double? = origin?.let { clock() - it }

    private fun close(voice: String, now: Double) {
        val note = open.remove(voice) ?: return
        if (notes.size >= NoteTrack.MAX_NOTES * 2) return
        notes += NoteTrack.Note(t = note.start, d = max(0.05, now - note.start), m = note.midi, c = if (note.chord) true else null)
    }

    companion object {
        /** iOS `role(forVoice:)`: voices that belong to a pad chord rather than a melody hand. */
        fun role(voice: String): NoteCaptureRole = if (voice.startsWith("pad")) NoteCaptureRole.CHORD else NoteCaptureRole.MELODY

        /**
         * iOS `isRemote`: voices the player isn't performing. `jam-` is iOS SharePlay (Android has
         * none; kept so the rule reads the same); `studio-preview` is the instrument preview voice.
         */
        private fun isRemote(voice: String): Boolean = voice.startsWith("jam-") || voice == "studio-preview"
    }
}
