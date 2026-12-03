package com.handstrudel.ui.studio

import com.handstrudel.engine.ChordMelodyDisplay
import com.handstrudel.engine.MelodySubzone
import com.handstrudel.ui.studio.common.WheelGeometry
import com.handstrudel.ui.studio.common.WheelGeometry.ChordSubzone
import com.handstrudel.ui.studio.common.WheelGeometry.Zone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * Scale-mode note touches use the octave band (iOS 1.0.2 #106, `WheelTouchOctaveTests`):
 * a 390×844 wheel with seven chords and seven notes, like the iOS fixture.
 */
class WheelTouchOctaveTest {
    private val width = 390f
    private val height = 844f
    private val cx = 195.0
    private val cy = 422.0
    private val wedge = 180.0 / 7

    /** A point at [degrees] clockwise from 12 o'clock, [radius] × the wheel radius out. */
    private fun zone(degrees: Double, radius: Double, band: Boolean = true, swap: Boolean = false): Zone? {
        val a = Math.toRadians(degrees)
        val x = (cx + sin(a) * 195 * radius).toFloat()
        val y = (cy - cos(a) * 195 * radius).toFloat()
        return WheelGeometry.splitZoneForPoint(x, y, width, height, 7, 7, swap, melodyOctaveBand = band)
    }

    @Test fun scaleNotesUseTheOuterBandForOctaveUpAndDown() {
        // Notes sit on the right; wedge 2 from the top is lane 4.
        assertEquals(Zone.Melody(4, 0), zone(2.5 * wedge, 0.6))
        assertEquals(Zone.Melody(4, 1), zone(2.25 * wedge, 0.9))
        assertEquals(Zone.Melody(4, -1), zone(2.75 * wedge, 0.9))
    }

    @Test fun chordsKeepTheirBandAndTheRestHoleSelectsNothing() {
        assertEquals(Zone.Chord(ChordSubzone(2, 1)), zone(360 - 2.25 * wedge, 0.9))
        assertEquals(Zone.Chord(ChordSubzone(2, 0)), zone(360 - 2.5 * wedge, 0.6))
        assertNull(WheelGeometry.splitZoneForPoint(cx.toFloat(), cy.toFloat(), width, height, 7, 7, false, melodyOctaveBand = true))
    }

    @Test fun layoutsWithoutANoteBandPlayTheBaseNoteAcrossTheWholeWedge() {
        assertEquals(Zone.Melody(4, 0), zone(2.25 * wedge, 0.9, band = false))
        assertEquals(Zone.Melody(4, 0), zone(2.75 * wedge, 0.9, band = false))
        // The 1.0.1 call (no band argument) is unchanged.
        val a = Math.toRadians(2.25 * wedge)
        assertEquals(
            Zone.Melody(4),
            WheelGeometry.splitZoneForPoint(
                (cx + sin(a) * 195 * 0.9).toFloat(), (cy - cos(a) * 195 * 0.9).toFloat(), width, height, 7, 7, false,
            ),
        )
    }

    @Test fun swappedHandsPutNotesOnTheLeft() {
        assertEquals(Zone.Melody(4, 1), zone(360 - 2.25 * wedge, 0.9, swap = true))
        assertEquals(Zone.Chord(ChordSubzone(2, 1)), zone(2.25 * wedge, 0.9, swap = true))
    }

    @Test fun everyLaneHasBothOuterHalves() {
        for (lane in 0 until 7) {
            val wedgeFromTop = 6 - lane
            assertEquals(Zone.Melody(lane, 0), zone((wedgeFromTop + 0.5) * wedge, 0.5))
            assertEquals(Zone.Melody(lane, 1), zone((wedgeFromTop + 0.25) * wedge, 0.95))
            assertEquals(Zone.Melody(lane, -1), zone((wedgeFromTop + 0.75) * wedge, 0.95))
            // Past the rim still counts as the outer band, like the chords.
            assertEquals(Zone.Melody(lane, 1), zone((wedgeFromTop + 0.25) * wedge, 1.4))
        }
        // Just inside the band threshold stays on the base note.
        assertEquals(Zone.Melody(4, 0), zone(2.25 * wedge, WheelGeometry.SPLIT_OCTAVE_BAND_THRESHOLD - 0.01))
    }

    // ---- Which note band lights (iOS `scaleMelodyWedge` `active(octave)`) ----

    @Test fun aTouchLightsOnlyItsOwnBand() {
        val touched = setOf(Zone.Melody(4, 1))
        assertTrue(WheelGeometry.melodyBandActive(4, 1, null, true, 0, touched))
        assertFalse(WheelGeometry.melodyBandActive(4, 0, null, true, 0, touched))
        assertFalse(WheelGeometry.melodyBandActive(4, -1, null, true, 0, touched))
        assertFalse(WheelGeometry.melodyBandActive(3, 1, null, true, 0, touched))
    }

    @Test fun theMelodyHandLightsTheBandOfItsOctave() {
        assertTrue(WheelGeometry.melodyBandActive(2, 0, 2, false, 0, emptySet()))
        assertFalse(WheelGeometry.melodyBandActive(2, 1, 2, false, 0, emptySet()))
        assertTrue(WheelGeometry.melodyBandActive(2, -1, 2, false, -1, emptySet()))
        assertFalse(WheelGeometry.melodyBandActive(2, 0, 2, false, -1, emptySet()))
        // A resting hand lights nothing; a touch still does.
        assertFalse(WheelGeometry.melodyBandActive(2, 0, 2, true, 0, emptySet()))
        assertTrue(WheelGeometry.melodyBandActive(2, 0, 2, true, 0, setOf(Zone.Melody(2, 0))))
    }

    // ---- Engine display state ----

    @Test fun displayKeepsTheTouchedBandAndStillReportsLanes() {
        val display = ChordMelodyDisplay(touchedMelodyNotes = setOf(MelodySubzone(4, 1), MelodySubzone(4, -1), MelodySubzone(2)))
        assertEquals(setOf(4, 2), display.touchedMelodyLanes)
        assertEquals(0, MelodySubzone(2).octave)
        assertTrue(ChordMelodyDisplay().touchedMelodyLanes.isEmpty())
    }
}
