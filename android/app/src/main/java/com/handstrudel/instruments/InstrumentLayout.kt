package com.handstrudel.instruments

import com.handstrudel.instruments.InstrumentJsonReader.array
import com.handstrudel.instruments.InstrumentJsonReader.arrayOrNull
import com.handstrudel.instruments.InstrumentJsonReader.boolOrNull
import com.handstrudel.instruments.InstrumentJsonReader.double
import com.handstrudel.instruments.InstrumentJsonReader.doubleOrNull
import com.handstrudel.instruments.InstrumentJsonReader.oneOf
import com.handstrudel.instruments.InstrumentJsonReader.oneOfOrNull
import com.handstrudel.instruments.InstrumentJsonReader.intOrNull
import com.handstrudel.instruments.InstrumentJsonReader.jsonNumber
import com.handstrudel.instruments.InstrumentJsonReader.obj
import com.handstrudel.instruments.InstrumentJsonReader.objOrNull
import com.handstrudel.instruments.InstrumentJsonReader.stringOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.ceil

// Owner: format (docs/android-1.0.3-parity.md 1.2, 3.2). A port of
// `iOS/Models/InstrumentLayout.swift`: the types, the JSON coding, and the playability rules
// (`validated()` and, at the bottom of the file, its helpers `normalized`, `isComplete`,
// `clampedIntoPlayArea`, `grownToMinimum`).

/**
 * iOS `InstrumentLayout`: a format 2 instrument surface other than the split wheel. Where its
 * zones sit, what musical role each zone plays, which hand gestures shape the sound, and how it
 * looks. Mirrors `shared/instruments/schema.json`.
 *
 * Zones say *which* scale degree, progression chord, chord tone or drum they play; the player's
 * key, scale, progression, voicing and sound decide the actual pitches.
 */
data class InstrumentLayout(
    val surface: Surface,
    val zones: List<Zone>,
    val gestures: Gestures = Gestures(),
    val visuals: Visuals = Visuals(),
) {
    // ---- Surface ----

    /** iOS `Surface.Kind`. */
    enum class SurfaceType(val raw: String) {
        RADIAL("radial"), GRID("grid"), KEYS("keys"), STRIPS("strips"), PADS("pads"), ARC("arc"), ORBS("orbs");

        /** Free surfaces place each zone by its `frame`; the others lay zones out in order. */
        val isFree: Boolean get() = this == PADS || this == ORBS
    }

    enum class Orientation(val raw: String) { HORIZONTAL("horizontal"), VERTICAL("vertical") }
    enum class Motion(val raw: String) { DRIFT("drift"), PULSE("pulse") }

    /** How zones are placed. Coordinates are fractions of the play area (x right, y down). */
    data class Surface(
        val type: SurfaceType,
        /** grid */
        val rows: Int? = null,
        val columns: Int? = null,
        /** keys, strips */
        val orientation: Orientation? = null,
        /** radial, arc: fractions of the surface radius. */
        val innerRadius: Double? = null,
        val outerRadius: Double? = null,
        /** arc: degrees clockwise from straight up. */
        val startAngle: Double? = null,
        val endAngle: Double? = null,
        /** orbs */
        val motion: Motion? = null,
        /** orbs: how far they drift (fraction of the play area) or swell (fraction of their size). */
        val amount: Double? = null,
        /** orbs: seconds per drift or pulse cycle. Visual only, not tempo. */
        val period: Double? = null,
    ) {
        val isFree: Boolean get() = type.isFree

        companion object {
            val ROWS_RANGE = 1..8
            val COLUMNS_RANGE = 1..6
            val INNER_RADIUS_RANGE = 0.2..0.6
            val OUTER_RADIUS_RANGE = 0.6..1.0
            /** Ring depth (outer − inner) that keeps a wedge deep enough to land in. */
            const val MINIMUM_RING_DEPTH = 0.3
            val ANGLE_RANGE = -100.0..100.0
            const val MINIMUM_ARC_SPAN = 60.0
            val AMOUNT_RANGE = 0.0..0.06
            val PERIOD_RANGE = 2.0..20.0
        }
    }

    // ---- Zones ----

    data class Frame(val x: Double, val y: Double, val w: Double, val h: Double)

    enum class Hand(val raw: String) { LEFT("left"), RIGHT("right"), ANY("any") }
    enum class Behavior(val raw: String) { HOLD("hold"), LATCH("latch"), RETRIGGER("retrigger") }
    enum class Axis(val raw: String) { X("x"), Y("y") }
    enum class PadShape(val raw: String) { ROUND("round"), ROUNDED("rounded") }

    /** Drum kit slots: whatever kit the player's sound uses. */
    enum class Drum(val raw: String, val title: String) {
        KICK("kick", "Kick"), SNARE("snare", "Snare"), HIHAT("hihat", "Hi-hat"),
        CRASH("crash", "Crash"), RIDE("ride", "Ride"), TOM("tom", "Tom"),
    }

    /** Expression parameters a zone or gesture can shape. [paramId] is the engine synth parameter (`PARAM_MAP`). */
    enum class Expression(val raw: String, val paramId: String, val title: String) {
        FILTER("filter", "lpf", "Filter"), HIPASS("hipass", "hpf", "Hi-pass"), REVERB("reverb", "reverb", "Reverb"),
        DELAY("delay", "delay", "Delay"), VOLUME("volume", "gain", "Volume"), PAN("pan", "pan", "Pan"),
        DRIVE("drive", "shape", "Drive"), CRUSH("crush", "crush", "Crush"),
    }

    enum class Role(val raw: String) {
        NOTE("note"), CHORD("chord"), CHORD_TONE("chord_tone"), DRUM("drum"), EXPRESSION("expression")
    }

    /**
     * One playable area. [role] picks which of the role fields apply: note → [degree]
     * (+ [octave]), chord → [slot] (+ [octave]), chord_tone → [tone] (+ [octave]), drum →
     * [drum], expression → [parameter] (+ [axis]).
     */
    data class Zone(
        val role: Role,
        /** note: scale degree from the root (0 = root). Past the scale's size it climbs octaves. */
        val degree: Int? = null,
        /** note, chord, chord_tone: octaves up or down. */
        val octave: Int? = null,
        /** chord: which chord of the player's progression (wraps around). */
        val slot: Int? = null,
        /** chord_tone: 0 root, 1 third, 2 fifth, 3 seventh of the held chord. */
        val tone: Int? = null,
        val drum: Drum? = null,
        val parameter: Expression? = null,
        /** expression: the zone's axis that sets the value. */
        val axis: Axis? = null,
        /** Which tracked hand can play it. Touch plays every zone. */
        val hand: Hand? = null,
        val behavior: Behavior? = null,
        /** Top/outer band plays an octave up, bottom/inner band an octave down. */
        val octaveBands: Boolean? = null,
        /** pads, orbs */
        val frame: Frame? = null,
        val shape: PadShape? = null,
        /** Replaces the computed label. Short text only. */
        val label: String? = null,
    ) {
        val isPitched: Boolean get() = role == Role.NOTE || role == Role.CHORD || role == Role.CHORD_TONE
        val resolvedHand: Hand get() = hand ?: Hand.ANY
        val resolvedBehavior: Behavior get() = if (isPitched) behavior ?: Behavior.HOLD else Behavior.RETRIGGER
        val hasOctaveBands: Boolean get() = isPitched && (octaveBands ?: false)

        companion object {
            val DEGREE_RANGE = 0..20
            val OCTAVE_RANGE = -2..2
            val SLOT_RANGE = 0..7
            val TONE_RANGE = 0..3
            const val LABEL_LIMIT = 12
        }
    }

    // ---- Gestures ----

    enum class Play(val raw: String) {
        /** Pinch inside a zone to play it. */
        PINCH("pinch"),
        /** A hand's pinch point inside a zone plays it. */
        HOVER("hover"),
    }

    /** Which hand gesture plays a zone, and which hand inputs shape the sound. */
    data class Gestures(val play: Play = Play.PINCH, val expressions: List<GestureExpression> = emptyList()) {
        companion object {
            const val EXPRESSION_LIMIT = 6
        }
    }

    /** iOS `GestureExpression.Side`. */
    enum class GestureHand(val raw: String) { LEFT("left"), RIGHT("right") }

    /** iOS `GestureExpression.Input`: the hand-pipeline axes (`AXIS_DEFS` keys). */
    enum class GestureInput(val raw: String) {
        X("x"), Y("y"), SPREAD("spread"), PINCH("pinch"), FIST("fist"), ROTATION("rotation"),
        THUMB_CURL("thumbCurl"), INDEX_CURL("indexCurl"), MIDDLE_CURL("middleCurl"),
        RING_CURL("ringCurl"), PINKY_CURL("pinkyCurl"),
    }

    /** One hand input driving one expression parameter. */
    data class GestureExpression(
        val hand: GestureHand,
        val input: GestureInput,
        val parameter: Expression,
        val invert: Boolean? = null,
    )

    // ---- Visuals ----

    enum class Palette(val raw: String) { THEME("theme"), AURORA("aurora"), EMBER("ember"), OCEAN("ocean"), CANDY("candy"), MONO("mono") }
    enum class Shape(val raw: String) { ROUNDED("rounded"), ROUND("round"), SQUARE("square") }
    enum class Effect(val raw: String) { NONE("none"), GLOW("glow"), PARTICLES("particles"), RIPPLE("ripple") }
    enum class Labels(val raw: String) { NOTES("notes"), DEGREES("degrees"), NONE("none") }

    /** Named styles only; each draws legibly over the camera in every studio theme. */
    data class Visuals(
        val palette: Palette = Palette.THEME,
        val shape: Shape = Shape.ROUNDED,
        val effect: Effect = Effect.GLOW,
        val labels: Labels = Labels.NOTES,
    )

    // ---- Playability rules ----

    /** iOS `InstrumentLayout.Validation`. */
    sealed interface Validation {
        data class Accepted(val layout: InstrumentLayout, val issues: List<InstrumentIssue>) : Validation
        data class Rejected(val issue: InstrumentIssue) : Validation
    }

    /**
     * iOS `validated()`: check and repair a layout so it is playable on every screen. Rules
     * (see `shared/instruments/README.md`), in this order:
     * 1. At least one zone, and each zone has its role's fields (else reject).
     * 2. Surface values into range (`surface_clamped`).
     * 3. Role values and labels into range (`zone_clamped`, `label_trimmed`).
     * 4. Free zones inside the play area (`zone_moved`) and at least the minimum size
     *    (`zone_resized`).
     * 5. No more than 16 zones per hand, and no more zones than the surface fits at the
     *    minimum size (`zones_dropped`).
     * 6. Octave bands only where both bands are big enough (`octave_bands_removed`).
     * 7. Free zones must not overlap, including orb motion (reject `zones_overlap`).
     * 8. One expression per gesture, none on the play gesture, one control per parameter, at
     *    most six (`gesture_dropped`).
     *
     * A rejection is the first failing rule; each repair is reported once, in the order made.
     */
    fun validated(): Validation {
        val issues = mutableListOf<InstrumentIssue>()
        fun note(issue: InstrumentIssue) {
            if (issue !in issues) issues += issue
        }

        // 1. Zones exist and are complete.
        if (zones.isEmpty()) return Validation.Rejected(InstrumentIssue.ZONES_MISSING)
        if (zones.any { !it.isComplete(surface.type) }) return Validation.Rejected(InstrumentIssue.ZONE_INVALID)

        // 2. Surface.
        val normalizedSurface = surface.normalized()
        if (normalizedSurface.changed) note(InstrumentIssue.SURFACE_CLAMPED)
        val surface = normalizedSurface.surface

        // 3. Roles and labels.
        var clamped = false
        var trimmed = false
        var zones = this.zones.map { zone ->
            val result = zone.normalized(surface.type)
            clamped = clamped || result.clamped
            trimmed = trimmed || result.labelTrimmed
            result.zone
        }
        if (clamped) note(InstrumentIssue.ZONE_CLAMPED)
        if (trimmed) note(InstrumentIssue.LABEL_TRIMMED)

        // 4. Free zones in bounds and big enough.
        if (surface.type.isFree) {
            zones = zones.map { zone ->
                val original = zone.frame ?: return@map zone
                val moved = original.clampedIntoPlayArea()
                if (!moved.sameAs(original)) note(InstrumentIssue.ZONE_MOVED)
                val grown = moved.grownToMinimum()
                if (grown != null) note(InstrumentIssue.ZONE_RESIZED)
                zone.copy(frame = grown ?: moved)
            }
        }

        // 5. Zone counts.
        var left = 0
        var right = 0
        var kept = mutableListOf<Zone>()
        for (zone in zones) {
            val countsLeft = zone.resolvedHand != Hand.RIGHT
            val countsRight = zone.resolvedHand != Hand.LEFT
            if ((countsLeft && left >= MAXIMUM_ZONES_PER_HAND) || (countsRight && right >= MAXIMUM_ZONES_PER_HAND)) continue
            if (countsLeft) left += 1
            if (countsRight) right += 1
            kept += zone
        }
        val capacity = InstrumentSurfaceGeometry.capacity(surface)
        if (kept.size > capacity) kept = kept.subList(0, capacity).toMutableList()
        if (kept.size != zones.size) note(InstrumentIssue.ZONES_DROPPED)
        zones = kept

        // 6. Octave bands.
        val reference = InstrumentSurfaceGeometry.reference(copy(surface = surface, zones = zones))
        zones = zones.mapIndexed { index, zone ->
            if (zone.octaveBands == null) return@mapIndexed zone
            val fits = zone.isPitched &&
                reference.bandedExtent(index) >= 2 * InstrumentSurfaceGeometry.MINIMUM_ZONE_SIDE - 0.001
            if (zone.octaveBands == true && !fits) note(InstrumentIssue.OCTAVE_BANDS_REMOVED)
            zone.copy(octaveBands = if (zone.octaveBands == true && fits) true else null)
        }

        // 7. Overlaps.
        if (surface.type.isFree && reference.hasOverlappingZones()) return Validation.Rejected(InstrumentIssue.ZONES_OVERLAP)

        // 8. Gestures.
        val usedInputs = mutableSetOf<String>()
        val usedParameters = zones.mapNotNull { it.parameter }.toMutableSet()
        val expressions = mutableListOf<GestureExpression>()
        for (gesture in gestures.expressions) {
            val input = "${gesture.hand.raw}.${gesture.input.raw}"
            val playGesture = gestures.play == Play.PINCH && gesture.input == GestureInput.PINCH
            if (expressions.size >= Gestures.EXPRESSION_LIMIT || playGesture ||
                input in usedInputs || gesture.parameter in usedParameters
            ) {
                continue
            }
            usedInputs += input
            usedParameters += gesture.parameter
            expressions += gesture
        }
        if (expressions.size != gestures.expressions.size) note(InstrumentIssue.GESTURE_DROPPED)

        return Validation.Accepted(
            copy(surface = surface, zones = zones, gestures = gestures.copy(expressions = expressions)),
            issues,
        )
    }

    // ---- JSON ----

    /** iOS `encode(to:)`: the four top-level fields of a format 2 instrument. Absent optionals are left out. */
    fun toJson(): JsonObject = buildJsonObject {
        put("surface", buildJsonObject {
            put("type", surface.type.raw)
            surface.rows?.let { put("rows", it) }
            surface.columns?.let { put("columns", it) }
            surface.orientation?.let { put("orientation", it.raw) }
            surface.innerRadius?.let { put("inner_radius", jsonNumber(it)) }
            surface.outerRadius?.let { put("outer_radius", jsonNumber(it)) }
            surface.startAngle?.let { put("start_angle", jsonNumber(it)) }
            surface.endAngle?.let { put("end_angle", jsonNumber(it)) }
            surface.motion?.let { put("motion", it.raw) }
            surface.amount?.let { put("amount", jsonNumber(it)) }
            surface.period?.let { put("period", jsonNumber(it)) }
        })
        put("zones", JsonArray(zones.map { zone ->
            buildJsonObject {
                put("role", zone.role.raw)
                zone.degree?.let { put("degree", it) }
                zone.octave?.let { put("octave", it) }
                zone.slot?.let { put("slot", it) }
                zone.tone?.let { put("tone", it) }
                zone.drum?.let { put("drum", it.raw) }
                zone.parameter?.let { put("parameter", it.raw) }
                zone.axis?.let { put("axis", it.raw) }
                zone.hand?.let { put("hand", it.raw) }
                zone.behavior?.let { put("behavior", it.raw) }
                zone.octaveBands?.let { put("octave_bands", it) }
                zone.frame?.let { frame ->
                    put("frame", buildJsonObject {
                        put("x", jsonNumber(frame.x))
                        put("y", jsonNumber(frame.y))
                        put("w", jsonNumber(frame.w))
                        put("h", jsonNumber(frame.h))
                    })
                }
                zone.shape?.let { put("shape", it.raw) }
                zone.label?.let { put("label", it) }
            }
        }))
        put("gestures", buildJsonObject {
            put("play", gestures.play.raw)
            put("expressions", JsonArray(gestures.expressions.map { expression ->
                buildJsonObject {
                    put("hand", expression.hand.raw)
                    put("input", expression.input.raw)
                    put("parameter", expression.parameter.raw)
                    expression.invert?.let { put("invert", it) }
                }
            }))
        })
        put("visuals", buildJsonObject {
            put("palette", visuals.palette.raw)
            put("shape", visuals.shape.raw)
            put("effect", visuals.effect.raw)
            put("labels", visuals.labels.raw)
        })
    }

    companion object {
        /** Zones a tracked hand can aim at comfortably. */
        const val MAXIMUM_ZONES_PER_HAND = 16

        /**
         * iOS `init(from:)`, reading the instrument's top-level object: `surface` and `zones`
         * are required, `gestures` and `visuals` default. A value outside the vocabulary (an
         * unknown surface, role, drum, parameter, gesture or style) fails the decode.
         */
        @Throws(InstrumentDecodeException::class)
        internal fun decode(json: JsonObject): InstrumentLayout {
            val surface = json.obj("surface").let { s ->
                Surface(
                    type = s.oneOf("type", SurfaceType.entries) { it.raw },
                    rows = s.intOrNull("rows"),
                    columns = s.intOrNull("columns"),
                    orientation = s.oneOfOrNull("orientation", Orientation.entries) { it.raw },
                    innerRadius = s.doubleOrNull("inner_radius"),
                    outerRadius = s.doubleOrNull("outer_radius"),
                    startAngle = s.doubleOrNull("start_angle"),
                    endAngle = s.doubleOrNull("end_angle"),
                    motion = s.oneOfOrNull("motion", Motion.entries) { it.raw },
                    amount = s.doubleOrNull("amount"),
                    period = s.doubleOrNull("period"),
                )
            }
            val zones = json.array("zones").map { element ->
                val z = element as? JsonObject ?: InstrumentJsonReader.fail("a zone is not an object")
                Zone(
                    role = z.oneOf("role", Role.entries) { it.raw },
                    degree = z.intOrNull("degree"),
                    octave = z.intOrNull("octave"),
                    slot = z.intOrNull("slot"),
                    tone = z.intOrNull("tone"),
                    drum = z.oneOfOrNull("drum", Drum.entries) { it.raw },
                    parameter = z.oneOfOrNull("parameter", Expression.entries) { it.raw },
                    axis = z.oneOfOrNull("axis", Axis.entries) { it.raw },
                    hand = z.oneOfOrNull("hand", Hand.entries) { it.raw },
                    behavior = z.oneOfOrNull("behavior", Behavior.entries) { it.raw },
                    octaveBands = z.boolOrNull("octave_bands"),
                    frame = z.objOrNull("frame")?.let { f -> Frame(f.double("x"), f.double("y"), f.double("w"), f.double("h")) },
                    shape = z.oneOfOrNull("shape", PadShape.entries) { it.raw },
                    label = z.stringOrNull("label"),
                )
            }
            val gestures = json.objOrNull("gestures")?.let { g ->
                Gestures(
                    play = g.oneOfOrNull("play", Play.entries) { it.raw } ?: Play.PINCH,
                    expressions = g.arrayOrNull("expressions")?.map { element ->
                        val e = element as? JsonObject ?: InstrumentJsonReader.fail("an expression is not an object")
                        GestureExpression(
                            hand = e.oneOf("hand", GestureHand.entries) { it.raw },
                            input = e.oneOf("input", GestureInput.entries) { it.raw },
                            parameter = e.oneOf("parameter", Expression.entries) { it.raw },
                            invert = e.boolOrNull("invert"),
                        )
                    } ?: emptyList(),
                )
            } ?: Gestures()
            val visuals = json.objOrNull("visuals")?.let { v ->
                Visuals(
                    palette = v.oneOfOrNull("palette", Palette.entries) { it.raw } ?: Palette.THEME,
                    shape = v.oneOfOrNull("shape", Shape.entries) { it.raw } ?: Shape.ROUNDED,
                    effect = v.oneOfOrNull("effect", Effect.entries) { it.raw } ?: Effect.GLOW,
                    labels = v.oneOfOrNull("labels", Labels.entries) { it.raw } ?: Labels.NOTES,
                )
            } ?: Visuals()
            return InstrumentLayout(surface, zones, gestures, visuals)
        }
    }
}

// ---- Playability helpers (private extensions in `iOS/Models/InstrumentLayout.swift`) ----

private class NormalizedSurface(val surface: InstrumentLayout.Surface, val changed: Boolean)

/**
 * iOS `Surface.normalize()`: fill defaults, clear fields other surfaces use, and clamp.
 * `changed` is true when a value had to change (a missing value taking its default doesn't count).
 */
private fun InstrumentLayout.Surface.normalized(): NormalizedSurface {
    var changed = false
    fun clamp(value: Double?, low: Double, high: Double, fallback: Double): Double {
        if (value == null) return fallback
        val result = minOf(high, maxOf(low, value))
        if (result != value) changed = true
        return result
    }
    fun clampInt(value: Int?, range: IntRange, fallback: Int): Int {
        if (value == null) return fallback
        val result = minOf(range.last, maxOf(range.first, value))
        if (result != value) changed = true
        return result
    }
    val ranges = InstrumentLayout.Surface
    val surface = when (type) {
        InstrumentLayout.SurfaceType.GRID -> InstrumentLayout.Surface(
            type = type,
            rows = clampInt(rows, ranges.ROWS_RANGE, 3),
            columns = clampInt(columns, ranges.COLUMNS_RANGE, 4),
        )
        InstrumentLayout.SurfaceType.KEYS, InstrumentLayout.SurfaceType.STRIPS -> InstrumentLayout.Surface(
            type = type,
            orientation = orientation ?: InstrumentLayout.Orientation.HORIZONTAL,
        )
        InstrumentLayout.SurfaceType.RADIAL, InstrumentLayout.SurfaceType.ARC -> {
            val arc = type == InstrumentLayout.SurfaceType.ARC
            val outer = clamp(outerRadius, ranges.OUTER_RADIUS_RANGE.start, ranges.OUTER_RADIUS_RANGE.endInclusive, 1.0)
            val innerMax = InstrumentSpec.rounded(minOf(ranges.INNER_RADIUS_RANGE.endInclusive, outer - ranges.MINIMUM_RING_DEPTH))
            val inner = clamp(innerRadius, ranges.INNER_RADIUS_RANGE.start, innerMax, minOf(if (arc) 0.45 else 0.35, innerMax))
            if (arc) {
                val start = clamp(
                    startAngle, ranges.ANGLE_RANGE.start, ranges.ANGLE_RANGE.endInclusive - ranges.MINIMUM_ARC_SPAN, -70.0,
                )
                val end = clamp(
                    endAngle, start + ranges.MINIMUM_ARC_SPAN, ranges.ANGLE_RANGE.endInclusive,
                    maxOf(70.0, start + ranges.MINIMUM_ARC_SPAN),
                )
                InstrumentLayout.Surface(type = type, innerRadius = inner, outerRadius = outer, startAngle = start, endAngle = end)
            } else {
                InstrumentLayout.Surface(type = type, innerRadius = inner, outerRadius = outer)
            }
        }
        InstrumentLayout.SurfaceType.ORBS -> InstrumentLayout.Surface(
            type = type,
            motion = motion ?: InstrumentLayout.Motion.DRIFT,
            amount = clamp(amount, ranges.AMOUNT_RANGE.start, ranges.AMOUNT_RANGE.endInclusive, 0.02),
            period = clamp(period, ranges.PERIOD_RANGE.start, ranges.PERIOD_RANGE.endInclusive, 8.0),
        )
        InstrumentLayout.SurfaceType.PADS -> InstrumentLayout.Surface(type = type)
    }
    return NormalizedSurface(surface, changed)
}

/** iOS `Zone.isComplete(on:)`: a free surface needs a frame, and every role its own field. */
private fun InstrumentLayout.Zone.isComplete(surface: InstrumentLayout.SurfaceType): Boolean {
    if (surface.isFree && frame == null) return false
    return when (role) {
        InstrumentLayout.Role.NOTE -> degree != null
        InstrumentLayout.Role.CHORD -> slot != null
        InstrumentLayout.Role.CHORD_TONE -> tone != null
        InstrumentLayout.Role.DRUM -> drum != null
        InstrumentLayout.Role.EXPRESSION -> parameter != null
    }
}

private class NormalizedZone(val zone: InstrumentLayout.Zone, val clamped: Boolean, val labelTrimmed: Boolean)

/** iOS `Zone.normalize(on:)`: keep only this role's fields, fill defaults and clamp. */
private fun InstrumentLayout.Zone.normalized(surface: InstrumentLayout.SurfaceType): NormalizedZone {
    var clamped = false
    fun clamp(value: Int?, range: IntRange): Int? {
        if (value == null) return null
        val result = minOf(range.last, maxOf(range.first, value))
        if (result != value) clamped = true
        return result
    }
    val limits = InstrumentLayout.Zone
    var zone = InstrumentLayout.Zone(role = role, hand = hand.takeIf { it != InstrumentLayout.Hand.ANY })
    zone = when (role) {
        InstrumentLayout.Role.NOTE ->
            zone.copy(degree = clamp(degree, limits.DEGREE_RANGE), octave = clamp(octave, limits.OCTAVE_RANGE))
        InstrumentLayout.Role.CHORD ->
            zone.copy(slot = clamp(slot, limits.SLOT_RANGE), octave = clamp(octave, limits.OCTAVE_RANGE))
        InstrumentLayout.Role.CHORD_TONE ->
            zone.copy(tone = clamp(tone, limits.TONE_RANGE), octave = clamp(octave, limits.OCTAVE_RANGE))
        InstrumentLayout.Role.DRUM -> zone.copy(drum = drum)
        InstrumentLayout.Role.EXPRESSION -> zone.copy(parameter = parameter, axis = axis)
    }
    if (zone.isPitched) {
        zone = zone.copy(
            behavior = behavior.takeIf { it != InstrumentLayout.Behavior.HOLD },
            octaveBands = octaveBands,
            octave = zone.octave.takeIf { it != 0 },
        )
    }
    if (surface.isFree) zone = zone.copy(frame = frame, shape = shape)
    var labelTrimmed = false
    label?.let { text ->
        val trimmed = InstrumentSpec.trim(text, limits.LABEL_LIMIT)
        labelTrimmed = trimmed != text
        zone = zone.copy(label = trimmed.ifEmpty { null })
    }
    return NormalizedZone(zone, clamped, labelTrimmed)
}

/** Field by field, as numbers (Swift's `==` on a struct of doubles). */
private fun InstrumentLayout.Frame.sameAs(other: InstrumentLayout.Frame): Boolean =
    x == other.x && y == other.y && w == other.w && h == other.h

/** iOS `Frame.clampIntoPlayArea()`: size at most the play area, then move inside it. */
private fun InstrumentLayout.Frame.clampedIntoPlayArea(): InstrumentLayout.Frame {
    val width = minOf(1.0, maxOf(0.0, w))
    val height = minOf(1.0, maxOf(0.0, h))
    return InstrumentLayout.Frame(
        x = InstrumentSpec.rounded(minOf(1 - width, maxOf(0.0, x))),
        y = InstrumentSpec.rounded(minOf(1 - height, maxOf(0.0, y))),
        w = width,
        h = height,
    )
}

/**
 * iOS `Frame.growToMinimum(round:)`: grow around the centre to the minimum zone size on the
 * reference play area, then move back inside it. Null when the frame is already big enough.
 * A round pad is the circle inscribed in its frame, so for both shapes each side must reach
 * the minimum.
 */
private fun InstrumentLayout.Frame.grownToMinimum(): InstrumentLayout.Frame? {
    val minW = InstrumentSurfaceGeometry.MINIMUM_ZONE_SIDE / InstrumentSurfaceGeometry.REFERENCE_WIDTH
    val minH = InstrumentSurfaceGeometry.MINIMUM_ZONE_SIDE / InstrumentSurfaceGeometry.REFERENCE_HEIGHT
    val centerX = x + w / 2
    val centerY = y + h / 2
    var width = maxOf(w, minW)
    var height = maxOf(h, minH)
    if (width == w && height == h) return null
    // Round sizes up so a repaired pad stays at the minimum when reloaded.
    width = ceil(width * 1_000_000) / 1_000_000
    height = ceil(height * 1_000_000) / 1_000_000
    return InstrumentLayout.Frame(
        x = InstrumentSpec.rounded(centerX - width / 2),
        y = InstrumentSpec.rounded(centerY - height / 2),
        w = width,
        h = height,
    ).clampedIntoPlayArea()
}
