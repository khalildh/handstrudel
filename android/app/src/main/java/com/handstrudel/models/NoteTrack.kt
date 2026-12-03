package com.handstrudel.models

import com.handstrudel.common.SwiftDoubleSerializer
import kotlinx.serialization.Serializable
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Port of iOS `NoteTrack` (`Models/NoteTrack.swift`, 1.0.2 #104): the notes behind a posted
 * performance, timed to the posted clip.
 *
 * Stored with the post (`videos.note_track`) so viewers can open the same part in Learn mode.
 * **Wire format shared with iOS and the server** (`_shared/note-track.ts`): an object
 * `{ "v": 1, "notes": [{ "t", "d", "m", "c"? }] }`. Keys are short because every post carries
 * one. `v` has no default on purpose: it is always written, and a payload without it does not
 * decode (as with Swift's synthesized `Codable`).
 */
@Serializable
data class NoteTrack(val v: Int, val notes: List<Note>) {
    constructor(notes: List<Note>) : this(CURRENT_VERSION, notes)

    @Serializable
    data class Note(
        /** Start, in seconds. */
        @Serializable(with = SwiftDoubleSerializer::class) val t: Double,
        /** Duration, in seconds. */
        @Serializable(with = SwiftDoubleSerializer::class) val d: Double,
        /** MIDI pitch. */
        val m: Int,
        /** True for chord tones; omitted for melody notes. */
        val c: Boolean? = null,
    ) {
        val isChordTone: Boolean get() = c == true
    }

    /** iOS `isValid`: the same limits the server checks. */
    val isValid: Boolean
        get() = v == CURRENT_VERSION && notes.isNotEmpty() && notes.size <= MAX_NOTES && notes.all {
            it.t.isFinite() && it.t >= 0 && it.t <= 60 && it.d.isFinite() && it.d > 0 && it.d <= 60 && it.m in 0..127
        }

    /**
     * iOS `learnSong(title:key:scale:bpm:scaleNotes:)`: builds a Learn-mode song on the given
     * scale lanes. Melody notes are taught when the take has any; otherwise each chord is taught
     * by its lowest tone.
     */
    fun learnSong(title: String, key: MusicKey, scale: ScaleSelection, bpm: Double, scaleNotes: List<Int>): LearnSong? {
        if (!isValid || scaleNotes.isEmpty()) return null
        val tempo = if (bpm in 20.0..400.0) bpm else 100.0
        val beatsPerSecond = tempo / 60
        val melody = notes.filter { !it.isChordTone }
        val taught = if (melody.isEmpty()) chordRoots(notes) else melody
        val degreeNotes = mutableListOf<LearnDegreeNote>()
        for (note in taught.sortedBy { it.t }) {
            val lane = lane(note.m, scaleNotes)
            val start = note.t * beatsPerSecond
            // Drop a re-strike of the same lane that lands on top of the previous one.
            val last = degreeNotes.lastOrNull { it.degree == lane }
            if (last != null && start - last.startBeat < 0.125) continue
            degreeNotes += LearnDegreeNote(lane, start, max(0.25, note.d * beatsPerSecond))
        }
        if (degreeNotes.isEmpty()) return null
        return LearnSong(
            // iOS gives every song a fresh UUID; Android songs carry a string id.
            id = "$IMPORTED_SONG_ID_PREFIX${UUID.randomUUID()}",
            name = title, emoji = "🎬", bpm = tempo, degreeNotes = degreeNotes,
            category = LearnSongCategory.IMPORTED, suggestedScale = scale, suggestedKey = key,
        )
    }

    companion object {
        const val CURRENT_VERSION = 1
        /** A 60-second take of fast two-hand playing stays well under this. */
        const val MAX_NOTES = 600
        /** Prefix of [LearnSong.id] for songs built from a post's note track. */
        const val IMPORTED_SONG_ID_PREFIX = "imported_"

        /**
         * iOS `posted(from:trimStart:trimEnd:outputScale:)`: converts notes captured during a take
         * (seconds since recording started) into the posted clip's timeline: keep what overlaps
         * the trim, then apply half-speed scaling. Null when nothing valid is left.
         */
        fun posted(captured: List<Note>, trimStart: Double?, trimEnd: Double?, outputScale: Double): NoteTrack? {
            val start = max(0.0, trimStart ?: 0.0)
            val end = trimEnd ?: Double.POSITIVE_INFINITY
            // `!(end > start)` rather than `end <= start` so a NaN trim is refused, as in Swift's guard.
            if (!outputScale.isFinite() || outputScale <= 0 || !(end > start)) return null
            val notes = captured
                .filter { it.t.isFinite() && it.d.isFinite() && it.t < end && it.t + it.d > start }
                .map { note ->
                    val from = max(note.t, start)
                    val to = min(note.t + note.d, end)
                    Note(
                        t = rounded((from - start) * outputScale),
                        d = max(0.01, rounded((to - from) * outputScale)),
                        m = note.m, c = note.c,
                    )
                }
                .sortedWith(NOTE_ORDER)
            val track = NoteTrack(notes.take(MAX_NOTES))
            return if (track.isValid) track else null
        }

        /** iOS `lane(for:in:)`: the scale lane nearest a pitch, after folding it by octaves into the lane range. */
        fun lane(midi: Int, scaleNotes: List<Int>): Int {
            val low = scaleNotes.minOrNull() ?: return 0
            val high = scaleNotes.maxOrNull() ?: return 0
            var pitch = midi
            while (pitch < low - 6) pitch += 12
            while (pitch > high + 6) pitch -= 12
            // Ties go to the lower lane (the first minimum), like Swift's `min(by:)`.
            var best = 0
            for (i in scaleNotes.indices) {
                if (abs(scaleNotes[i] - pitch) < abs(scaleNotes[best] - pitch)) best = i
            }
            return best
        }

        /** Sort order shared with the capture: by start, then pitch (Swift tuple comparison). */
        val NOTE_ORDER: Comparator<Note> = compareBy<Note> { it.t }.thenBy { it.m }

        /** iOS `chordRoots`: one note per chord strike; tones starting within 30 ms are one chord. */
        private fun chordRoots(notes: List<Note>): List<Note> {
            val roots = mutableListOf<Note>()
            for (note in notes.sortedWith(NOTE_ORDER)) {
                val last = roots.lastOrNull()
                if (last != null && note.t - last.t < 0.03) continue
                roots += note
            }
            return roots
        }

        /** iOS `rounded`: to the millisecond, halves away from zero (Swift `rounded()`). */
        private fun rounded(seconds: Double): Double {
            val scaled = seconds * 1000
            val magnitude = abs(scaled)
            val whole = floor(magnitude)
            val nearest = if (magnitude - whole >= 0.5) whole + 1 else whole
            return (if (scaled < 0) -nearest else nearest) / 1000
        }
    }
}

/** iOS `NoteCaptureRole`: how a played note should be remembered for "Learn to play". */
enum class NoteCaptureRole {
    /** A melody note the player chose: taught first. */
    MELODY,
    /** A chord pad, accent or auto-strum tone: taught only when a take has no melody. */
    CHORD,
    /** Accompaniment the player didn't perform (previews, saved-loop playback). */
    IGNORED,
}
