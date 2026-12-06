package com.handstrudel.instruments.surface

import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.models.ChordVoicing
import com.handstrudel.models.MusicKey
import com.handstrudel.models.ScaleSelection

// Owner: surfaces (docs/android-1.0.3-parity.md 1.2 "Playing a surface", 3.4). Created by the
// 1.0.3 seams commit with the two types the engine needs. Surfaces adds `InstrumentMusic`
// (`chordDegree`, `sound`, `label`, `soundDescription`) and its result type here.

/**
 * iOS `InstrumentMusicContext`: the player's music an instrument resolves its zones against.
 * None of it comes from the instrument file. The engine never passes a [voicing], so surface
 * chords are triads (iOS's known limit).
 */
data class InstrumentMusicContext(
    val key: MusicKey,
    val scale: ScaleSelection,
    /** Scale degrees of the player's progression, one per chord. */
    val progression: List<Int>,
    val voicing: ChordVoicing = ChordVoicing.TRIAD,
)

/**
 * iOS `InstrumentSoundSink`: where the surface player sends what its zones play. The engine's
 * implementation is `engine/instruments/EngineInstrumentSink`; tests use a recording fake.
 */
interface InstrumentSoundSink {
    /** A held note. [voice] names it until [noteOff]. */
    fun noteOn(voice: String, midi: Int, velocity: Double)
    fun noteOff(voice: String)
    /** Notes that stop by themselves after [duration] seconds (retrigger zones). */
    fun oneShot(midis: List<Int>, velocity: Double, duration: Double)
    fun drum(drum: InstrumentLayout.Drum)
    /** [value] is 0…1 along the parameter's range. */
    fun expression(parameter: InstrumentLayout.Expression, value: Double)
}
