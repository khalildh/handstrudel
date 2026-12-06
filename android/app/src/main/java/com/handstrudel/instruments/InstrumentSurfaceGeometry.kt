package com.handstrudel.instruments

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// Owner: format (docs/android-1.0.3-parity.md 1.2 "InstrumentSurfaceGeometry", 3.2). A port of
// `iOS/Models/InstrumentSurfaceGeometry.swift`. Callers: the loader
// (`InstrumentLayout.validated()`, on the 340 × 480 reference area) and surfaces' player and
// renderer (in dp). Pure `Double` math, no Compose types; x right, y down.

/** iOS `ZoneShape`: where one zone is on screen. Angles are radians, clockwise from straight up. */
sealed interface ZoneShape {
    data class Rect(val left: Double, val top: Double, val width: Double, val height: Double, val corner: Double) : ZoneShape {
        val right: Double get() = left + width
        val bottom: Double get() = top + height
        val midX: Double get() = left + width / 2
        val midY: Double get() = top + height / 2
    }

    data class Circle(val cx: Double, val cy: Double, val radius: Double) : ZoneShape

    data class Wedge(
        val cx: Double, val cy: Double, val inner: Double, val outer: Double, val start: Double, val end: Double,
    ) : ZoneShape

    /**
     * Whether the point is in the zone. A rectangle includes its left and top edges and not its
     * right and bottom ones (iOS `CGRect.contains`); a circle and a wedge include their edges.
     */
    fun contains(x: Double, y: Double): Boolean = when (this) {
        is Rect -> width > 0 && height > 0 && x >= left && x < right && y >= top && y < bottom
        is Circle -> hypot(x - cx, y - cy) <= radius
        is Wedge -> {
            val dx = x - cx
            val dy = y - cy
            val distance = hypot(dx, dy)
            distance >= inner && distance <= outer && angleOffset(angle(dx, dy), start) <= end - start
        }
    }

    /** The smallest upright rectangle around the shape. */
    val bounds: Rect
        get() = when (this) {
            is Rect -> this
            is Circle -> Rect(cx - radius, cy - radius, radius * 2, radius * 2, 0.0)
            is Wedge -> {
                val xs = mutableListOf(
                    pointX(cx, outer, start), pointX(cx, outer, end), pointX(cx, inner, start), pointX(cx, inner, end),
                )
                val ys = mutableListOf(
                    pointY(cy, outer, start), pointY(cy, outer, end), pointY(cy, inner, start), pointY(cy, inner, end),
                )
                // Include the extreme points the arc sweeps past.
                for (step in 0..4) {
                    val quarter = step * (PI / 2)
                    if (angleOffset(quarter, start) <= end - start) {
                        xs += pointX(cx, outer, quarter)
                        ys += pointY(cy, outer, quarter)
                    }
                }
                Rect(xs.min(), ys.min(), xs.max() - xs.min(), ys.max() - ys.min(), 0.0)
            }
        }

    /** Where the label and the accessibility node sit: always inside the zone, in its middle band. */
    val anchorX: Double
        get() = when (this) {
            is Rect -> midX
            is Circle -> cx
            is Wedge -> pointX(cx, (inner + outer) / 2, (start + end) / 2)
        }

    val anchorY: Double
        get() = when (this) {
            is Rect -> midY
            is Circle -> cy
            is Wedge -> pointY(cy, (inner + outer) / 2, (start + end) / 2)
        }

    /** The smallest dimension a finger has to land in. */
    val minimumSide: Double
        get() = when (this) {
            is Rect -> min(width, height)
            is Circle -> radius * 2
            is Wedge -> min(outer - inner, (inner + outer) / 2 * (end - start))
        }

    /** The length octave bands split: height for rectangles and circles, ring depth for wedges. */
    val bandedExtent: Double
        get() = when (this) {
            is Rect -> height
            is Circle -> radius * 2
            is Wedge -> outer - inner
        }

    /** Octave band at a point inside the zone: +1 in the top (outer) band, -1 in the bottom (inner) band, 0 in the middle. */
    fun octaveBand(x: Double, y: Double): Int {
        val fraction = when (this) {
            is Rect, is Circle -> {
                val box = bounds
                if (box.height > 0) 1 - (y - box.top) / box.height else 0.5
            }
            is Wedge -> (hypot(x - cx, y - cy) - inner) / max(1.0, outer - inner)
        }
        if (fraction >= 1 - InstrumentSurfaceGeometry.BAND_FRACTION) return 1
        if (fraction < InstrumentSurfaceGeometry.BAND_FRACTION) return -1
        return 0
    }

    /** Value 0…1 along an axis of the zone (x: left to right, y: bottom to top). */
    fun value(x: Double, y: Double, axis: InstrumentLayout.Axis): Double {
        val box = bounds
        return when (axis) {
            InstrumentLayout.Axis.X -> if (box.width > 0) min(1.0, max(0.0, (x - box.left) / box.width)) else 0.5
            InstrumentLayout.Axis.Y -> if (box.height > 0) min(1.0, max(0.0, (box.bottom - y) / box.height)) else 0.5
        }
    }

    /** The shape grown by [by] on every side. A wedge does not grow (only pads and orbs are grown). */
    fun expanded(by: Double): ZoneShape = when (this) {
        is Rect -> inset(this, -by)
        is Circle -> Circle(cx, cy, radius + by)
        is Wedge -> this
    }

    /** True when the two shapes share area (touching edges don't count). */
    fun overlaps(other: ZoneShape): Boolean {
        val a = this
        return when {
            a is Rect && other is Rect -> {
                val commonWidth = min(a.right, other.right) - max(a.left, other.left)
                val commonHeight = min(a.bottom, other.bottom) - max(a.top, other.top)
                commonWidth > OVERLAP_TOLERANCE && commonHeight > OVERLAP_TOLERANCE
            }
            a is Circle && other is Circle ->
                hypot(a.cx - other.cx, a.cy - other.cy) < a.radius + other.radius - OVERLAP_TOLERANCE
            a is Circle && other is Rect -> circleOverlapsRect(a, other)
            a is Rect && other is Circle -> circleOverlapsRect(other, a)
            else -> {
                // A wedge with anything: iOS compares the two bounds and looks at the width of
                // what they share only. Free surfaces never have wedges, so the loader never gets here.
                val first = a.bounds
                val second = other.bounds
                val commonWidth = min(first.right, second.right) - max(first.left, second.left)
                val commonHeight = min(first.bottom, second.bottom) - max(first.top, second.top)
                commonHeight >= 0 && commonWidth > OVERLAP_TOLERANCE
            }
        }
    }

    companion object {
        private const val OVERLAP_TOLERANCE = 0.5
        private const val TURN = 2 * PI

        /** iOS `ZoneShape.angle(dx:dy:)`: radians clockwise from straight up, in -π…π. */
        fun angle(dx: Double, dy: Double): Double = atan2(dx, -dy)

        /** iOS `ZoneShape.angleOffset(_:from:)`: how far [angle] is clockwise past [start], in 0 until 2π. */
        fun angleOffset(angle: Double, start: Double): Double {
            val offset = (angle - start) % TURN
            return if (offset < 0) offset + TURN else offset
        }

        /** iOS `ZoneShape.point(_:_:_:)`, x: the point [radius] from the centre at [angle]. */
        fun pointX(cx: Double, radius: Double, angle: Double): Double = cx + radius * sin(angle)

        /** iOS `ZoneShape.point(_:_:_:)`, y. */
        fun pointY(cy: Double, radius: Double, angle: Double): Double = cy - radius * cos(angle)

        /**
         * iOS `CGRect.insetBy(dx:dy:)` with the same amount on both axes. A rectangle inset past
         * its own size is the null rectangle on iOS (it contains nothing); here it collapses to
         * an empty rectangle at its centre, which also contains nothing.
         */
        internal fun inset(rect: Rect, amount: Double): Rect {
            val width = rect.width - 2 * amount
            val height = rect.height - 2 * amount
            if (width < 0 || height < 0) return Rect(rect.midX, rect.midY, 0.0, 0.0, rect.corner)
            return Rect(rect.left + amount, rect.top + amount, width, height, rect.corner)
        }

        private fun circleOverlapsRect(circle: Circle, rect: Rect): Boolean {
            val nearestX = min(rect.right, max(rect.left, circle.cx))
            val nearestY = min(rect.bottom, max(rect.top, circle.cy))
            return hypot(nearestX - circle.cx, nearestY - circle.cy) < circle.radius - OVERLAP_TOLERANCE
        }
    }
}

/** iOS `InstrumentHit`: the zone under a point and the octave band it landed in (0 without bands). */
data class InstrumentHit(val zone: Int, val octave: Int)

/** iOS `orbMotion`'s result: how far an orb has drifted and how much it has swelled per side. */
data class OrbMotion(val offsetX: Double, val offsetY: Double, val swell: Double)

/**
 * iOS `InstrumentSurfaceGeometry(layout:rect:)`: where every zone of a layout sits inside a play
 * area ([left], [top], [width], [height], in the caller's units) at a moment in time (orbs
 * move). Touch, hand tracking, drawing and the loader's playability rules all use this one
 * geometry.
 */
class InstrumentSurfaceGeometry(
    val layout: InstrumentLayout,
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double,
) {
    private val surface: InstrumentLayout.Surface get() = layout.surface
    private val right: Double get() = left + width
    private val bottom: Double get() = top + height
    private val midX: Double get() = left + width / 2
    private val midY: Double get() = top + height / 2

    /** iOS `shapes(time:)`: every zone's shape, in zone order. */
    fun shapes(time: Double = 0.0): List<ZoneShape> = layout.zones.indices.map { shape(it, time) }

    /** iOS `shape(of:time:)`: the zone's shape at [time] seconds (orbs move). */
    fun shape(index: Int, time: Double = 0.0): ZoneShape {
        val count = layout.zones.size
        val corner = cornerRadius
        return when (surface.type) {
            InstrumentLayout.SurfaceType.GRID -> {
                val columns = max(1, surface.columns ?: 4)
                val rows = max(1, surface.rows ?: 3)
                val cellWidth = width / columns
                val cellHeight = height / rows
                val cellLeft = left + (index % columns) * cellWidth
                val cellTop = top + (index / columns) * cellHeight
                if (layout.visuals.shape == InstrumentLayout.Shape.ROUND) {
                    ZoneShape.Circle(cellLeft + cellWidth / 2, cellTop + cellHeight / 2, min(cellWidth, cellHeight) / 2)
                } else {
                    ZoneShape.Rect(cellLeft, cellTop, cellWidth, cellHeight, corner)
                }
            }
            InstrumentLayout.SurfaceType.KEYS, InstrumentLayout.SurfaceType.STRIPS -> {
                if (surface.orientation == InstrumentLayout.Orientation.VERTICAL) {
                    // Low to high from the bottom.
                    val zoneHeight = height / count
                    ZoneShape.Rect(left, bottom - (index + 1) * zoneHeight, width, zoneHeight, corner)
                } else {
                    val zoneWidth = width / count
                    ZoneShape.Rect(left + index * zoneWidth, top, zoneWidth, height, corner)
                }
            }
            InstrumentLayout.SurfaceType.RADIAL -> {
                val radius = min(width, height) / 2
                val span = 2 * PI / count
                val inner = radius * (surface.innerRadius ?: 0.35)
                val outer = radius * (surface.outerRadius ?: 1.0)
                val start = index * span
                ZoneShape.Wedge(midX, midY, inner, outer, start, start + span)
            }
            InstrumentLayout.SurfaceType.ARC -> {
                val radius = arcRadius(width, height)
                val first = (surface.startAngle ?: -70.0) * PI / 180
                val last = (surface.endAngle ?: 70.0) * PI / 180
                val span = (last - first) / count
                val inner = radius * (surface.innerRadius ?: 0.45)
                val outer = radius * (surface.outerRadius ?: 1.0)
                val start = first + index * span
                ZoneShape.Wedge(midX, bottom, inner, outer, start, start + span)
            }
            InstrumentLayout.SurfaceType.PADS, InstrumentLayout.SurfaceType.ORBS -> {
                val zone = layout.zones[index]
                val frame = zone.frame ?: InstrumentLayout.Frame(0.0, 0.0, 0.0, 0.0)
                var box = ZoneShape.Rect(left + frame.x * width, top + frame.y * height, frame.w * width, frame.h * height, corner)
                val orbs = surface.type == InstrumentLayout.SurfaceType.ORBS
                if (orbs) {
                    val motion = orbMotion(index, time)
                    box = ZoneShape.inset(box.copy(left = box.left + motion.offsetX, top = box.top + motion.offsetY), -motion.swell)
                }
                val padShape = zone.shape
                    ?: if (layout.visuals.shape == InstrumentLayout.Shape.ROUND || orbs) InstrumentLayout.PadShape.ROUND
                    else InstrumentLayout.PadShape.ROUNDED
                if (padShape == InstrumentLayout.PadShape.ROUND) {
                    ZoneShape.Circle(box.midX, box.midY, min(box.width, box.height) / 2)
                } else {
                    box
                }
            }
        }
    }

    /**
     * iOS `hit(_:time:hand:)`: the topmost zone under the point (later zones are on top), if
     * any. A tracked hand only plays zones meant for it (or for either hand); touch passes no
     * [hand] and plays them all.
     */
    fun hit(x: Double, y: Double, time: Double = 0.0, hand: InstrumentLayout.Hand? = null): InstrumentHit? {
        for (index in layout.zones.indices.reversed()) {
            val zone = layout.zones[index]
            if (hand != null && zone.resolvedHand != InstrumentLayout.Hand.ANY && zone.resolvedHand != hand) continue
            val shape = shape(index, time)
            if (!shape.contains(x, y)) continue
            return InstrumentHit(zone = index, octave = if (zone.hasOctaveBands) shape.octaveBand(x, y) else 0)
        }
        return null
    }

    // ---- Orb motion ----

    /** iOS `orbMotion(index:time:)`: how far an orb has drifted and swelled (per side) at [time]. */
    fun orbMotion(index: Int, time: Double): OrbMotion {
        val reach = (surface.amount ?: 0.0) * min(width, height)
        val period = max(0.5, surface.period ?: 8.0)
        val phase = 2 * PI * time / period + index * 2.399
        return when (surface.motion ?: InstrumentLayout.Motion.DRIFT) {
            InstrumentLayout.Motion.DRIFT -> OrbMotion(reach * sin(phase), reach * cos(phase * 0.83), 0.0)
            InstrumentLayout.Motion.PULSE -> OrbMotion(0.0, 0.0, reach * sin(phase))
        }
    }

    /** iOS `envelope(of:)`: every place an orb can reach while it moves. Other surfaces: the zone's shape. */
    fun envelope(index: Int): ZoneShape {
        if (surface.type != InstrumentLayout.SurfaceType.ORBS) return shape(index)
        val resting = withoutMotion.shape(index)
        val reach = (surface.amount ?: 0.0) * min(width, height)
        val grow = when (surface.motion ?: InstrumentLayout.Motion.DRIFT) {
            InstrumentLayout.Motion.DRIFT -> reach * 1.415
            InstrumentLayout.Motion.PULSE -> reach
        }
        return resting.expanded(grow)
    }

    private val withoutMotion: InstrumentSurfaceGeometry
        get() = InstrumentSurfaceGeometry(layout.copy(surface = surface.copy(amount = 0.0)), left, top, width, height)

    // ---- Playability checks (on the reference play area) ----

    /** iOS `hasOverlappingZones()`: whether any two zones' envelopes share area. */
    fun hasOverlappingZones(): Boolean {
        val envelopes = layout.zones.indices.map { envelope(it) }
        for (i in envelopes.indices) {
            for (j in i + 1 until envelopes.size) {
                if (envelopes[i].overlaps(envelopes[j])) return true
            }
        }
        return false
    }

    /** iOS `bandedExtent(of:)`: the resting zone's banded length; 0 for an index outside the zones. */
    fun bandedExtent(index: Int): Double {
        if (index !in layout.zones.indices) return 0.0
        return withoutMotion.shape(index).bandedExtent
    }

    private val cornerRadius: Double
        get() = when (layout.visuals.shape) {
            InstrumentLayout.Shape.SQUARE -> 4.0
            InstrumentLayout.Shape.ROUNDED, InstrumentLayout.Shape.ROUND -> 14.0
        }

    companion object {
        /**
         * iOS `referenceRect`: the smallest play area the rules are checked against (an iPhone
         * mini in portrait, minus the studio's top bar, status line and controls).
         */
        const val REFERENCE_WIDTH = 340.0
        const val REFERENCE_HEIGHT = 480.0

        /** The minimum comfortable touch target. */
        const val MINIMUM_ZONE_SIDE = 44.0

        /** Share of a banded zone that plays an octave up (top) or down (bottom). */
        const val BAND_FRACTION = 0.28

        fun reference(layout: InstrumentLayout): InstrumentSurfaceGeometry =
            InstrumentSurfaceGeometry(layout, 0.0, 0.0, REFERENCE_WIDTH, REFERENCE_HEIGHT)

        /**
         * iOS `capacity(of:)`: how many zones a laid-out surface holds before they shrink below
         * the minimum size on the reference play area. Free surfaces aren't limited here.
         */
        fun capacity(surface: InstrumentLayout.Surface): Int {
            val side = MINIMUM_ZONE_SIDE
            return when (surface.type) {
                InstrumentLayout.SurfaceType.GRID -> (surface.rows ?: 3) * (surface.columns ?: 4)
                InstrumentLayout.SurfaceType.KEYS, InstrumentLayout.SurfaceType.STRIPS -> {
                    val length = if (surface.orientation == InstrumentLayout.Orientation.VERTICAL) REFERENCE_HEIGHT else REFERENCE_WIDTH
                    (length / side).toInt()
                }
                InstrumentLayout.SurfaceType.RADIAL -> {
                    val radius = min(REFERENCE_WIDTH, REFERENCE_HEIGHT) / 2
                    val middle = ((surface.innerRadius ?: 0.35) + (surface.outerRadius ?: 1.0)) / 2 * radius
                    max(1, (2 * PI * middle / side).toInt())
                }
                InstrumentLayout.SurfaceType.ARC -> {
                    val radius = arcRadius(REFERENCE_WIDTH, REFERENCE_HEIGHT)
                    val middle = ((surface.innerRadius ?: 0.45) + (surface.outerRadius ?: 1.0)) / 2 * radius
                    val span = ((surface.endAngle ?: 70.0) - (surface.startAngle ?: -70.0)) * PI / 180
                    max(1, (span * middle / side).toInt())
                }
                InstrumentLayout.SurfaceType.PADS, InstrumentLayout.SurfaceType.ORBS -> Int.MAX_VALUE
            }
        }

        /** iOS `arcRadius(in:)`: an arc fans up from the bottom centre of the play area. */
        fun arcRadius(width: Double, height: Double): Double = min(width / 2, height)
    }
}
