package com.handstrudel.instruments

import com.handstrudel.instruments.InstrumentLayout.Frame
import com.handstrudel.instruments.InstrumentLayout.Hand
import com.handstrudel.instruments.InstrumentLayout.Motion
import com.handstrudel.instruments.InstrumentLayout.Orientation
import com.handstrudel.instruments.InstrumentLayout.PadShape
import com.handstrudel.instruments.InstrumentLayout.Role
import com.handstrudel.instruments.InstrumentLayout.Surface
import com.handstrudel.instruments.InstrumentLayout.SurfaceType
import com.handstrudel.instruments.InstrumentLayout.Zone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * iOS `InstrumentLayoutTests`, "Hit-testing at real coordinates": every surface of the starter
 * library on a phone-sized play area, with the same points and the same answers as iOS. The
 * instruments are the files of `shared/instruments/library`.
 */
class InstrumentSurfaceGeometryTest {
    /** A phone-sized play area (the hit-test expectations below are computed from it). */
    private fun geometry(name: String, left: Double = 14.0, top: Double = 100.0, width: Double = 362.0, height: Double = 600.0) =
        InstrumentSurfaceGeometry(InstrumentTestSupport.library(name).layout!!, left, top, width, height)

    /** A point at [degrees] clockwise from up and [radius] from the centre. */
    private class Point(cx: Double, cy: Double, degrees: Double, radius: Double) {
        val x = cx + radius * sin(degrees * PI / 180)
        val y = cy - radius * cos(degrees * PI / 180)
    }

    private fun InstrumentSurfaceGeometry.hit(point: Point) = hit(point.x, point.y)

    // ---- Hit-testing at real coordinates ----

    @Test fun gridHitTesting() {
        val grid = geometry("note-grid") // 3×3, cells 120.67×200, top row first
        assertEquals(0, grid.hit(74.0, 200.0)?.zone)
        assertEquals(4, grid.hit(195.0, 400.0)?.zone)
        assertEquals(8, grid.hit(366.0, 690.0)?.zone)
        assertEquals(7, grid.hit(140.0, 650.0)?.zone)
        assertNull("left of the play area", grid.hit(10.0, 400.0))
        assertNull("below the play area", grid.hit(195.0, 705.0))
    }

    @Test fun keysHitTestingWithOctaveBands() {
        val keys = geometry("scale-keys") // 7 keys of 51.7 points, bands in the top and bottom 28%
        assertEquals(InstrumentHit(zone = 2, octave = 0), keys.hit(143.0, 400.0))
        assertEquals(InstrumentHit(zone = 2, octave = 1), keys.hit(143.0, 120.0))
        assertEquals(InstrumentHit(zone = 2, octave = -1), keys.hit(143.0, 690.0))
        assertEquals(0, keys.hit(20.0, 400.0)?.zone)
        assertEquals(6, keys.hit(370.0, 400.0)?.zone)
    }

    @Test fun verticalStripsAreLowToHighAndRespectHands() {
        val strips = geometry("strum-ladder") // 10 strips of 60 points, bottom up; 0–3 left hand, 4–9 right
        assertEquals(0, strips.hit(195.0, 690.0)?.zone)
        assertEquals(9, strips.hit(195.0, 105.0)?.zone)
        assertEquals(3, strips.hit(195.0, 470.0)?.zone)
        assertEquals(0, strips.hit(195.0, 690.0, hand = Hand.LEFT)?.zone)
        assertNull("a chord rung belongs to the left hand", strips.hit(195.0, 690.0, hand = Hand.RIGHT))
        assertEquals(9, strips.hit(195.0, 105.0, hand = Hand.RIGHT)?.zone)
    }

    @Test fun radialHitTesting() {
        val halo = geometry("halo") // 7 wedges of 51.4°, ring 54.3–181 points round (195, 400)
        fun at(degrees: Double, radius: Double) = Point(195.0, 400.0, degrees, radius)
        assertEquals(InstrumentHit(zone = 0, octave = 0), halo.hit(at(10.0, 118.0)))
        assertEquals(InstrumentHit(zone = 0, octave = 1), halo.hit(at(10.0, 172.0)))
        assertEquals(InstrumentHit(zone = 0, octave = -1), halo.hit(at(10.0, 60.0)))
        assertEquals(1, halo.hit(at(100.0, 118.0))?.zone)
        assertEquals(3, halo.hit(at(200.0, 118.0))?.zone)
        assertEquals(6, halo.hit(at(350.0, 118.0))?.zone)
        assertNull("the centre rests", halo.hit(195.0, 400.0))
        assertNull("outside the ring", halo.hit(at(10.0, 185.0)))
    }

    @Test fun arcHitTesting() {
        val arc = geometry("rainbow-arc") // 7 wedges over −90…90°, radius 181 from (195, 700)
        fun at(degrees: Double, radius: Double) = Point(195.0, 700.0, degrees, radius)
        assertEquals(0, arc.hit(at(-80.0, 125.0))?.zone)
        assertEquals(3, arc.hit(at(0.0, 125.0))?.zone)
        assertEquals(6, arc.hit(at(85.0, 125.0))?.zone)
        assertNull("inside the arc's hole", arc.hit(at(0.0, 40.0)))
        assertNull("past the arc's start", arc.hit(at(-120.0, 125.0)))
    }

    @Test fun padsHitTesting() {
        val pads = geometry("drum-pads") // round pads inscribed in their frames
        assertEquals("crash", 0, pads.hit(108.0, 202.0)?.zone)
        assertNull("frame corner is outside the round pad", pads.hit(34.0, 126.0))
        assertEquals("kick", 4, pads.hit(108.0, 598.0)?.zone)
        assertEquals("snare", 5, pads.hit(282.0, 598.0)?.zone)
        assertNull("between pads", pads.hit(195.0, 400.0))
    }

    @Test fun orbsAreHitWhereTheyHaveMoved() {
        // Drift: orb 0 rests centred at (104.5, 205), r 54.3, drifting up to 9.05 points.
        val drift = geometry("floating-orbs")
        assertEquals(0, drift.hit(104.5, 264.0, time = 0.0)?.zone)
        assertNull("the orb has drifted down at t=0", drift.hit(104.5, 155.0, time = 0.0))
        assertNull(drift.hit(163.5, 207.4, time = 0.0))
        assertEquals("a quarter period later it has drifted right", 0, drift.hit(163.5, 207.4, time = 2.25)?.zone)

        // Pulse: orb 0 centred at (108.1, 235), r 72.4, swelling by up to 10.9 points.
        val pulse = geometry("pulse-chords")
        assertNull(pulse.hit(108.1 + 78, 235.0, time = 0.0))
        assertEquals("swollen at a quarter period", 0, pulse.hit(108.1 + 78, 235.0, time = 1.0)?.zone)
    }

    /** The geometry half of iOS `testLatchedOrbsPlayAtEveryMomentOfTheirPulse`. */
    @Test fun pulsingOrbsAreHitAtTheirAnchorAtEveryMoment() {
        val pulse = geometry("pulse-chords", left = 14.0, top = 158.0, width = 374.0, height = 542.0) // iPhone 17 Pro
        for (step in 0 until 16) {
            val time = step * 0.25
            for (zone in 0 until 4) {
                val shape = pulse.shape(zone, time)
                assertEquals("t=$time", zone, pulse.hit(shape.anchorX, shape.anchorY, time = time)?.zone)
            }
        }
    }

    /** iOS `testStarterLibraryCoversEverySurfaceAndEveryZoneIsPlayable`, the per-zone half, on both play areas. */
    @Test fun everyStarterZoneIsBigEnoughAndReachableAtItsAnchor() {
        val starters = InstrumentTestSupport.starterNames().map { InstrumentTestSupport.library(it) }.filter { it.isSurfaceInstrument }
        assertTrue(starters.size >= 10)
        for (spec in starters) {
            val layout = spec.layout!!
            assertEquals(spec.id, 2, spec.formatVersion)
            val areas = listOf(
                InstrumentSurfaceGeometry.reference(layout),
                InstrumentSurfaceGeometry(layout, 14.0, 100.0, 362.0, 600.0),
            )
            for (geometry in areas) {
                for (index in layout.zones.indices) {
                    val shape = geometry.shape(index)
                    // Every zone is big enough and reachable at its centre.
                    assertTrue(
                        "${spec.id} zone $index is ${shape.minimumSide} wide",
                        shape.minimumSide >= InstrumentSurfaceGeometry.MINIMUM_ZONE_SIDE - 0.01,
                    )
                    val hit = geometry.hit(shape.anchorX, shape.anchorY)
                    assertEquals("${spec.id} zone $index", index, hit?.zone)
                    assertEquals("${spec.id} zone $index middle band", 0, hit?.octave)
                }
            }
        }
    }

    // ---- Capacity on the reference play area ----

    @Test fun capacityIsWhatFitsAtFortyFourPoints() {
        assertEquals(340.0, InstrumentSurfaceGeometry.REFERENCE_WIDTH, 0.0)
        assertEquals(480.0, InstrumentSurfaceGeometry.REFERENCE_HEIGHT, 0.0)
        assertEquals(44.0, InstrumentSurfaceGeometry.MINIMUM_ZONE_SIDE, 0.0)
        assertEquals(0.28, InstrumentSurfaceGeometry.BAND_FRACTION, 0.0)

        fun capacity(surface: Surface) = InstrumentSurfaceGeometry.capacity(surface)
        // Keys and strips: 7 across (340 / 44), 10 up (480 / 44).
        assertEquals(7, capacity(Surface(SurfaceType.KEYS)))
        assertEquals(7, capacity(Surface(SurfaceType.STRIPS, orientation = Orientation.HORIZONTAL)))
        assertEquals(10, capacity(Surface(SurfaceType.KEYS, orientation = Orientation.VERTICAL)))
        assertEquals(10, capacity(Surface(SurfaceType.STRIPS, orientation = Orientation.VERTICAL)))
        // A grid holds its cells; without values, the defaults 3 × 4.
        assertEquals(48, capacity(Surface(SurfaceType.GRID, rows = 8, columns = 6)))
        assertEquals(12, capacity(Surface(SurfaceType.GRID)))
        // Radial: the ring's middle circumference. Defaults 0.35…1.0 of 170 → 2π·114.75 / 44 = 16.38.
        assertEquals(16, capacity(Surface(SurfaceType.RADIAL)))
        assertEquals(9, capacity(Surface(SurfaceType.RADIAL, innerRadius = 0.2, outerRadius = 0.6)))
        // Arc: the span along the ring's middle. Defaults 0.45…1.0 of 170 over 140° → 6.84.
        assertEquals(6, capacity(Surface(SurfaceType.ARC)))
        assertEquals(1, capacity(Surface(SurfaceType.ARC, innerRadius = 0.2, outerRadius = 0.6, startAngle = 0.0, endAngle = 1.0)))
        // Free surfaces are limited by the overlap rule, not here.
        assertEquals(Int.MAX_VALUE, capacity(Surface(SurfaceType.PADS)))
        assertEquals(Int.MAX_VALUE, capacity(Surface(SurfaceType.ORBS)))

        assertEquals(170.0, InstrumentSurfaceGeometry.arcRadius(340.0, 480.0), 0.0)
        assertEquals(100.0, InstrumentSurfaceGeometry.arcRadius(600.0, 100.0), 0.0)
    }

    // ---- Shapes ----

    @Test fun aRectangleOwnsItsLeftAndTopEdgesOnly() {
        val rect = ZoneShape.Rect(10.0, 20.0, 100.0, 50.0, corner = 14.0)
        assertTrue(rect.contains(10.0, 20.0))
        assertTrue(rect.contains(109.999, 69.999))
        assertFalse("the right edge belongs to the next key", rect.contains(110.0, 40.0))
        assertFalse("the bottom edge belongs to the next row", rect.contains(50.0, 70.0))
        assertFalse(ZoneShape.Rect(10.0, 20.0, 0.0, 50.0, 0.0).contains(10.0, 30.0))
        assertEquals(60.0, rect.anchorX, 0.0)
        assertEquals(45.0, rect.anchorY, 0.0)
        assertEquals(50.0, rect.minimumSide, 0.0)
        assertEquals(50.0, rect.bandedExtent, 0.0)
        assertEquals(rect, rect.bounds)
    }

    @Test fun neighbouringKeysNeverBothClaimAPoint() {
        val keys = geometry("scale-keys")
        val shapes = keys.shapes()
        val edge = (shapes[1] as ZoneShape.Rect).left
        assertFalse(shapes[0].contains(edge, 400.0))
        assertTrue(shapes[1].contains(edge, 400.0))
        assertEquals(1, keys.hit(edge, 400.0)?.zone)
    }

    @Test fun aCircleAndAWedgeIncludeTheirEdges() {
        val circle = ZoneShape.Circle(100.0, 100.0, 30.0)
        assertTrue(circle.contains(130.0, 100.0))
        assertFalse(circle.contains(130.01, 100.0))
        assertEquals(ZoneShape.Rect(70.0, 70.0, 60.0, 60.0, 0.0), circle.bounds)
        assertEquals(60.0, circle.minimumSide, 0.0)
        assertEquals(60.0, circle.bandedExtent, 0.0)

        // A quarter ring from straight up to the right.
        val wedge = ZoneShape.Wedge(0.0, 0.0, inner = 50.0, outer = 100.0, start = 0.0, end = PI / 2)
        assertTrue(wedge.contains(0.0, -50.0))
        assertTrue(wedge.contains(0.0, -100.0))
        assertTrue(wedge.contains(75.0, 0.0))
        assertFalse(wedge.contains(0.0, -49.9))
        assertFalse(wedge.contains(-1.0, -75.0))
        assertFalse(wedge.contains(1.0, 75.0))
        val bounds = wedge.bounds
        assertEquals(0.0, bounds.left, 1e-9)
        assertEquals(-100.0, bounds.top, 1e-9)
        assertEquals(100.0, bounds.width, 1e-9)
        assertEquals(100.0, bounds.height, 1e-9)
        assertEquals(50.0, wedge.bandedExtent, 0.0)
        assertEquals(50.0, wedge.minimumSide, 1e-9) // depth 50 < middle arc 75·π/2
        assertEquals(75 * sin(PI / 4), wedge.anchorX, 1e-9)
        assertEquals(-75 * cos(PI / 4), wedge.anchorY, 1e-9)
        assertEquals(wedge, wedge.expanded(10.0))
    }

    @Test fun aWedgeThatSweepsPastAQuarterIncludesItInItsBounds() {
        // From 10 o'clock to 2 o'clock: the top of the ring is the highest point.
        val wedge = ZoneShape.Wedge(0.0, 0.0, inner = 50.0, outer = 100.0, start = -PI / 3, end = PI / 3)
        assertEquals(-100.0, wedge.bounds.top, 1e-9)
        assertEquals(-100 * sin(PI / 3), wedge.bounds.left, 1e-9)
        assertEquals(-50 * cos(PI / 3), wedge.bounds.bottom, 1e-9)
    }

    @Test fun anglesAreClockwiseFromStraightUp() {
        assertEquals(0.0, ZoneShape.angle(0.0, -1.0), 1e-12)
        assertEquals(PI / 2, ZoneShape.angle(1.0, 0.0), 1e-12)
        assertEquals(PI, ZoneShape.angle(0.0, 1.0), 1e-12)
        assertEquals(-PI / 2, ZoneShape.angle(-1.0, 0.0), 1e-12)
        assertEquals(3 * PI / 2, ZoneShape.angleOffset(-PI / 2, 0.0), 1e-12)
        assertEquals(PI / 2, ZoneShape.angleOffset(0.0, -PI / 2), 1e-12)
        assertEquals(0.0, ZoneShape.angleOffset(2 * PI, 0.0), 1e-12)
        assertEquals(100.0, ZoneShape.pointX(100.0, 50.0, 0.0), 1e-12)
        assertEquals(50.0, ZoneShape.pointY(100.0, 50.0, 0.0), 1e-12)
        assertEquals(150.0, ZoneShape.pointX(100.0, 50.0, PI / 2), 1e-12)
    }

    @Test fun octaveBandsAreTheTopAndBottomTwentyEightPercent() {
        val rect = ZoneShape.Rect(0.0, 0.0, 50.0, 100.0, 0.0)
        assertEquals(1, rect.octaveBand(25.0, 0.0))
        assertEquals(1, rect.octaveBand(25.0, 28.0))
        assertEquals(0, rect.octaveBand(25.0, 28.1))
        assertEquals(0, rect.octaveBand(25.0, 72.0))
        assertEquals(-1, rect.octaveBand(25.0, 72.1))
        // A circle bands by its bounding box.
        val circle = ZoneShape.Circle(50.0, 50.0, 50.0)
        assertEquals(1, circle.octaveBand(50.0, 10.0))
        assertEquals(0, circle.octaveBand(50.0, 50.0))
        assertEquals(-1, circle.octaveBand(50.0, 90.0))
        // A wedge bands by depth: the rim is up, the hub side is down.
        val wedge = ZoneShape.Wedge(0.0, 0.0, inner = 50.0, outer = 150.0, start = 0.0, end = PI)
        assertEquals(-1, wedge.octaveBand(60.0, 0.0))
        assertEquals(0, wedge.octaveBand(100.0, 0.0))
        assertEquals(1, wedge.octaveBand(122.0, 0.0))
        // No height: the middle band.
        assertEquals(0, ZoneShape.Rect(0.0, 0.0, 50.0, 0.0, 0.0).octaveBand(10.0, 0.0))
    }

    @Test fun valueRunsLeftToRightAndBottomToTop() {
        val rect = ZoneShape.Rect(100.0, 200.0, 200.0, 100.0, 0.0)
        assertEquals(0.0, rect.value(100.0, 250.0, InstrumentLayout.Axis.X), 0.0)
        assertEquals(0.25, rect.value(150.0, 250.0, InstrumentLayout.Axis.X), 1e-12)
        assertEquals(1.0, rect.value(900.0, 250.0, InstrumentLayout.Axis.X), 0.0)
        assertEquals(0.0, rect.value(150.0, 300.0, InstrumentLayout.Axis.Y), 0.0)
        assertEquals(0.75, rect.value(150.0, 225.0, InstrumentLayout.Axis.Y), 1e-12)
        assertEquals(1.0, rect.value(150.0, -40.0, InstrumentLayout.Axis.Y), 0.0)
        assertEquals(0.5, ZoneShape.Rect(0.0, 0.0, 0.0, 0.0, 0.0).value(3.0, 3.0, InstrumentLayout.Axis.X), 0.0)
    }

    @Test fun overlapIgnoresTouchingEdges() {
        fun rect(left: Double, top: Double) = ZoneShape.Rect(left, top, 100.0, 100.0, 0.0)
        assertTrue(rect(0.0, 0.0).overlaps(rect(50.0, 50.0)))
        assertFalse("touching edges", rect(0.0, 0.0).overlaps(rect(100.0, 0.0)))
        assertFalse("half a point is within tolerance", rect(0.0, 0.0).overlaps(rect(99.5, 0.0)))
        assertTrue(rect(0.0, 0.0).overlaps(rect(99.4, 0.0)))
        assertFalse(rect(0.0, 0.0).overlaps(rect(300.0, 0.0)))

        val circle = ZoneShape.Circle(50.0, 50.0, 50.0)
        assertFalse("touching circles", circle.overlaps(ZoneShape.Circle(150.0, 50.0, 50.0)))
        assertTrue(circle.overlaps(ZoneShape.Circle(149.0, 50.0, 50.0)))
        // A circle and a rectangle, either way round.
        assertTrue(circle.overlaps(rect(90.0, 0.0)))
        assertTrue(rect(90.0, 0.0).overlaps(circle))
        assertFalse("the frame corners of a round pad are free", ZoneShape.Circle(50.0, 50.0, 50.0).overlaps(rect(90.0, 90.0)))
        assertFalse(rect(100.0, 0.0).overlaps(circle))
    }

    @Test fun growingAShapeKeepsItsCentre() {
        assertEquals(ZoneShape.Rect(-5.0, 5.0, 110.0, 60.0, 14.0), ZoneShape.Rect(0.0, 10.0, 100.0, 50.0, 14.0).expanded(5.0))
        assertEquals(ZoneShape.Circle(10.0, 10.0, 25.0), ZoneShape.Circle(10.0, 10.0, 20.0).expanded(5.0))
    }

    // ---- Orbs ----

    private fun orbs(motion: Motion, amount: Double, period: Double = 8.0, vararg frames: Frame) = InstrumentLayout(
        surface = Surface(SurfaceType.ORBS, motion = motion, amount = amount, period = period),
        zones = frames.map { Zone(Role.NOTE, degree = 0, frame = it) },
    )

    @Test fun driftingOrbsMoveAndPulsingOrbsSwell() {
        val frame = Frame(0.25, 0.25, 0.5, 0.25)
        val drift = InstrumentSurfaceGeometry(orbs(Motion.DRIFT, 0.05, 8.0, frame), 0.0, 0.0, 400.0, 800.0)
        // Reach = 0.05 × the shorter side = 20. Orb 0 at t=0: phase 0 → no x drift, full y drift.
        assertEquals(OrbMotion(0.0, 20.0, 0.0), drift.orbMotion(0, 0.0))
        val quarter = drift.orbMotion(0, 2.0) // a quarter period: phase π/2
        assertEquals(20.0, quarter.offsetX, 1e-9)
        assertEquals(20 * cos(PI / 2 * 0.83), quarter.offsetY, 1e-9)
        // An orb is the circle inscribed in its frame, wherever the frame has drifted.
        assertEquals(ZoneShape.Circle(200.0, 320.0, 100.0), drift.shape(0, 0.0))
        // Each orb starts 2.399 radians further round.
        assertEquals(20 * sin(2.399), drift.orbMotion(1, 0.0).offsetX, 1e-9)

        val pulse = InstrumentSurfaceGeometry(orbs(Motion.PULSE, 0.05, 8.0, frame), 0.0, 0.0, 400.0, 800.0)
        assertEquals(OrbMotion(0.0, 0.0, 0.0), pulse.orbMotion(0, 0.0))
        assertEquals(20.0, pulse.orbMotion(0, 2.0).swell, 1e-9)
        assertEquals(120.0, (pulse.shape(0, 2.0) as ZoneShape.Circle).radius, 1e-9)
        assertEquals(80.0, (pulse.shape(0, 6.0) as ZoneShape.Circle).radius, 1e-9)

        // A period under half a second is read as half a second.
        val fast = InstrumentSurfaceGeometry(orbs(Motion.PULSE, 0.05, 0.1, frame), 0.0, 0.0, 400.0, 800.0)
        assertEquals(20.0, fast.orbMotion(0, 0.125).swell, 1e-9)
    }

    @Test fun anOrbsEnvelopeCoversEverywhereItCanReach() {
        val frame = Frame(0.25, 0.25, 0.5, 0.25)
        val drift = InstrumentSurfaceGeometry(orbs(Motion.DRIFT, 0.05, 8.0, frame), 0.0, 0.0, 400.0, 800.0)
        // Resting circle r 100 at (200, 300), grown by the drift's diagonal reach (20 × 1.415).
        assertEquals(ZoneShape.Circle(200.0, 300.0, 100 + 20 * 1.415), drift.envelope(0))
        val pulse = InstrumentSurfaceGeometry(orbs(Motion.PULSE, 0.05, 8.0, frame), 0.0, 0.0, 400.0, 800.0)
        assertEquals(ZoneShape.Circle(200.0, 300.0, 120.0), pulse.envelope(0))
        // The banded extent is the resting size, whatever the moment.
        assertEquals(200.0, pulse.bandedExtent(0), 1e-9)
        assertEquals(0.0, pulse.bandedExtent(5), 0.0)

        // Other surfaces: the envelope is the shape.
        val grid = geometry("note-grid")
        assertEquals(grid.shape(3), grid.envelope(3))
    }

    @Test fun aRoundedOrbKeepsItsFrameAndASquareStyleHasSmallCorners() {
        val layout = InstrumentLayout(
            surface = Surface(SurfaceType.PADS),
            zones = listOf(
                Zone(Role.NOTE, degree = 0, frame = Frame(0.0, 0.0, 0.5, 0.5)),
                Zone(Role.NOTE, degree = 1, frame = Frame(0.5, 0.5, 0.5, 0.25), shape = PadShape.ROUND),
            ),
            visuals = InstrumentLayout.Visuals(shape = InstrumentLayout.Shape.SQUARE),
        )
        val geometry = InstrumentSurfaceGeometry(layout, 10.0, 20.0, 200.0, 400.0)
        assertEquals(ZoneShape.Rect(10.0, 20.0, 100.0, 200.0, corner = 4.0), geometry.shape(0))
        assertEquals(ZoneShape.Circle(160.0, 270.0, 50.0), geometry.shape(1))
        // A round style makes pads without their own shape round, and grid cells circles.
        val round = layout.copy(visuals = InstrumentLayout.Visuals(shape = InstrumentLayout.Shape.ROUND))
        assertEquals(ZoneShape.Circle(60.0, 120.0, 50.0), InstrumentSurfaceGeometry(round, 10.0, 20.0, 200.0, 400.0).shape(0))
        val cells = InstrumentLayout(
            Surface(SurfaceType.GRID, rows = 2, columns = 2), List(4) { Zone(Role.NOTE, degree = it) },
            visuals = InstrumentLayout.Visuals(shape = InstrumentLayout.Shape.ROUND),
        )
        assertEquals(ZoneShape.Circle(150.0, 300.0, 50.0), InstrumentSurfaceGeometry(cells, 0.0, 0.0, 200.0, 400.0).shape(3))
    }

    @Test fun laterZonesAreOnTop() {
        // Two pads that share area (the loader would refuse them): the later one takes the touch.
        val layout = InstrumentLayout(
            Surface(SurfaceType.PADS),
            listOf(
                Zone(Role.NOTE, degree = 0, frame = Frame(0.0, 0.0, 0.6, 0.6), shape = PadShape.ROUNDED),
                Zone(Role.NOTE, degree = 1, frame = Frame(0.4, 0.4, 0.6, 0.6), shape = PadShape.ROUNDED),
            ),
        )
        val geometry = InstrumentSurfaceGeometry(layout, 0.0, 0.0, 100.0, 100.0)
        assertEquals(1, geometry.hit(50.0, 50.0)?.zone)
        assertEquals(0, geometry.hit(20.0, 20.0)?.zone)
        assertTrue(geometry.hasOverlappingZones())
    }
}
