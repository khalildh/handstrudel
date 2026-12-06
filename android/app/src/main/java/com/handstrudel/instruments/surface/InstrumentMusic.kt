package com.handstrudel.instruments.surface

import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.models.ChordVoicing
import com.handstrudel.models.MusicKey
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.chordDisplayName
import com.handstrudel.models.chordNotes
import com.handstrudel.models.chordNotesWithSeventh
import com.handstrudel.models.midiNoteName
import com.handstrudel.models.pitchClassName
import com.handstrudel.models.scaleNotesOneOctave

// Owner: surfaces (docs/android-1.0.3-parity.md 1.2 "Playing a surface", 3.4). Port of the
// "Music" and "Engine output" parts of `iOS/Engine/InstrumentSurfacePlayer.swift`. The context
// and the sink were created by the 1.0.3 seams commit; `ZoneSound` and `InstrumentMusic` are
// surfaces'.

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

/** iOS `InstrumentZoneSound`: what a zone sounds like right now. */
sealed interface ZoneSound {
    data class Notes(val midis: List<Int>) : ZoneSound
    data class Drum(val drum: InstrumentLayout.Drum) : ZoneSound
    data class Expression(val parameter: InstrumentLayout.Expression) : ZoneSound
}

/**
 * iOS `InstrumentMusic`: resolves zone roles (scale degree, progression slot, chord tone, drum
 * slot) into notes using only the player's key, scale, progression and voicing.
 */
object InstrumentMusic {
    /** The chord of the player's progression a slot plays; slots past the end wrap around. */
    fun chordDegree(slot: Int, context: InstrumentMusicContext): Int {
        val progression = context.progression
        if (progression.isEmpty()) return 0
        return progression[((slot % progression.size) + progression.size) % progression.size]
    }

    /** The chord the chord-tone zones follow when nothing is held: the first of the progression. */
    fun restingChordDegree(context: InstrumentMusicContext): Int = chordDegree(0, context)

    /**
     * What [zone] plays. [band] is the octave band the contact landed in (−1, 0, +1);
     * [heldChordDegree] is the chord the chord-tone zones follow.
     */
    fun sound(zone: InstrumentLayout.Zone, band: Int = 0, heldChordDegree: Int?, context: InstrumentMusicContext): ZoneSound {
        val shift = 12 * ((zone.octave ?: 0) + band)
        return when (zone.role) {
            InstrumentLayout.Role.NOTE -> {
                val lanes = scaleNotesOneOctave(context.key, context.scale)
                if (lanes.isEmpty()) return ZoneSound.Notes(listOf(60 + shift))
                val degree = zone.degree ?: 0
                ZoneSound.Notes(listOf(lanes[degree % lanes.size] + 12 * (degree / lanes.size) + shift))
            }
            InstrumentLayout.Role.CHORD -> {
                val degree = chordDegree(zone.slot ?: 0, context)
                ZoneSound.Notes(chordTones(degree, context).map { it + shift })
            }
            InstrumentLayout.Role.CHORD_TONE -> {
                val degree = heldChordDegree ?: restingChordDegree(context)
                // One octave above the chord zones, root to seventh.
                val tones = chordNotesWithSeventh(context.key, context.scale, degree).map { it + 12 }
                ZoneSound.Notes(listOf(tones[minOf(tones.size - 1, maxOf(0, zone.tone ?: 0))] + shift))
            }
            InstrumentLayout.Role.DRUM -> ZoneSound.Drum(zone.drum ?: InstrumentLayout.Drum.KICK)
            InstrumentLayout.Role.EXPRESSION -> ZoneSound.Expression(zone.parameter ?: InstrumentLayout.Expression.FILTER)
        }
    }

    /** The chord on [degree] in the context's voicing. */
    fun chordTones(degree: Int, context: InstrumentMusicContext): List<Int> = when (context.voicing) {
        ChordVoicing.TRIAD -> chordNotes(context.key, context.scale, degree)
        ChordVoicing.SEVENTH -> chordNotesWithSeventh(context.key, context.scale, degree)
    }

    /** The zone's on-screen label in a label style. The zone's own `label` always wins. */
    fun label(
        zone: InstrumentLayout.Zone,
        style: InstrumentLayout.Labels,
        heldChordDegree: Int?,
        context: InstrumentMusicContext,
    ): String {
        zone.label?.let { return it }
        when (zone.role) {
            InstrumentLayout.Role.DRUM ->
                return if (style == InstrumentLayout.Labels.NONE) "" else (zone.drum ?: InstrumentLayout.Drum.KICK).title
            InstrumentLayout.Role.EXPRESSION ->
                return if (style == InstrumentLayout.Labels.NONE) "" else (zone.parameter ?: InstrumentLayout.Expression.FILTER).title
            else -> Unit
        }
        return when (style) {
            InstrumentLayout.Labels.NONE -> ""
            InstrumentLayout.Labels.NOTES -> {
                if (zone.role == InstrumentLayout.Role.CHORD) {
                    val degree = chordDegree(zone.slot ?: 0, context)
                    return chordDisplayName(context.key, context.scale, degree) +
                        (if (context.voicing == ChordVoicing.SEVENTH) "⁷" else "")
                }
                val notes = (sound(zone, heldChordDegree = heldChordDegree, context = context) as? ZoneSound.Notes)?.midis
                notes?.firstOrNull()?.let(::pitchClassName) ?: ""
            }
            InstrumentLayout.Labels.DEGREES -> when (zone.role) {
                InstrumentLayout.Role.NOTE -> {
                    val size = maxOf(1, context.scale.intervals.size)
                    "${(zone.degree ?: 0) % size + 1}"
                }
                InstrumentLayout.Role.CHORD -> romanNumeral(chordDegree(zone.slot ?: 0, context) + 1)
                InstrumentLayout.Role.CHORD_TONE -> CHORD_TONE_NAMES[minOf(3, maxOf(0, zone.tone ?: 0))]
                else -> ""
            }
        }
    }

    /**
     * What a zone sends to the engine, for accessibility and tests: note names with octave, a
     * drum slot, or a parameter.
     */
    fun soundDescription(zone: InstrumentLayout.Zone, heldChordDegree: Int?, context: InstrumentMusicContext): String =
        when (val sound = sound(zone, heldChordDegree = heldChordDegree, context = context)) {
            is ZoneSound.Notes -> sound.midis.joinToString(" ") { midiNoteName(it) }
            is ZoneSound.Drum -> sound.drum.raw
            is ZoneSound.Expression -> sound.parameter.paramId
        }

    private val CHORD_TONE_NAMES = listOf("R", "3", "5", "7")
    private val NUMERALS = listOf("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X", "XI", "XII")

    private fun romanNumeral(number: Int): String = NUMERALS[minOf(NUMERALS.size - 1, maxOf(0, number - 1))]
}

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
