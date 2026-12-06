package com.handstrudel.ui.studio.instruments

import androidx.compose.ui.graphics.Color
import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.ui.theme.StudioPalette

// Owner: surfaces (docs/android-1.0.3-parity.md 1.2 "Rendering"). Port of `InstrumentPalette`
// in `iOS/Views/InstrumentSurfaceView.swift`.

/**
 * The fixed palettes an instrument can name. Zones draw as tinted glass with white labels over
 * the camera, so each palette reads in every studio theme; `theme` takes the studio theme's own
 * accents.
 */
object InstrumentPalette {
    /** The colours of a named palette as 0xRRGGBB. Null for `theme`, which follows the studio theme. */
    fun hex(palette: InstrumentLayout.Palette): List<Int>? = when (palette) {
        InstrumentLayout.Palette.THEME -> null
        InstrumentLayout.Palette.AURORA -> listOf(0x7CF5C8, 0x5EC8FF, 0xA88BFF, 0xFF8BD8, 0x9DFF8B)
        InstrumentLayout.Palette.EMBER -> listOf(0xFF8A3D, 0xFF5A5F, 0xFFC857, 0xE84A7F, 0xFFA07A)
        InstrumentLayout.Palette.OCEAN -> listOf(0x3DA5FF, 0x2EE6D6, 0x6C7BFF, 0x8FE3FF, 0x4FD1A5)
        InstrumentLayout.Palette.CANDY -> listOf(0xFF7AC6, 0xFFD36E, 0x7AE7FF, 0xB7FF7A, 0xC79BFF)
        InstrumentLayout.Palette.MONO -> listOf(0xF2F2F2, 0xC8C8C8)
    }

    /** iOS `colors(_:studio:)`. */
    fun colors(palette: InstrumentLayout.Palette, studio: StudioPalette): List<Color> =
        hex(palette)?.map(::color) ?: listOf(studio.accent, studio.overtone, studio.mediaAccent, studio.ink)

    private fun color(rgb: Int): Color = Color(0xFF000000.toInt() or rgb)

    /**
     * iOS `colorIndex(for:index:)`: notes colour by scale degree and chords by progression slot,
     * so the same musical role looks the same on every surface. The caller wraps the result
     * around the palette's size.
     */
    fun colorIndex(zone: InstrumentLayout.Zone, index: Int): Int = when (zone.role) {
        InstrumentLayout.Role.NOTE -> zone.degree ?: index
        InstrumentLayout.Role.CHORD -> zone.slot ?: index
        InstrumentLayout.Role.CHORD_TONE -> zone.tone ?: index
        InstrumentLayout.Role.DRUM -> (zone.drum ?: InstrumentLayout.Drum.KICK).ordinal
        InstrumentLayout.Role.EXPRESSION -> index
    }

    /** The zone's colour: [colorIndex] wrapped around [colors]. */
    fun color(colors: List<Color>, zone: InstrumentLayout.Zone, index: Int): Color =
        colors[Math.floorMod(colorIndex(zone, index), colors.size)]
}
