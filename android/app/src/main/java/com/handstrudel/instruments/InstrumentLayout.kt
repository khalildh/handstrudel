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

// Owner: format (docs/android-1.0.3-parity.md 1.2, 3.2). Created by the 1.0.3 seams commit with
// the complete types and JSON coding. `validated()` is a stub that accepts everything: format
// ports the playability rules of `iOS/Models/InstrumentLayout.swift` (and their private helpers
// `normalize`, `isComplete`, `clampIntoPlayArea`, `growToMinimum`) here.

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
     * iOS `validated()`: check and repair a layout so it is playable on every screen
     * (docs/android-1.0.3-parity.md 1.2, eight rules in a fixed order).
     *
     * Stub at the seams commit: accepts the layout unchanged. TODO(format): port the rules.
     */
    fun validated(): Validation = Validation.Accepted(this, emptyList())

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
