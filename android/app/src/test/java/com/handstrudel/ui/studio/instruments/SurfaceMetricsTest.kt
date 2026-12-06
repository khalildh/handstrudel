package com.handstrudel.ui.studio.instruments

import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.instruments.InstrumentLayout.Role
import com.handstrudel.instruments.InstrumentLayout.Zone
import com.handstrudel.instruments.InstrumentTestSupport
import com.handstrudel.instruments.ZoneShape
import com.handstrudel.instruments.surface.InstrumentMusicContext
import com.handstrudel.instruments.surface.InstrumentSurfacePlayer
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import com.handstrudel.models.ScaleSelection
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

// Owner: surfaces. The numbers of `iOS/Views/InstrumentSurfaceView.swift` as `SurfaceMetrics`,
// and the touch ids of `InstrumentTouchView`.
class SurfaceMetricsTest {
    @Test
    fun playRectInsetsTheStage() {
        // iOS: bounds.inset(top: safeTop + 96, left: 14, bottom: safeBottom + 140, right: 14)
        assertEquals(
            InstrumentSurfacePlayer.PlayRect(14.0, 120.0, 362.0, 844.0 - 120.0 - 174.0),
            SurfaceMetrics.playRect(390.0, 844.0, safeTop = 24.0, safeBottom = 34.0),
        )
        val tiny = SurfaceMetrics.playRect(20.0, 100.0, 0.0, 0.0)
        assertEquals(0.0, tiny.width, 0.0)
        assertEquals(0.0, tiny.height, 0.0)
    }

    @Test
    fun onlyOrbsParticlesAndRippleAnimate() {
        val keys = InstrumentTestSupport.library("scale-keys").layout!! // glow
        assertFalse(SurfaceMetrics.animates(keys))
        assertTrue(SurfaceMetrics.animates(keys.copy(visuals = keys.visuals.copy(effect = InstrumentLayout.Effect.RIPPLE))))
        assertTrue(SurfaceMetrics.animates(keys.copy(visuals = keys.visuals.copy(effect = InstrumentLayout.Effect.PARTICLES))))
        assertFalse(SurfaceMetrics.animates(keys.copy(visuals = keys.visuals.copy(effect = InstrumentLayout.Effect.NONE))))
        assertTrue(SurfaceMetrics.animates(InstrumentTestSupport.library("floating-orbs").layout!!))
    }

    @Test
    fun zonesAreDrawnInset() {
        assertEquals(ZoneShape.Rect(13.0, 23.0, 94.0, 44.0, 14.0), SurfaceMetrics.drawn(ZoneShape.Rect(10.0, 20.0, 100.0, 50.0, 14.0)))
        // A thin rectangle loses at most a quarter of a side; the corner never passes half the side.
        assertEquals(ZoneShape.Rect(11.0, 21.0, 2.0, 2.0, 1.0), SurfaceMetrics.drawn(ZoneShape.Rect(10.0, 20.0, 4.0, 4.0, 14.0)))
        assertEquals(ZoneShape.Circle(5.0, 5.0, 17.0), SurfaceMetrics.drawn(ZoneShape.Circle(5.0, 5.0, 20.0)))
        assertEquals(ZoneShape.Circle(5.0, 5.0, 1.0), SurfaceMetrics.drawn(ZoneShape.Circle(5.0, 5.0, 2.0)))
        val wedge = SurfaceMetrics.drawn(ZoneShape.Wedge(0.0, 0.0, 50.0, 150.0, 0.0, PI / 2)) as ZoneShape.Wedge
        assertEquals(53.0, wedge.inner, 1e-12)
        assertEquals(147.0, wedge.outer, 1e-12)
        assertEquals(3.0 / 150.0, wedge.start, 1e-12)
        assertEquals(PI / 2 - 3.0 / 150.0, wedge.end, 1e-12)
    }

    @Test
    fun strokeFillAndLabelNumbers() {
        assertEquals(0.78f, SurfaceMetrics.fillAlpha(true))
        assertEquals(0.30f, SurfaceMetrics.fillAlpha(false))
        assertEquals(1f, SurfaceMetrics.strokeAlpha(true))
        assertEquals(0.7f, SurfaceMetrics.strokeAlpha(false))
        assertEquals(4.0, SurfaceMetrics.strokeWidth(active = true, latched = true), 0.0)
        assertEquals(2.5, SurfaceMetrics.strokeWidth(active = true, latched = false), 0.0)
        assertEquals(1.5, SurfaceMetrics.strokeWidth(active = false, latched = false), 0.0)
        assertEquals(listOf(6.0, 4.0), SurfaceMetrics.LATCH_DASH)
        assertEquals(18.0, SurfaceMetrics.GLOW_RADIUS, 0.0)
        assertEquals(11.0, SurfaceMetrics.labelSize(20.0), 0.0)
        assertEquals(14.0, SurfaceMetrics.labelSize(50.0), 1e-12)
        assertEquals(20.0, SurfaceMetrics.labelSize(200.0), 0.0)
    }

    @Test
    fun canvasAnglesStartAtThreeOClock() {
        assertEquals(-90f, SurfaceMetrics.canvasDegrees(0.0), 1e-4f)
        assertEquals(0f, SurfaceMetrics.canvasDegrees(PI / 2), 1e-4f)
        val (x, y) = SurfaceMetrics.wedgePoint(10.0, 10.0, 5.0, PI / 2)
        assertEquals(15.0, x, 1e-12)
        assertEquals(10.0, y, 1e-12)
    }

    @Test
    fun octaveBandLinesSitAtTheBandFraction() {
        val lines = SurfaceMetrics.bandLines(ZoneShape.Rect(0.0, 0.0, 100.0, 100.0, 0.0))
        val expected = listOf(8.0, 28.0, 92.0, 28.0, 8.0, 72.0, 92.0, 72.0)
        val actual = lines.flatMap { listOf(it.x1, it.y1, it.x2, it.y2) }
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (e, a) -> assertEquals(e, a, 1e-9) }
        val (inner, outer) = SurfaceMetrics.bandRadii(ZoneShape.Wedge(0.0, 0.0, 50.0, 150.0, 0.0, 1.0))
        assertEquals(78.0, inner, 1e-9)
        assertEquals(122.0, outer, 1e-9)
    }

    @Test
    fun rippleAndParticles() {
        val start = SurfaceMetrics.ripple(time = 2.0, since = 2.0, minimumSide = 100.0)
        assertEquals(10.0, start.radius, 1e-9)
        assertEquals(1f, start.alpha)
        val half = SurfaceMetrics.ripple(time = 2.55 + 1.1, since = 2.0, minimumSide = 100.0)
        assertEquals(10.0 + 0.5 * 70.0, half.radius, 1e-9)
        assertEquals(0.5f, half.alpha, 1e-6f)

        val first = SurfaceMetrics.particle(0, time = 1.0, since = 1.0, minimumSide = 100.0)
        assertEquals(0.0, first.dx, 1e-12)
        assertEquals(6.0, first.size, 1e-12)
        assertEquals(1f, first.alpha)
        val later = SurfaceMetrics.particle(1, time = 0.0, since = 0.0, minimumSide = 100.0)
        val seed = 0.618
        val angle = seed * 2 * PI * 1.7
        assertEquals(seed * 60 * kotlin.math.cos(angle), later.dx, 1e-9)
        assertEquals(seed * 60 * kotlin.math.sin(angle), later.dy, 1e-9)
        assertEquals(3 + 3 * (1 - seed), later.size, 1e-9)
    }

    @Test
    fun expressionHintRunsAlongTheAxis() {
        val wide = ZoneShape.Rect(0.0, 0.0, 200.0, 50.0, 0.0)
        assertEquals(SurfaceMetrics.Segment(12.0, 38.0, 188.0, 38.0), SurfaceMetrics.expressionHint(Zone(Role.EXPRESSION), wide))
        assertEquals(
            SurfaceMetrics.Segment(188.0, 38.0, 188.0, 12.0),
            SurfaceMetrics.expressionHint(Zone(Role.EXPRESSION, axis = InstrumentLayout.Axis.Y), wide),
        )
        val tall = ZoneShape.Rect(0.0, 0.0, 50.0, 200.0, 0.0)
        assertEquals(InstrumentLayout.Axis.Y, SurfaceMetrics.expressionAxis(Zone(Role.EXPRESSION), tall))
    }

    @Test
    fun accessibility() {
        assertEquals("surface-zone-3", SurfaceMetrics.zoneTag(3))
        assertEquals(44.0, SurfaceMetrics.accessibilitySide(100.0), 0.0)
        assertEquals(30.0, SurfaceMetrics.accessibilitySide(50.0), 1e-12)
        val context = InstrumentMusicContext(MusicKey.C, ScaleSelection.BuiltIn(Scale.MAJOR), listOf(0, 4, 5, 3))
        assertEquals("Gmaj", SurfaceMetrics.accessibilityLabel(Zone(Role.CHORD, slot = 1), null, context))
        assertEquals("Kick", SurfaceMetrics.accessibilityLabel(Zone(Role.DRUM), null, context))
        // An empty custom label falls back to the role.
        assertEquals("note", SurfaceMetrics.accessibilityLabel(Zone(Role.NOTE, label = ""), null, context))
        assertEquals(320L, SurfaceMetrics.TAP_MILLIS)
    }

    @Test
    fun touchIdsCountUpForTheLifeOfTheView() {
        val touches = SurfaceTouches()
        assertEquals("touch1", touches.began(10))
        assertEquals("touch2", touches.began(11))
        assertEquals("touch1", touches.id(10))
        assertEquals("touch1", touches.ended(10))
        assertNull(touches.ended(10))
        assertEquals("touch3", touches.began(10))
        assertEquals("touch4", touches.newId())
        assertEquals(listOf("touch2", "touch3"), touches.liftAll())
        assertTrue(touches.liftAll().isEmpty())
    }
    @Test
    fun aFingerBeginsOnlyWhenItLandsAndMovesUntilItLifts() {
        val touches = SurfaceTouches()
        assertEquals(SurfaceTouches.Call.Begin("touch1", 10.0, 20.0), touches.route(7, pressed = true, changedToDown = true, x = 10.0, y = 20.0))
        assertEquals(SurfaceTouches.Call.Move("touch1", 12.0, 22.0), touches.route(7, pressed = true, changedToDown = false, x = 12.0, y = 22.0))
        // A repeated down for a pointer that is already a contact moves it; it never begins twice.
        assertEquals(SurfaceTouches.Call.Move("touch1", 13.0, 23.0), touches.route(7, pressed = true, changedToDown = true, x = 13.0, y = 23.0))
        assertEquals(SurfaceTouches.Call.End("touch1"), touches.route(7, pressed = false, changedToDown = false, x = 13.0, y = 23.0))
        // A second lift (or a cancel after the lift) ends nothing.
        assertNull(touches.route(7, pressed = false, changedToDown = false, x = 0.0, y = 0.0))
        // The same pointer id landing again is a new contact.
        assertEquals(SurfaceTouches.Call.Begin("touch2", 1.0, 1.0), touches.route(7, pressed = true, changedToDown = true, x = 1.0, y = 1.0))
    }

    @Test
    fun aFingerThatLandedWhilePlayWasOffNeverPlays() {
        val touches = SurfaceTouches()
        // iOS `touchesMoved` skips touches it never began.
        assertNull(touches.route(3, pressed = true, changedToDown = false, x = 5.0, y = 5.0))
        assertNull(touches.route(3, pressed = false, changedToDown = false, x = 5.0, y = 5.0))
        assertTrue(touches.liftAllCalls().isEmpty())
    }

    @Test
    fun twoFingersAreTwoContactsAndLiftAllEndsTheRest() {
        val touches = SurfaceTouches()
        assertEquals(SurfaceTouches.Call.Begin("touch1", 1.0, 1.0), touches.route(1, true, true, 1.0, 1.0))
        assertEquals(SurfaceTouches.Call.Begin("touch2", 2.0, 2.0), touches.route(2, true, true, 2.0, 2.0))
        assertEquals(SurfaceTouches.Call.Move("touch2", 3.0, 3.0), touches.route(2, true, false, 3.0, 3.0))
        assertEquals(SurfaceTouches.Call.Move("touch1", 4.0, 4.0), touches.route(1, true, false, 4.0, 4.0))
        assertEquals(SurfaceTouches.Call.End("touch1"), touches.route(1, false, false, 4.0, 4.0))
        assertEquals(SurfaceTouches.Call.Begin("touch3", 5.0, 5.0), touches.route(3, true, true, 5.0, 5.0))
        assertEquals(listOf(SurfaceTouches.Call.End("touch2"), SurfaceTouches.Call.End("touch3")), touches.liftAllCalls())
        assertTrue(touches.liftAllCalls().isEmpty())
        // After liftAll a finger still down is unknown: it moves nothing until it lands again.
        assertNull(touches.route(2, true, false, 6.0, 6.0))
    }

    @Test
    fun labelFontSizeIgnoresTheSystemFontScale() {
        for (fontScale in listOf(1f, 1.3f, 2f)) {
            val density = Density(density = 2.75f, fontScale = fontScale)
            for (side in listOf(10.0, 50.0, 100.0)) {
                val size = SurfaceMetrics.labelFontSize(side, density)
                val dp = with(density) { size.toDp().value }
                assertEquals("side $side at font scale $fontScale", SurfaceMetrics.labelSize(side), dp.toDouble(), 0.05)
            }
        }
        assertEquals(20f, SurfaceMetrics.labelFontSize(100.0, Density(3f, 1f)).value, 1e-4f)
    }
}
