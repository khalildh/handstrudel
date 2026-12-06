package com.handstrudel.engine

import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.engine.persistence.EnginePersistence
import com.handstrudel.engine.persistence.SoundPresetPack
import com.handstrudel.models.ChordProgression
import com.handstrudel.models.ChordVoicing
import com.handstrudel.models.DEFAULT_PROGRESSION
import com.handstrudel.models.MusicKey
import com.handstrudel.models.NamedSoundSetup
import com.handstrudel.models.Scale
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.SoundSetup
import com.handstrudel.models.SoundSetupMode
import com.handstrudel.models.chordDisplayName
import com.handstrudel.models.chordNotes
import com.handstrudel.models.chordNotesWithSeventh
import com.handstrudel.models.wheelMelodyLanes
import com.handstrudel.ui.studio.common.StudioMusic
import com.handstrudel.ui.studio.overlays.RadialGeometry
import com.handstrudel.ui.studio.overlays.ZonesGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * The chord+melody wheels' voicing setting (iOS 1.0.2 #108, `ChordVoicingTests`): Scale
 * defaults to 7ths, every other wheel to triads, and the player's pick changes notes and labels.
 */
class ChordVoicingTest {

    private val major = Scale.MAJOR.intervals

    // ---- Persistence ------------------------------------------------------------

    @Test fun pickSurvivesRelaunch() {
        val disk = mutableMapOf<String, String>()
        val store = EnginePersistence(InMemoryPrefsStore(disk))
        assertTrue(store.chordVoicingOverrides.isEmpty())
        val picks = mapOf(
            SoundSetupMode.SCALE_CHORD_MELODY to ChordVoicing.TRIAD,
            SoundSetupMode.SPLIT_CHORD_MELODY to ChordVoicing.SEVENTH,
        )
        store.chordVoicingOverrides = picks
        assertEquals(picks, EnginePersistence(InMemoryPrefsStore(disk)).chordVoicingOverrides)

        // A new engine reads the saved pick.
        val relaunched = ChordVoicings(EnginePersistence(InMemoryPrefsStore(disk)))
        assertEquals(ChordVoicing.TRIAD, relaunched.voicing(SoundSetupMode.SCALE_CHORD_MELODY))
        assertEquals(ChordVoicing.SEVENTH, relaunched.voicing(SoundSetupMode.SPLIT_CHORD_MELODY))
        // Back to the default clears it.
        relaunched.set(ChordVoicing.SEVENTH, SoundSetupMode.SCALE_CHORD_MELODY)
        relaunched.set(ChordVoicing.TRIAD, SoundSetupMode.SPLIT_CHORD_MELODY)
        assertTrue(relaunched.overrides.isEmpty())
        assertTrue(EnginePersistence(InMemoryPrefsStore(disk)).chordVoicingOverrides.isEmpty())
    }

    @Test fun storedOverridesAreAModeToVoicingObject() {
        val disk = mutableMapOf<String, String>()
        ChordVoicings(EnginePersistence(InMemoryPrefsStore(disk))).set(ChordVoicing.TRIAD, SoundSetupMode.SCALE_CHORD_MELODY)
        assertEquals("""{"scalechordmelody":"triad"}""", disk["chordVoicingOverrides"])
    }

    @Test fun unknownOrMalformedStoredOverridesAreSkipped() {
        val unknown = mutableMapOf("chordVoicingOverrides" to """{"scalechordmelody":"triad","hologram":"seventh","grid":"ninth"}""")
        assertEquals(
            mapOf(SoundSetupMode.SCALE_CHORD_MELODY to ChordVoicing.TRIAD),
            EnginePersistence(InMemoryPrefsStore(unknown)).chordVoicingOverrides,
        )
        for (junk in listOf("", "not json", "[1,2]", """{"scalechordmelody":7}""")) {
            val disk = mutableMapOf("chordVoicingOverrides" to junk)
            assertTrue(junk, EnginePersistence(InMemoryPrefsStore(disk)).chordVoicingOverrides.isEmpty())
        }
    }

    // ---- Defaults and per-mode picks ----------------------------------------------

    private fun voicings() = ChordVoicings(EnginePersistence(InMemoryPrefsStore()))

    @Test fun defaultsMatchEachWheel() {
        val v = voicings()
        assertEquals(ChordVoicing.SEVENTH, v.default(SoundSetupMode.SCALE_CHORD_MELODY))
        for (mode in listOf(
            SoundSetupMode.SPLIT_CHORD_MELODY, SoundSetupMode.RADIAL_CHORD_MELODY,
            SoundSetupMode.CHORD_MELODY, SoundSetupMode.SOUNDFONT,
        )) {
            assertEquals(mode.raw, ChordVoicing.TRIAD, v.default(mode))
            assertEquals(mode.raw, ChordVoicing.TRIAD, v.voicing(mode))
        }
        assertEquals(ChordVoicing.SEVENTH, v.current(SoundSetupMode.SCALE_CHORD_MELODY))
        assertEquals(ChordVoicing.TRIAD, v.current(SoundSetupMode.SPLIT_CHORD_MELODY))
        // Learn has no sound-setup mode and voices triads.
        assertEquals(ChordVoicing.TRIAD, v.current(null))
        assertTrue(v.overrides.isEmpty())
        assertEquals(ChordVoicing.SEVENTH, ChordVoicing.defaultFor(scaleWheel = true))
        assertEquals(ChordVoicing.TRIAD, ChordVoicing.defaultFor(scaleWheel = false))
    }

    @Test fun eachWheelKeepsItsOwnPickAndTheDefaultClearsIt() {
        val v = voicings()
        v.set(ChordVoicing.TRIAD, SoundSetupMode.SCALE_CHORD_MELODY)
        assertEquals(mapOf(SoundSetupMode.SCALE_CHORD_MELODY to ChordVoicing.TRIAD), v.overrides)
        v.set(ChordVoicing.SEVENTH, SoundSetupMode.SPLIT_CHORD_MELODY)
        assertEquals(ChordVoicing.TRIAD, v.voicing(SoundSetupMode.SCALE_CHORD_MELODY))
        assertEquals(ChordVoicing.SEVENTH, v.voicing(SoundSetupMode.SPLIT_CHORD_MELODY))
        // Radial was never touched.
        assertEquals(ChordVoicing.TRIAD, v.voicing(SoundSetupMode.RADIAL_CHORD_MELODY))

        v.set(ChordVoicing.SEVENTH, SoundSetupMode.SCALE_CHORD_MELODY)
        assertEquals(mapOf(SoundSetupMode.SPLIT_CHORD_MELODY to ChordVoicing.SEVENTH), v.overrides)
        v.set(ChordVoicing.TRIAD, SoundSetupMode.SPLIT_CHORD_MELODY)
        assertTrue(v.overrides.isEmpty())
    }

    /** iOS `applySoundSetup`: a setup without a voicing (older preset or post) restores the mode's default. */
    @Test fun aSetupWithoutAVoicingRestoresTheModeDefault() {
        val v = voicings()
        v.set(ChordVoicing.TRIAD, SoundSetupMode.SCALE_CHORD_MELODY)
        v.set(null, SoundSetupMode.SCALE_CHORD_MELODY)
        assertEquals(ChordVoicing.SEVENTH, v.voicing(SoundSetupMode.SCALE_CHORD_MELODY))
        assertNull(v.overrides[SoundSetupMode.SCALE_CHORD_MELODY])

        v.set(ChordVoicing.TRIAD, SoundSetupMode.SCALE_CHORD_MELODY)
        assertEquals(ChordVoicing.TRIAD, v.overrides[SoundSetupMode.SCALE_CHORD_MELODY])
        v.set(null, SoundSetupMode.SPLIT_CHORD_MELODY)
        assertEquals(ChordVoicing.TRIAD, v.voicing(SoundSetupMode.SPLIT_CHORD_MELODY))
        assertNull(v.overrides[SoundSetupMode.SPLIT_CHORD_MELODY])
    }

    @Test fun settingTheSameVoicingDoesNotRewriteTheStore() {
        val disk = mutableMapOf<String, String>()
        val v = ChordVoicings(EnginePersistence(InMemoryPrefsStore(disk)))
        v.set(ChordVoicing.SEVENTH, SoundSetupMode.SCALE_CHORD_MELODY)
        v.set(null, SoundSetupMode.SPLIT_CHORD_MELODY)
        assertFalse(disk.containsKey("chordVoicingOverrides"))
    }

    // ---- Notes and names ----------------------------------------------------------

    @Test fun voicingPicksTheChordNotes() {
        assertEquals(listOf(55, 59, 62), ChordVoicing.TRIAD.notes(MusicKey.C, major, 4)) // G B D
        assertEquals(listOf(55, 59, 62, 65), ChordVoicing.SEVENTH.notes(MusicKey.C, major, 4)) // G B D F
        for (degree in 0 until 7) {
            assertEquals(chordNotes(MusicKey.C, major, degree), ChordVoicing.TRIAD.notes(MusicKey.C, major, degree))
            assertEquals(chordNotesWithSeventh(MusicKey.C, major, degree), ChordVoicing.SEVENTH.notes(MusicKey.C, major, degree))
        }
    }

    @Test fun labelsAndRawValuesMatchIos() {
        assertEquals("Triads", ChordVoicing.TRIAD.displayName)
        assertEquals("7ths", ChordVoicing.SEVENTH.displayName)
        assertEquals("triad", ChordVoicing.TRIAD.raw)
        assertEquals("seventh", ChordVoicing.SEVENTH.raw)
        assertEquals("", ChordVoicing.TRIAD.chordNameSuffix)
        assertEquals("⁷", ChordVoicing.SEVENTH.chordNameSuffix)
        assertEquals(ChordVoicing.SEVENTH, ChordVoicing.fromRaw("seventh"))
        assertNull(ChordVoicing.fromRaw("ninth"))
        assertNull(ChordVoicing.fromRaw(null))
    }

    @Test fun wheelChordNamesCarryTheSeventhMark() {
        val g = chordDisplayName(MusicKey.C, major, 4)
        assertEquals(listOf(g), StudioMusic.splitChordNames(MusicKey.C, major, listOf(4), ChordVoicing.TRIAD))
        assertEquals(listOf("$g⁷"), StudioMusic.splitChordNames(MusicKey.C, major, listOf(4), ChordVoicing.SEVENTH))
        // The 1.0.1 form follows each layout's default.
        assertEquals(listOf("$g⁷"), StudioMusic.splitChordNames(MusicKey.C, major, listOf(4), scaleMode = true))
        assertEquals(listOf(g), StudioMusic.splitChordNames(MusicKey.C, major, listOf(4), scaleMode = false))
    }

    @Test fun melodyLanesFollowTheVoicingOnChordToneWheels() {
        // C major, degree 0: C E G (+ B for 7ths).
        val triads = listOf(48, 52, 55, 60, 64, 67, 72, 76, 79)
        val sevenths = listOf(48, 52, 55, 59, 60, 64, 67, 71, 72, 76, 79, 83)
        assertEquals(triads, wheelMelodyLanes(MusicKey.C, major, 0, ChordVoicing.TRIAD))
        assertEquals(sevenths, wheelMelodyLanes(MusicKey.C, major, 0, ChordVoicing.SEVENTH))
        assertEquals(triads, StudioMusic.splitMelodyMidis(MusicKey.C, major, 0, scaleMode = false))
        assertEquals(sevenths, StudioMusic.splitMelodyMidis(MusicKey.C, major, 0, scaleMode = false, voicing = ChordVoicing.SEVENTH))
        assertEquals(triads, RadialGeometry.melodyMidis(MusicKey.C, major, 0))
        assertEquals(sevenths, RadialGeometry.melodyMidis(MusicKey.C, major, 0, ChordVoicing.SEVENTH))
        assertEquals(12, RadialGeometry.melodyNames(MusicKey.C, major, 0, ChordVoicing.SEVENTH).size)
        assertTrue(sevenths.any { it % 12 == 11 })
        assertTrue(triads.all { it % 12 in setOf(0, 4, 7) })
    }

    @Test fun sixNoteScalesHaveNoDuplicateLane() {
        // The 7th lands on the next root, so the lane list must not repeat it.
        val lanes = wheelMelodyLanes(MusicKey.C, Scale.WHOLE_TONE.intervals, 0, ChordVoicing.SEVENTH)
        assertEquals(lanes.size, lanes.toSet().size)
        assertEquals(lanes.sorted(), lanes)
    }

    @Test fun scaleWheelKeepsOneScaleOctaveWhateverTheVoicing() {
        val scale = StudioMusic.scaleNotesOneOctave(MusicKey.C, major)
        for (voicing in ChordVoicing.entries) {
            assertEquals(scale, StudioMusic.splitMelodyMidis(MusicKey.C, major, 4, scaleMode = true, voicing = voicing))
        }
        // G chord over the C major octave: G B D are chord tones; F only with 7ths.
        val triadLanes = StudioMusic.splitChordToneLanes(MusicKey.C, major, scale, 4, scaleMode = true, voicing = ChordVoicing.TRIAD)
        val seventhLanes = StudioMusic.splitChordToneLanes(MusicKey.C, major, scale, 4, scaleMode = true)
        assertEquals(setOf(1, 4, 6), triadLanes)
        assertEquals(setOf(1, 3, 4, 6), seventhLanes)
        assertTrue(StudioMusic.splitChordToneLanes(MusicKey.C, major, scale, 4, scaleMode = false, voicing = ChordVoicing.SEVENTH).isEmpty())
    }

    @Test fun gridZonesLaneCountAndChordNameFollowTheVoicing() {
        assertEquals(9, ZonesGeometry.melodyLaneCount(MusicKey.C, major, 0, ChordVoicing.TRIAD))
        assertEquals(12, ZonesGeometry.melodyLaneCount(MusicKey.C, major, 0, ChordVoicing.SEVENTH))
        // No chord held yet: iOS falls back to degree 0.
        assertEquals(12, ZonesGeometry.melodyLaneCount(MusicKey.C, major, null, ChordVoicing.SEVENTH))
        assertEquals(ZonesGeometry.MELODY_LANES, ZonesGeometry.melodyLaneCount(MusicKey.C, major, 3, ChordVoicing.TRIAD))

        assertEquals("G", ZonesGeometry.chordNameLabel("G", ChordVoicing.TRIAD))
        assertEquals("G⁷", ZonesGeometry.chordNameLabel("G", ChordVoicing.SEVENTH))
        assertEquals("", ZonesGeometry.chordNameLabel("", ChordVoicing.SEVENTH))
    }

    // ---- Sound setup ----------------------------------------------------------------

    private fun setup(mode: SoundSetupMode, voicing: ChordVoicing?) = SoundSetup.decode(
        """
        {"version":1,"instrument":"violin","waveform":"sine","key":"C","scale":"Major",
         "progression":"custom","customDegrees":[0,3,4],"mode":"${mode.raw}","bpm":100,"useSoundFont":true,
         "autoStrum":false,"padVolume":0.3,"gridOctave":3,"gridRange":2}
        """.trimIndent(),
    ).copy(chordVoicing = voicing)

    @Test fun presetPackKeepsTheVoicing() {
        val named = NamedSoundSetup(UUID.randomUUID(), "Sevenths", setup(SoundSetupMode.SPLIT_CHORD_MELODY, ChordVoicing.SEVENTH))
        val pack = SoundPresetPack.decode(SoundPresetPack.from(listOf(named)).encoded())
        assertEquals(ChordVoicing.SEVENTH, pack.presets.first().sound.chordVoicing)
        val plain = NamedSoundSetup(UUID.randomUUID(), "Plain", setup(SoundSetupMode.SPLIT_CHORD_MELODY, null))
        val plainBytes = SoundPresetPack.from(listOf(plain)).encoded()
        assertFalse(plainBytes.toString(Charsets.UTF_8).contains("chordVoicing"))
        assertNull(SoundPresetPack.decode(plainBytes).presets.first().sound.chordVoicing)
    }

    /** The engine's `applySoundSetup` calls [ChordVoicings.adopt], its `buildSoundSetup` [ChordVoicings.forSetup]. */
    @Test fun applyingSetupsDrivesTheOverrides() {
        val v = voicings()
        v.set(ChordVoicing.SEVENTH, SoundSetupMode.SCALE_CHORD_MELODY)

        v.adopt(setup(SoundSetupMode.SCALE_CHORD_MELODY, null))
        assertEquals(ChordVoicing.SEVENTH, v.current(SoundSetupMode.SCALE_CHORD_MELODY)) // Scale's default
        assertNull(v.forSetup(SoundSetupMode.SCALE_CHORD_MELODY))

        v.adopt(setup(SoundSetupMode.SCALE_CHORD_MELODY, ChordVoicing.TRIAD))
        assertEquals(ChordVoicing.TRIAD, v.current(SoundSetupMode.SCALE_CHORD_MELODY))
        // A setup built now carries the override, and only the override.
        assertEquals(ChordVoicing.TRIAD, v.forSetup(SoundSetupMode.SCALE_CHORD_MELODY))
        assertNull(v.forSetup(SoundSetupMode.SPLIT_CHORD_MELODY))

        v.adopt(setup(SoundSetupMode.SPLIT_CHORD_MELODY, null))
        assertEquals(ChordVoicing.TRIAD, v.current(SoundSetupMode.SPLIT_CHORD_MELODY))
        assertNull(v.forSetup(SoundSetupMode.SPLIT_CHORD_MELODY))
        // Opening a Split sound leaves the Scale wheel's pick alone.
        assertEquals(ChordVoicing.TRIAD, v.forSetup(SoundSetupMode.SCALE_CHORD_MELODY))

        // A setup that names its mode's default is the default: nothing is stored for it.
        v.adopt(setup(SoundSetupMode.SCALE_CHORD_MELODY, ChordVoicing.SEVENTH))
        assertNull(v.forSetup(SoundSetupMode.SCALE_CHORD_MELODY))
        v.adopt(setup(SoundSetupMode.SPLIT_CHORD_MELODY, ChordVoicing.SEVENTH))
        assertEquals(ChordVoicing.SEVENTH, v.forSetup(SoundSetupMode.SPLIT_CHORD_MELODY))
        assertEquals(mapOf(SoundSetupMode.SPLIT_CHORD_MELODY to ChordVoicing.SEVENTH), v.overrides)
    }

    // ---- The setup the engine builds (iOS `buildSoundSetup(mode:useSoundFont:)`) ------

    private val chordWheels = listOf(
        SoundSetupMode.SCALE_CHORD_MELODY, SoundSetupMode.SPLIT_CHORD_MELODY, SoundSetupMode.RADIAL_CHORD_MELODY,
        SoundSetupMode.CHORD_MELODY, SoundSetupMode.SOUNDFONT,
    )

    /** What `HandStrudelEngine.buildSoundSetup` passes on, with a fixed engine state. */
    private fun built(mode: SoundSetupMode, v: ChordVoicings, progression: ChordProgression = DEFAULT_PROGRESSION) =
        HandStrudelEngine.soundSetup(
            mode = mode, useSoundFont = true, instrumentId = "grand_piano", waveform = "sawtooth", key = MusicKey.D,
            scale = ScaleSelection.PENTATONIC, progression = progression, bpm = 96.0, autoStrum = true, padVolume = 0.45,
            gridOctave = 3, gridRange = 2, voicings = v,
        )

    @Test fun aSetupBuiltOnTheDefaultVoicingCarriesNone() {
        val v = voicings()
        for (mode in chordWheels) {
            val setup = built(mode, v)
            assertNull(mode.raw, setup.chordVoicing)
            // Byte for byte the 1.0.1 payload, which is what the server's sound identity hashes.
            assertFalse(mode.raw, setup.encode().contains("chordVoicing"))
        }
        assertEquals(
            SoundSetup(
                instrument = "grand_piano", waveform = "sawtooth", key = MusicKey.D, scale = ScaleSelection.PENTATONIC,
                progression = DEFAULT_PROGRESSION.id, customDegrees = null, mode = SoundSetupMode.SCALE_CHORD_MELODY,
                bpm = 96.0, useSoundFont = true, autoStrum = true, padVolume = 0.45, gridOctave = 3, gridRange = 2,
            ),
            built(SoundSetupMode.SCALE_CHORD_MELODY, v),
        )
        assertTrue(built(SoundSetupMode.SCALE_CHORD_MELODY, v).isValid)
    }

    @Test fun aBuiltSetupCarriesItsOwnModesOverrideAndNoOtherVoicing() {
        val v = voicings()
        v.set(ChordVoicing.TRIAD, SoundSetupMode.SCALE_CHORD_MELODY)
        v.set(ChordVoicing.SEVENTH, SoundSetupMode.SPLIT_CHORD_MELODY)

        val scale = built(SoundSetupMode.SCALE_CHORD_MELODY, v)
        assertEquals(ChordVoicing.TRIAD, scale.chordVoicing)
        assertTrue(scale.encode(), scale.encode().endsWith(""","chordVoicing":"triad"}"""))
        val split = built(SoundSetupMode.SPLIT_CHORD_MELODY, v)
        assertEquals(ChordVoicing.SEVENTH, split.chordVoicing)
        assertTrue(split.encode(), split.encode().endsWith(""","chordVoicing":"seventh"}"""))
        // Radial was never changed: no key, although two other wheels have picks.
        assertNull(built(SoundSetupMode.RADIAL_CHORD_MELODY, v).chordVoicing)

        // Back on the default, the key goes away again.
        v.set(ChordVoicing.SEVENTH, SoundSetupMode.SCALE_CHORD_MELODY)
        assertNull(built(SoundSetupMode.SCALE_CHORD_MELODY, v).chordVoicing)
        assertFalse(built(SoundSetupMode.SCALE_CHORD_MELODY, v).encode().contains("chordVoicing"))
    }

    /**
     * Saving from Music home builds a Scale setup whatever wheel was last played
     * (`soundSetupForSaving`), so it takes the Scale wheel's voicing and not the one on screen.
     */
    @Test fun aScaleSetupBuiltWhileAnotherWheelIsOnScreenUsesTheScaleWheelsVoicing() {
        val v = voicings()
        v.set(ChordVoicing.SEVENTH, SoundSetupMode.SPLIT_CHORD_MELODY)
        assertEquals(ChordVoicing.SEVENTH, v.current(SoundSetupMode.SPLIT_CHORD_MELODY)) // what the player hears now
        assertNull(built(SoundSetupMode.SCALE_CHORD_MELODY, v).chordVoicing)
    }

    @Test fun customDegreesTravelOnlyWithACustomProgression() {
        val v = voicings()
        val plain = built(SoundSetupMode.SPLIT_CHORD_MELODY, v)
        assertEquals(DEFAULT_PROGRESSION.id, plain.progression)
        assertNull(plain.customDegrees)
        assertFalse(plain.encode().contains("customDegrees"))

        val typed = ChordProgression.parse("I V vi IV")!!
        val custom = built(SoundSetupMode.SPLIT_CHORD_MELODY, v, typed)
        assertEquals("custom", custom.progression)
        assertEquals(listOf(0, 4, 5, 3), custom.customDegrees)
        assertEquals(typed.degrees, custom.resolvedProgression?.degrees)
        assertTrue(custom.isValid)
    }

    /** "Play this sound": the take posts the setup it was handed, so it joins the same sound. */
    @Test fun aSharedSoundIsRebuiltWithTheVoicingItCameWith() {
        val maker = voicings().apply { set(ChordVoicing.SEVENTH, SoundSetupMode.SPLIT_CHORD_MELODY) }
        val posted = built(SoundSetupMode.SPLIT_CHORD_MELODY, maker)
        val received = SoundSetup.decode(posted.encode())
        assertEquals(ChordVoicing.SEVENTH, received.chordVoicing)

        // The viewer plays Split with triads and has their own pick on the Scale wheel.
        val viewer = voicings().apply { set(ChordVoicing.TRIAD, SoundSetupMode.SCALE_CHORD_MELODY) }
        viewer.adopt(received)
        assertEquals(ChordVoicing.SEVENTH, viewer.current(SoundSetupMode.SPLIT_CHORD_MELODY))
        assertEquals(posted.encode(), built(SoundSetupMode.SPLIT_CHORD_MELODY, viewer).encode())

        // A sound posted on the default (or from 1.0.1) puts the wheel back and is rebuilt without the key.
        val plain = SoundSetup.decode(built(SoundSetupMode.SPLIT_CHORD_MELODY, voicings()).encode())
        assertNull(plain.chordVoicing)
        viewer.adopt(plain)
        assertEquals(ChordVoicing.TRIAD, viewer.current(SoundSetupMode.SPLIT_CHORD_MELODY))
        assertEquals(plain.encode(), built(SoundSetupMode.SPLIT_CHORD_MELODY, viewer).encode())
        assertEquals(ChordVoicing.TRIAD, viewer.forSetup(SoundSetupMode.SCALE_CHORD_MELODY))
    }
}
