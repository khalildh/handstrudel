package com.handstrudel.engine

/**
 * What a finger on a chord+melody wheel plays: the decisions of iOS `ContentView.splitTouchEnter`
 * as pure functions. [HandStrudelEngine] cannot run in a JVM test (WebView, native sampler,
 * Rust core), so its touch handlers keep only the state and the synth calls and ask this for
 * the notes; `AT/engine/WheelTouchTest` runs the same code.
 */
internal object WheelTouch {

    /** The note a finger on a melody lane sounds, and the zone the overlay lights for it. */
    data class Melody(val midi: Int, val zone: MelodySubzone)

    /**
     * iOS `splitTouchEnter`, `.melody`: `lanes[lane] + (scaleMode ? octave * 12 : 0)`.
     *
     * Only the Scale wheel has an octave band on the notes side (1.0.2, #106): there [octave]
     * (−1, 0, +1) moves the note an octave, like the chord side and the hand-tracked melody.
     * Every other layout plays the lane's own note whatever [octave] says. A [lane] outside
     * [lanes] plays the nearest one; without lanes there is no note.
     */
    fun melody(lanes: List<Int>, lane: Int, octave: Int, scaleMode: Boolean): Melody? {
        if (lanes.isEmpty()) return null
        val band = if (scaleMode) octave.coerceIn(-1, 1) else 0
        return Melody(lanes[lane.coerceIn(0, lanes.size - 1)] + band * 12, MelodySubzone(lane, band))
    }

    /** iOS `splitTouchEnter`, `.chord`: the voiced chord moved by the touched octave band. */
    fun chordTones(voiced: List<Int>, octave: Int): List<Int> = voiced.map { it + octave * 12 }

    /**
     * iOS `splitMelodySnapDegree`: the chord a melody touch snaps to on the chord-tone wheels.
     * The most recently touched chord if any, else the one the camera last set, else the first
     * zone's, else degree 0.
     */
    inline fun snapDegree(touchedChord: Int?, currentDegree: Int?, zoneDegrees: () -> List<Int>): Int =
        touchedChord ?: currentDegree ?: zoneDegrees().firstOrNull() ?: 0

    /**
     * The voice of a touched chord's [index]th tone (iOS `"\(parentVoice)-c\(i)"`). It does not
     * start with `pad`, so a recording take remembers touched chords as melody notes, as iOS does
     * (`PerformanceNoteCapture.role`).
     */
    fun chordVoice(touchId: String, index: Int): String = "$touchId-c$index"

    /** The voice of a touched melody note (iOS `"\(parentVoice)-m"`). */
    fun melodyVoice(touchId: String): String = "$touchId-m"
}
