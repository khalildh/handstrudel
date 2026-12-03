package com.handstrudel.engine

import com.handstrudel.engine.persistence.EnginePersistence
import com.handstrudel.models.ChordVoicing
import com.handstrudel.models.SoundSetupMode

/**
 * The player's chord voicing per mode: iOS `EngineController.chordVoicingOverrides` with
 * `defaultChordVoicing(for:)`, `chordVoicing(for:)` and `setChordVoicing(_:for:)` (1.0.2, #108).
 *
 * Only modes that differ from their default are stored, so presets and posts saved with the
 * default keep following it. Persisted on every change and read back at launch, like key and
 * scale. Pure (no Android types) so `AT/engine/ChordVoicingTest` can drive it.
 */
class ChordVoicings(private val persistence: EnginePersistence) {

    /** iOS `chordVoicingOverrides`. */
    var overrides: Map<SoundSetupMode, ChordVoicing> = persistence.chordVoicingOverrides
        private set

    /** iOS `defaultChordVoicing(for:)`: the Scale wheel voices 7ths; every other mode voices triads. */
    fun default(mode: SoundSetupMode): ChordVoicing =
        ChordVoicing.defaultFor(scaleWheel = mode == SoundSetupMode.SCALE_CHORD_MELODY)

    /** iOS `chordVoicing(for:)`. */
    fun voicing(mode: SoundSetupMode): ChordVoicing = overrides[mode] ?: default(mode)

    /** iOS `chordVoicing` getter: [mode] is null in Learn, which voices triads. */
    fun current(mode: SoundSetupMode?): ChordVoicing = mode?.let(::voicing) ?: ChordVoicing.TRIAD

    /**
     * iOS `setChordVoicing(_:for:)`: choosing the mode's default (or null, as an older preset
     * or post carries) clears the override.
     */
    fun set(voicing: ChordVoicing?, mode: SoundSetupMode) {
        val next = overrides.toMutableMap()
        if (voicing == null || voicing == default(mode)) next.remove(mode) else next[mode] = voicing
        if (next == overrides) return
        overrides = next
        persistence.chordVoicingOverrides = next
    }
}
