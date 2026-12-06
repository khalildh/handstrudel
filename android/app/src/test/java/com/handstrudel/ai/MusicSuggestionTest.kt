package com.handstrudel.ai

import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** iOS `MusicSuggestion`: summary forms, known values only, emptiness. */
class MusicSuggestionTest {
    @Test
    fun testSummaryForms() {
        assertEquals("D Minor · 70 BPM", MusicSuggestion("D", "Minor", 70).summary)
        assertEquals("D", MusicSuggestion(key = "D").summary)
        assertEquals("Minor", MusicSuggestion(scale = "Minor").summary)
        assertEquals("70 BPM", MusicSuggestion(bpm = 70).summary)
        assertEquals("Eb Harmonic Minor", MusicSuggestion("Eb", "Harmonic Minor").summary)
        assertEquals("Dorian · 96 BPM", MusicSuggestion(scale = "Dorian", bpm = 96).summary)
        // The raw value, not the display name (iOS `rawValue`).
        assertEquals("C Pentatonic", MusicSuggestion("C", "Pentatonic").summary)
        assertEquals("", MusicSuggestion().summary)
    }

    @Test
    fun testUnknownKeyOrScaleIsIgnored() {
        val unknown = MusicSuggestion(key = "H", scale = "Lydian #9", bpm = 80)
        assertNull(unknown.musicKey)
        assertNull(unknown.builtInScale)
        assertEquals("80 BPM", unknown.summary)
        assertNull("sharps are not raw values", MusicSuggestion(key = "C#").musicKey)
        assertNull("case matters", MusicSuggestion(scale = "minor").builtInScale)
        assertEquals(MusicKey.Db, MusicSuggestion(key = "Db").musicKey)
        assertEquals(Scale.WHOLE_TONE, MusicSuggestion(scale = "Whole Tone").builtInScale)
    }

    @Test
    fun testIsEmpty() {
        assertTrue(MusicSuggestion().isEmpty)
        assertTrue(MusicSuggestion(key = "H", scale = "Nope").isEmpty)
        assertFalse(MusicSuggestion(bpm = 70).isEmpty)
        assertFalse(MusicSuggestion(key = "A").isEmpty)
        assertFalse(MusicSuggestion(scale = "Major").isEmpty)
    }
}
