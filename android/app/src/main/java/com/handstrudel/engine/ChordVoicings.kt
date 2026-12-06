package com.handstrudel.engine

import com.handstrudel.engine.persistence.EnginePersistence
import com.handstrudel.models.ChordVoicing
import com.handstrudel.models.SoundSetup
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

    /**
     * The voicing a setup built in [mode] carries (iOS `buildSoundSetup`:
     * `chordVoicing: chordVoicingOverrides[mode]`): the player's pick when it differs from the
     * mode's default, otherwise nothing. Default payloads therefore stay byte-identical to
     * 1.0.1's, and the server's sound identity, which hashes `setup->'chordVoicing'`, groups a
     * default take with the posts it was played from.
     */
    fun forSetup(mode: SoundSetupMode): ChordVoicing? = overrides[mode]

    /**
     * iOS `applySoundSetup`: `setChordVoicing(setup.chordVoicing, for: mode)`. Opening a preset
     * or a shared sound takes its voicing for its mode; a setup without one (older presets and
     * posts) puts that mode back on its default. Other modes keep their picks.
     */
    fun adopt(setup: SoundSetup) = set(setup.chordVoicing, setup.mode)
}
