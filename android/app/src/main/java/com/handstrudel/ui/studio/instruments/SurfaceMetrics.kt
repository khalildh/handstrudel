package com.handstrudel.ui.studio.instruments

import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.instruments.InstrumentSurfaceGeometry
import com.handstrudel.instruments.ZoneShape
import com.handstrudel.instruments.surface.InstrumentMusic
import com.handstrudel.instruments.surface.InstrumentMusicContext
import com.handstrudel.instruments.surface.InstrumentSurfacePlayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// Owner: surfaces (docs/android-1.0.3-parity.md 1.2 "Rendering"). The numbers of
// `iOS/Views/InstrumentSurfaceView.swift`, kept apart from the composable so they are tested on
// the JVM (`SurfaceMetricsTest`): no Compose types, everything in dp as `Double`.

/** Where and how big the renderer draws things. `InstrumentSurfaceView` turns these into pixels. */
object SurfaceMetrics {
    // ---- Play area ----

    /** Below the studio's top bar and its status line ("Camera off"). */
    const val TOP_INSET = 96.0
    const val SIDE_INSET = 14.0
    /** Above the bottom controls. */
    const val BOTTOM_INSET = 140.0

    /**
     * iOS `InstrumentTouchView.playRect(bounds:safeArea:)`: the stage minus the studio's top
     * bar, its status line and the bottom controls. [safeTop] and [safeBottom] are the status
     * and navigation bar heights. A stage too small for the insets has an empty play area.
     */
    fun playRect(stageWidth: Double, stageHeight: Double, safeTop: Double, safeBottom: Double): InstrumentSurfacePlayer.PlayRect {
        val top = safeTop + TOP_INSET
        return InstrumentSurfacePlayer.PlayRect(
            left = SIDE_INSET,
            top = top,
            width = max(0.0, stageWidth - SIDE_INSET * 2),
            height = max(0.0, stageHeight - top - (safeBottom + BOTTOM_INSET)),
        )
    }

    /** iOS `animates(_:)`: only orbs and the two moving effects need a frame clock. */
    fun animates(layout: InstrumentLayout): Boolean =
        layout.surface.type == InstrumentLayout.SurfaceType.ORBS ||
            layout.visuals.effect == InstrumentLayout.Effect.PARTICLES ||
            layout.visuals.effect == InstrumentLayout.Effect.RIPPLE

    // ---- Zones ----

    /** Zones are drawn this much smaller than they are hit, so neighbours show a gap. */
    const val PATH_INSET = 3.0

    const val FILL_ALPHA_ACTIVE = 0.78f
    const val FILL_ALPHA_IDLE = 0.30f
    const val STROKE_ALPHA_ACTIVE = 1f
    const val STROKE_ALPHA_IDLE = 0.7f

    /** The glow under an active zone when the effect is `glow`. */
    const val GLOW_RADIUS = 18.0
    const val GLOW_SHADOW_ALPHA = 0.9f
    const val GLOW_FILL_ALPHA = 0.7f

    /** A latched zone's outline is dashed: 6 on, 4 off. */
    val LATCH_DASH = listOf(6.0, 4.0)

    /**
     * iOS `path(for:inset:)`: the shape a zone is drawn as. A rectangle never loses more than a
     * quarter of a side to the inset and its corners stay round at most; a wedge also loses the
     * inset along its two straight edges (as an angle at the outer rim).
     */
    fun drawn(shape: ZoneShape, inset: Double = PATH_INSET): ZoneShape = when (shape) {
        is ZoneShape.Rect -> {
            val dx = min(inset, shape.width / 4)
            val dy = min(inset, shape.height / 4)
            val width = shape.width - dx * 2
            val height = shape.height - dy * 2
            ZoneShape.Rect(shape.left + dx, shape.top + dy, width, height, min(shape.corner, min(width, height) / 2))
        }
        is ZoneShape.Circle -> ZoneShape.Circle(shape.cx, shape.cy, max(1.0, shape.radius - inset))
        is ZoneShape.Wedge -> {
            val angle = inset / max(1.0, shape.outer)
            ZoneShape.Wedge(
                shape.cx, shape.cy,
                inner = max(0.0, shape.inner + inset), outer = shape.outer - inset,
                start = shape.start + angle, end = shape.end - angle,
            )
        }
    }

    fun fillAlpha(active: Boolean): Float = if (active) FILL_ALPHA_ACTIVE else FILL_ALPHA_IDLE
    fun strokeAlpha(active: Boolean): Float = if (active) STROKE_ALPHA_ACTIVE else STROKE_ALPHA_IDLE
    fun strokeWidth(active: Boolean, latched: Boolean): Double = if (latched) 4.0 else if (active) 2.5 else 1.5

    /** The label's font size: a share of the zone's smaller side, between 11 and 20. */
    fun labelSize(minimumSide: Double): Double = min(20.0, max(11.0, minimumSide * 0.28))

    /**
     * [labelSize] as a font size that ignores the system font scale: iOS draws zone labels at a
     * fixed point size (`.font(.system(size:))`, no Dynamic Type), so the label keeps fitting
     * small zones at any font scale.
     */
    fun labelFontSize(minimumSide: Double, density: Density): TextUnit =
        with(density) { labelSize(minimumSide).toFloat().dp.toSp() }

    /** A point at [radius] from the centre, [angle] radians clockwise from straight up (iOS `ZoneShape.point`). */
    fun wedgePoint(cx: Double, cy: Double, radius: Double, angle: Double): Pair<Double, Double> =
        cx + radius * sin(angle) to cy - radius * cos(angle)

    /** A `ZoneShape` angle (radians, clockwise from up) as a canvas angle (degrees, clockwise from +x). */
    fun canvasDegrees(angle: Double): Float = Math.toDegrees(angle - PI / 2).toFloat()

    // ---- Octave bands ----

    data class Segment(val x1: Double, val y1: Double, val x2: Double, val y2: Double)

    const val BAND_LINE_ALPHA = 0.35f
    /** Band lines are dashed: 3 on, 4 off. */
    val BAND_DASH = listOf(3.0, 4.0)
    /** How far a wedge's band arcs stop short of its straight edges, in radians. */
    const val BAND_ARC_MARGIN = 0.03

    /** A rectangle's or circle's two band lines: the top band's lower edge, then the bottom band's upper edge. */
    fun bandLines(bounds: ZoneShape.Rect): List<Segment> {
        val fraction = InstrumentSurfaceGeometry.BAND_FRACTION
        val right = bounds.left + bounds.width
        val bottom = bounds.top + bounds.height
        return listOf(bounds.top + bounds.height * fraction, bottom - bounds.height * fraction).map { y ->
            Segment(bounds.left + 8, y, right - 8, y)
        }
    }

    /** A wedge's two band arcs: the inner band's outer edge, then the outer band's inner edge. */
    fun bandRadii(wedge: ZoneShape.Wedge): Pair<Double, Double> {
        val depth = (wedge.outer - wedge.inner) * InstrumentSurfaceGeometry.BAND_FRACTION
        return wedge.inner + depth to wedge.outer - depth
    }

    // ---- Effects ----

    data class Ring(val radius: Double, val alpha: Float)

    /** Seconds one ripple takes to leave the zone. */
    const val RIPPLE_PERIOD = 1.1
    const val RIPPLE_WIDTH = 3.0

    /** iOS `drawRipple`: a ring that grows from the anchor and fades, again and again while the zone is lit. */
    fun ripple(time: Double, since: Double, minimumSide: Double): Ring {
        val progress = (time - since) % RIPPLE_PERIOD / RIPPLE_PERIOD
        return Ring(10 + progress * minimumSide * 0.7, (1 - progress).toFloat())
    }

    data class Particle(val dx: Double, val dy: Double, val size: Double, val alpha: Float)

    const val PARTICLE_COUNT = 10

    /** iOS `drawParticles`: particle [index] of [PARTICLE_COUNT], as an offset from the anchor. */
    fun particle(index: Int, time: Double, since: Double, minimumSide: Double): Particle {
        val seed = index * 0.618
        val life = ((time - since) * 0.9 + seed) % 1.0
        val angle = seed * 2 * PI * 1.7 + since
        val distance = life * (minimumSide * 0.6)
        return Particle(distance * cos(angle), distance * sin(angle), 3 + 3 * (1 - life), (1 - life).toFloat())
    }

    // ---- Expression zones ----

    const val EXPRESSION_HINT_ALPHA = 0.45f
    /** The hint is a dotted line: 2 on, 5 off, round caps. */
    val EXPRESSION_HINT_DASH = listOf(2.0, 5.0)

    /** The axis an expression zone reads: the one it names, else its longer side. */
    fun expressionAxis(zone: InstrumentLayout.Zone, bounds: ZoneShape.Rect): InstrumentLayout.Axis =
        zone.axis ?: if (bounds.width >= bounds.height) InstrumentLayout.Axis.X else InstrumentLayout.Axis.Y

    /**
     * iOS `drawExpressionHint`: a line along the axis the zone reads, from its low end to its
     * high end: left to right along the bottom, or bottom to top along the right edge.
     */
    fun expressionHint(zone: InstrumentLayout.Zone, bounds: ZoneShape.Rect): Segment {
        val right = bounds.left + bounds.width
        val bottom = bounds.top + bounds.height
        return if (expressionAxis(zone, bounds) == InstrumentLayout.Axis.X) {
            Segment(bounds.left + 12, bottom - 12, right - 12, bottom - 12)
        } else {
            Segment(right - 12, bottom - 12, right - 12, bounds.top + 12)
        }
    }

    // ---- Hand cursors ----

    const val CURSOR_RADIUS = 14.0
    const val CURSOR_WIDTH = 2.5
    const val CURSOR_ALPHA = 0.9f

    // ---- Accessibility ----

    /** iOS `surface-zone-<index>`. */
    fun zoneTag(index: Int): String = "surface-zone-$index"

    /** The side of a zone's accessibility node: a square at the anchor, at most 44. */
    fun accessibilitySide(minimumSide: Double): Double = min(44.0, minimumSide * 0.6)

    /** What a screen reader calls the zone: its note or chord name, else its role. */
    fun accessibilityLabel(zone: InstrumentLayout.Zone, heldChordDegree: Int?, context: InstrumentMusicContext): String =
        InstrumentMusic.label(zone, InstrumentLayout.Labels.NOTES, heldChordDegree, context).ifEmpty { zone.role.raw }

    /** How long an accessibility tap holds a zone, in milliseconds (the wheel overlays' preview length). */
    const val TAP_MILLIS = 320L
}

/**
 * The fingers on the surface. iOS `InstrumentTouchView.touchIDs` and `nextTouch`: every finger
 * that lands gets the next contact id, "touch1", "touch2", and so on, for as long as the view
 * lives.
 */
class SurfaceTouches {
    private var next = 0
    private val ids = LinkedHashMap<Long, String>()

    /** A finger landed: its new contact id. */
    fun began(pointer: Long): String = newId().also { ids[pointer] = it }

    /** The contact id of a finger that is down, or null. */
    fun id(pointer: Long): String? = ids[pointer]

    /** A finger lifted: the contact to end, or null when it never began here. */
    fun ended(pointer: Long): String? = ids.remove(pointer)

    /** iOS `liftAll()`: every contact to end. */
    fun liftAll(): List<String> = ids.values.toList().also { ids.clear() }

    /** A contact id for a tap that is not a finger (an accessibility click). */
    fun newId(): String {
        next += 1
        return "touch$next"
    }

    /** What one pointer change does to the player. */
    sealed interface Call {
        data class Begin(val id: String, val x: Double, val y: Double) : Call
        data class Move(val id: String, val x: Double, val y: Double) : Call
        data class End(val id: String) : Call
    }

    /**
     * The touch layer's rule for one pointer change, in play coordinates (iOS `touchesBegan`,
     * `touchesMoved`, `touchesEnded`/`touchesCancelled`). A finger begins a contact only when it
     * lands ([changedToDown]); a pressed finger that is already a contact moves it; a pressed
     * finger that is not one (it landed while play was off) does nothing, as iOS ignores
     * moves of touches it never began; a lifted or cancelled finger ends its contact.
     */
    fun route(pointer: Long, pressed: Boolean, changedToDown: Boolean, x: Double, y: Double): Call? {
        if (!pressed) return ended(pointer)?.let { Call.End(it) }
        id(pointer)?.let { return Call.Move(it, x, y) }
        return if (changedToDown) Call.Begin(began(pointer), x, y) else null
    }

    /** iOS `liftAll()` as calls: every contact ends (the layer was disabled or went away). */
    fun liftAllCalls(): List<Call> = liftAll().map { Call.End(it) }
}

/** Applies a [SurfaceTouches.Call] to the player. */
fun InstrumentSurfacePlayer.apply(call: SurfaceTouches.Call) {
    when (call) {
        is SurfaceTouches.Call.Begin -> begin(call.id, call.x, call.y)
        is SurfaceTouches.Call.Move -> move(call.id, call.x, call.y)
        is SurfaceTouches.Call.End -> end(call.id)
    }
}
