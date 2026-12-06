package com.handstrudel.ui.studio.instruments

import androidx.compose.ui.graphics.Color
import com.handstrudel.instruments.InstrumentLayout.Drum
import com.handstrudel.instruments.InstrumentLayout.Expression
import com.handstrudel.instruments.InstrumentLayout.Palette
import com.handstrudel.instruments.InstrumentLayout.Role
import com.handstrudel.instruments.InstrumentLayout.Zone
import com.handstrudel.ui.theme.StudioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Owner: surfaces. iOS `InstrumentPalette` in `iOS/Views/InstrumentSurfaceView.swift`.
class InstrumentPaletteTest {
    @Test
    fun theHexLists() {
        assertNull(InstrumentPalette.hex(Palette.THEME))
        assertEquals(listOf(0x7CF5C8, 0x5EC8FF, 0xA88BFF, 0xFF8BD8, 0x9DFF8B), InstrumentPalette.hex(Palette.AURORA))
        assertEquals(listOf(0xFF8A3D, 0xFF5A5F, 0xFFC857, 0xE84A7F, 0xFFA07A), InstrumentPalette.hex(Palette.EMBER))
        assertEquals(listOf(0x3DA5FF, 0x2EE6D6, 0x6C7BFF, 0x8FE3FF, 0x4FD1A5), InstrumentPalette.hex(Palette.OCEAN))
        assertEquals(listOf(0xFF7AC6, 0xFFD36E, 0x7AE7FF, 0xB7FF7A, 0xC79BFF), InstrumentPalette.hex(Palette.CANDY))
        assertEquals(listOf(0xF2F2F2, 0xC8C8C8), InstrumentPalette.hex(Palette.MONO))
    }

    @Test
    fun namedColoursAreOpaqueAndThemeTakesTheStudioAccents() {
        val studio = StudioTheme.VOLT.palette
        assertEquals(listOf(Color(0xFFF2F2F2), Color(0xFFC8C8C8)), InstrumentPalette.colors(Palette.MONO, studio))
        assertEquals(
            listOf(studio.accent, studio.overtone, studio.mediaAccent, studio.ink),
            InstrumentPalette.colors(Palette.THEME, studio),
        )
    }

    @Test
    fun colourIndexPerRole() {
        assertEquals(5, InstrumentPalette.colorIndex(Zone(Role.NOTE, degree = 5), 0))
        assertEquals(2, InstrumentPalette.colorIndex(Zone(Role.CHORD, slot = 2), 0))
        assertEquals(3, InstrumentPalette.colorIndex(Zone(Role.CHORD_TONE, tone = 3), 0))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), Drum.entries.map { InstrumentPalette.colorIndex(Zone(Role.DRUM, drum = it), 9) })
        assertEquals(0, InstrumentPalette.colorIndex(Zone(Role.DRUM), 9))
        assertEquals(7, InstrumentPalette.colorIndex(Zone(Role.EXPRESSION, parameter = Expression.PAN), 7))
        // Missing fields fall back to the zone's index.
        assertEquals(4, InstrumentPalette.colorIndex(Zone(Role.NOTE), 4))
    }

    @Test
    fun theIndexWrapsAroundThePalette() {
        val colors = InstrumentPalette.colors(Palette.MONO, StudioTheme.VOLT.palette)
        assertEquals(Color(0xFFC8C8C8), InstrumentPalette.color(colors, Zone(Role.NOTE, degree = 7), 0))
        assertEquals(Color(0xFFF2F2F2), InstrumentPalette.color(colors, Zone(Role.NOTE, degree = 8), 0))
    }
}
