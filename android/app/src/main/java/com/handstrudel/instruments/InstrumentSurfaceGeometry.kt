package com.handstrudel.instruments

// Owner: format (docs/android-1.0.3-parity.md 1.2 "InstrumentSurfaceGeometry", 3.2). Created by
// the 1.0.3 seams commit: the types, constants and signatures are final; every body marked
// TODO(format) is a stub until format ports `iOS/Models/InstrumentSurfaceGeometry.swift`.
// Callers: the loader (`InstrumentLayout.validated()`, on the 340 × 480 reference area) and
// surfaces' player and renderer (in dp). Pure `Double` math, no Compose types; x right, y down.

/** iOS `ZoneShape`: where one zone is on screen. Angles are radians, clockwise from straight up. */
sealed interface ZoneShape {
    data class Rect(val left: Double, val top: Double, val width: Double, val height: Double, val corner: Double) : ZoneShape
    data class Circle(val cx: Double, val cy: Double, val radius: Double) : ZoneShape
    data class Wedge(
        val cx: Double, val cy: Double, val inner: Double, val outer: Double, val start: Double, val end: Double,
    ) : ZoneShape

    /** TODO(format): stub, contains nothing. */
    fun contains(x: Double, y: Double): Boolean = false

    /** The smallest upright rectangle around the shape. TODO(format): stub, exact only for [Rect]. */
    val bounds: Rect
        get() = when (this) {
            is Rect -> this
            is Circle -> Rect(cx - radius, cy - radius, radius * 2, radius * 2, 0.0)
            is Wedge -> Rect(cx - outer, cy - outer, outer * 2, outer * 2, 0.0)
        }

    /** Where the label and the accessibility node sit. TODO(format): stub, the centre of [bounds]. */
    val anchorX: Double get() = bounds.left + bounds.width / 2
    val anchorY: Double get() = bounds.top + bounds.height / 2

    /** The shape's smaller dimension, for the minimum-size rule and the label size. TODO(format): stub. */
    val minimumSide: Double get() = minOf(bounds.width, bounds.height)

    /** The extent octave bands split: height (rect), diameter (circle), ring depth (wedge). TODO(format): stub. */
    val bandedExtent: Double get() = 0.0

    /** +1 in the top/outer band, -1 in the bottom/inner band, else 0. TODO(format): stub. */
    fun octaveBand(x: Double, y: Double): Int = 0

    /** 0…1 along [axis]: x left to right, y bottom to top. TODO(format): stub. */
    fun value(x: Double, y: Double, axis: InstrumentLayout.Axis): Double = 0.0

    /** The shape grown by [by] on every side. TODO(format): stub. */
    fun expanded(by: Double): ZoneShape = this

    /** TODO(format): stub, nothing overlaps. */
    fun overlaps(other: ZoneShape): Boolean = false
}

/** iOS `InstrumentHit`: the zone under a point and the octave band it landed in (0 without bands). */
data class InstrumentHit(val zone: Int, val octave: Int)

/**
 * iOS `InstrumentSurfaceGeometry(layout:rect:)`: places a layout's zones in a play area
 * ([left], [top], [width], [height], in the caller's units) and hit-tests points against them.
 */
class InstrumentSurfaceGeometry(
    val layout: InstrumentLayout,
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double,
) {
    /** The zone's shape at [time] seconds (orbs move). TODO(format): stub, the whole play area. */
    fun shape(index: Int, time: Double = 0.0): ZoneShape = ZoneShape.Rect(left, top, width, height, 0.0)

    /**
     * The topmost zone under the point (later zones are on top) that [hand] may play; null
     * [hand] is touch, which plays every zone. TODO(format): stub, never hits.
     */
    fun hit(x: Double, y: Double, time: Double = 0.0, hand: InstrumentLayout.Hand? = null): InstrumentHit? = null

    /** The resting shape grown by how far an orb drifts or swells. TODO(format): stub. */
    fun envelope(index: Int): ZoneShape = shape(index)

    /** Free surfaces: whether any two zones' envelopes overlap. TODO(format): stub. */
    fun hasOverlappingZones(): Boolean = false

    /** TODO(format): stub. */
    fun bandedExtent(index: Int): Double = 0.0

    companion object {
        /** iOS `referenceRect`: the smallest iPhone play area, portrait. Every playability rule is checked on it. */
        const val REFERENCE_WIDTH = 340.0
        const val REFERENCE_HEIGHT = 480.0
        const val MINIMUM_ZONE_SIDE = 44.0
        /** The share of a banded zone's extent each octave band takes. */
        const val BAND_FRACTION = 0.28

        fun reference(layout: InstrumentLayout): InstrumentSurfaceGeometry =
            InstrumentSurfaceGeometry(layout, 0.0, 0.0, REFERENCE_WIDTH, REFERENCE_HEIGHT)

        /** How many zones [surface] fits at the minimum size on the reference area. TODO(format): stub, unlimited. */
        fun capacity(surface: InstrumentLayout.Surface): Int = Int.MAX_VALUE
    }
}
