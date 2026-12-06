package com.handstrudel.instruments

import com.handstrudel.engine.StudioMode
import com.handstrudel.instruments.InstrumentJsonReader.bool
import com.handstrudel.instruments.InstrumentJsonReader.boolOrNull
import com.handstrudel.instruments.InstrumentJsonReader.double
import com.handstrudel.instruments.InstrumentJsonReader.oneOf
import com.handstrudel.instruments.InstrumentJsonReader.int
import com.handstrudel.instruments.InstrumentJsonReader.intOrNull
import com.handstrudel.instruments.InstrumentJsonReader.jsonNumber
import com.handstrudel.instruments.InstrumentJsonReader.obj
import com.handstrudel.instruments.InstrumentJsonReader.string
import com.handstrudel.instruments.InstrumentJsonReader.stringOrNull
import com.handstrudel.models.ChordVoicing
import com.handstrudel.models.MusicKey
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.TextRules
import com.handstrudel.models.scaleNotesOneOctave
import com.handstrudel.models.wheelMelodyLanes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.withSign

// Owner: format (docs/android-1.0.3-parity.md 1.1, 3.2). A port of `iOS/Models/InstrumentSpec.swift`:
// the types, JSON coding, the loader and the format-1 (wheel) checks. Format 2 layouts are
// checked by `InstrumentLayout.validated()`.

/**
 * iOS `InstrumentIssue`: why an instrument was rejected or changed while loading. [code] is the
 * name used in `shared/instruments/fixtures/`.
 */
enum class InstrumentIssue(val code: String) {
    // Rejections
    TOO_LARGE("too_large"),
    MALFORMED("malformed"),
    UNSUPPORTED_FORMAT("unsupported_format"),
    UNSUPPORTED_VERSION("unsupported_version"),
    ID_INVALID("id_invalid"),
    NAME_MISSING("name_missing"),
    ZONES_MISSING("zones_missing"),
    ZONE_INVALID("zone_invalid"),
    ZONES_OVERLAP("zones_overlap"),

    // Repairs
    NAME_TRIMMED("name_trimmed"),
    DESCRIPTION_TRIMMED("description_trimmed"),
    RADIUS_CLAMPED("radius_clamped"),
    REST_RADIUS_CLAMPED("rest_radius_clamped"),
    OCTAVE_BAND_RADIUS_CLAMPED("octave_band_radius_clamped"),
    SURFACE_CLAMPED("surface_clamped"),
    ZONE_CLAMPED("zone_clamped"),
    ZONE_MOVED("zone_moved"),
    ZONE_RESIZED("zone_resized"),
    ZONES_DROPPED("zones_dropped"),
    OCTAVE_BANDS_REMOVED("octave_bands_removed"),
    LABEL_TRIMMED("label_trimmed"),
    GESTURE_DROPPED("gesture_dropped"),
}

/**
 * iOS `InstrumentSpec` (`Models/InstrumentSpec.swift`): a playable on-screen instrument described
 * as data (`shared/instruments/`). An instrument is structure, not music: it adapts to the
 * player's key, scale, progression, voicing and sound and never picks them.
 *
 * Nothing in a file is executed. Every file goes through [load], which rejects anything outside
 * the vocabulary and repairs values that are only out of range; the rules are pinned by
 * `shared/instruments/fixtures/`.
 *
 * Format 1 has one surface, the split wheel of Scale and Split modes. Format 2 adds general
 * surfaces whose zones, gestures and visuals live in [layout]; a split wheel keeps [surface],
 * [chords] and [notes] in either version. For an instrument with a [layout] the three wheel
 * fields hold placeholders and are not written by [toJson].
 */
data class InstrumentSpec(
    val format: String,
    val formatVersion: Int,
    val id: String,
    val name: String,
    val description: String? = null,
    /** Set by the generator on instruments an AI model wrote. The app labels them "Made with AI". */
    val aiGenerated: Boolean? = null,
    val surface: SplitWheel,
    val chords: Chords,
    val notes: Notes,
    /** Format 2 surfaces other than the split wheel. Null for wheels. */
    val layout: InstrumentLayout? = null,
) {
    /**
     * One circle cut into a chord half and a note half around a rest hole. [radius] is a
     * fraction of half the screen's shorter side; the other radii are fractions of the wheel radius.
     */
    data class SplitWheel(val radius: Double, val restRadius: Double, val octaveBandRadius: Double) {
        companion object {
            /** The only `surface.type` a wheel has. */
            const val TYPE = "split_wheel"
            val RADIUS_RANGE = 0.7..1.0
            val REST_RADIUS_RANGE = 0.2..0.5
            const val OCTAVE_BAND_RADIUS_MAX = 0.92
            const val OCTAVE_BAND_RADIUS_MIN = 0.6
            /** The base band (between the rest hole and the octave rim) must stay deep enough to land a hand in. */
            const val MINIMUM_BASE_BAND = 0.25
            /** iOS `unusedWheel`: the placeholder wheel of an instrument that is not a wheel. */
            val UNUSED = SplitWheel(radius = 1.0, restRadius = 0.36, octaveBandRadius = 0.8)
        }
    }

    enum class Side(val raw: String) { LEFT("left"), RIGHT("right") }

    data class Chords(val side: Side)

    enum class NoteSource(val raw: String) {
        SCALE_ONE_OCTAVE("scale_one_octave"),
        CHORD_TONES_THREE_OCTAVES("chord_tones_three_octaves"),
    }

    data class Notes(val source: NoteSource, val octaveBand: Boolean, val highlightChordTones: Boolean? = null)

    val isBuiltIn: Boolean get() = id.startsWith("builtin.")
    val isAIGenerated: Boolean get() = aiGenerated == true

    /** Played by the generic surface renderer rather than the Scale/Split wheel. */
    val isSurfaceInstrument: Boolean get() = layout != null

    /** The surface's type name as it appears in the file. */
    val surfaceType: String get() = layout?.surface?.type?.raw ?: SplitWheel.TYPE

    /** The wheel mode this instrument runs in: scale-note instruments use Scale, chord-tone ones Split. */
    val baseMode: StudioMode get() = if (notes.source == NoteSource.SCALE_ONE_OCTAVE) StudioMode.SCALE else StudioMode.SPLIT

    /** iOS `rules`. The voicing is only the wheel's default; the engine replaces it with the player's. */
    val rules: WheelRules
        get() = WheelRules(
            geometry = InstrumentWheelGeometry(surface.radius, surface.restRadius, surface.octaveBandRadius),
            chordsOnRight = chords.side == Side.RIGHT,
            voicing = ChordVoicing.defaultFor(scaleWheel = notes.source == NoteSource.SCALE_ONE_OCTAVE),
            noteSource = notes.source,
            notesOctaveBand = notes.octaveBand,
            highlightChordTones = notes.highlightChordTones ?: false,
        )

    /** iOS `InstrumentLoadResult`: the playable instrument after repairs (null when rejected) and the issues, in a fixed order. */
    data class Loaded(val spec: InstrumentSpec?, val issues: List<InstrumentIssue>) {
        val accepted: Boolean get() = spec != null
    }

    /** iOS `validated()`: check and repair an already-decoded instrument. */
    fun validated(): Loaded {
        if (!isValidId(id)) return Loaded(null, listOf(InstrumentIssue.ID_INVALID))
        var spec = this
        val issues = mutableListOf<InstrumentIssue>()

        val trimmedName = trim(name, NAME_LIMIT)
        if (trimmedName.isEmpty()) return Loaded(null, listOf(InstrumentIssue.NAME_MISSING))
        if (trimmedName != name) {
            spec = spec.copy(name = trimmedName)
            issues += InstrumentIssue.NAME_TRIMMED
        }
        description?.let { text ->
            val trimmed = trim(text, DESCRIPTION_LIMIT)
            if (trimmed != text) {
                spec = spec.copy(description = trimmed.ifEmpty { null })
                issues += InstrumentIssue.DESCRIPTION_TRIMMED
            }
        }

        layout?.let { layout ->
            return when (val result = layout.validated()) {
                is InstrumentLayout.Validation.Rejected -> Loaded(null, listOf(result.issue))
                is InstrumentLayout.Validation.Accepted -> Loaded(spec.copy(layout = result.layout), issues + result.issues)
            }
        }

        var wheel = surface
        val radius = clamp(surface.radius, SplitWheel.RADIUS_RANGE)
        if (radius != surface.radius) {
            wheel = wheel.copy(radius = radius)
            issues += InstrumentIssue.RADIUS_CLAMPED
        }
        val rest = clamp(surface.restRadius, SplitWheel.REST_RADIUS_RANGE)
        if (rest != surface.restRadius) {
            wheel = wheel.copy(restRadius = rest)
            issues += InstrumentIssue.REST_RADIUS_CLAMPED
        }
        val bandMin = maxOf(SplitWheel.OCTAVE_BAND_RADIUS_MIN, rounded(rest + SplitWheel.MINIMUM_BASE_BAND))
        val band = clamp(surface.octaveBandRadius, bandMin..SplitWheel.OCTAVE_BAND_RADIUS_MAX)
        if (band != surface.octaveBandRadius) {
            wheel = wheel.copy(octaveBandRadius = band)
            issues += InstrumentIssue.OCTAVE_BAND_RADIUS_CLAMPED
        }
        return Loaded(spec.copy(surface = wheel), issues)
    }

    /**
     * iOS `encode(to:)`: the header, then either the layout's `surface`, `zones`, `gestures`
     * and `visuals` or the wheel's `surface`, `chords` and `notes`. Absent optionals are left out.
     */
    fun toJson(): JsonObject = buildJsonObject {
        put("format", format)
        put("format_version", formatVersion)
        put("id", id)
        put("name", name)
        description?.let { put("description", it) }
        aiGenerated?.let { put("ai_generated", it) }
        val layout = layout
        if (layout != null) {
            layout.toJson().forEach { (key, value) -> put(key, value) }
        } else {
            put("surface", buildJsonObject {
                put("type", SplitWheel.TYPE)
                put("radius", jsonNumber(surface.radius))
                put("rest_radius", jsonNumber(surface.restRadius))
                put("octave_band_radius", jsonNumber(surface.octaveBandRadius))
            })
            put("chords", buildJsonObject { put("side", chords.side.raw) })
            put("notes", buildJsonObject {
                put("source", notes.source.raw)
                put("octave_band", notes.octaveBand)
                notes.highlightChordTones?.let { put("highlight_chord_tones", it) }
            })
        }
    }

    companion object {
        const val FORMAT_NAME = "handstrudel.instrument"
        /** The newest format this app reads and writes. */
        const val FORMAT_VERSION = 2
        val SUPPORTED_VERSIONS = 1..FORMAT_VERSION
        const val NAME_LIMIT = 40
        const val DESCRIPTION_LIMIT = 200
        const val BYTE_LIMIT = 16 * 1024

        private val ID_PATTERN = Regex("^[a-z0-9][a-z0-9._-]{0,79}$")

        /**
         * iOS `InstrumentSpec.load(_:)`: decode, check and repair an instrument file. Pure: the
         * result depends only on the bytes. Fields this version doesn't know are ignored.
         */
        fun load(bytes: ByteArray): Loaded {
            if (bytes.size > BYTE_LIMIT) return rejected(InstrumentIssue.TOO_LARGE)
            val json = try {
                Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
            } catch (e: Exception) {
                null
            } ?: return rejected(InstrumentIssue.MALFORMED)
            // iOS decodes a header first: a `format` or `format_version` of the wrong type is
            // malformed; a missing one is an unsupported format or version.
            val format: String?
            val version: Int?
            try {
                format = json.stringOrNull("format")
                version = json.intOrNull("format_version")
            } catch (e: InstrumentDecodeException) {
                return rejected(InstrumentIssue.MALFORMED)
            }
            if (format != FORMAT_NAME) return rejected(InstrumentIssue.UNSUPPORTED_FORMAT)
            if (version == null || version !in SUPPORTED_VERSIONS) return rejected(InstrumentIssue.UNSUPPORTED_VERSION)
            val spec = try {
                decode(json)
            } catch (e: InstrumentDecodeException) {
                return rejected(InstrumentIssue.MALFORMED)
            }
            return spec.validated()
        }

        /**
         * iOS `init(from:)`: a split wheel decodes into `surface` / `chords` / `notes` (format 1
         * or 2); any other surface needs format 2 and decodes into `layout`.
         */
        @Throws(InstrumentDecodeException::class)
        internal fun decode(json: JsonObject): InstrumentSpec {
            val format = json.string("format")
            val formatVersion = json.int("format_version")
            val id = json.string("id")
            val name = json.string("name")
            val description = json.stringOrNull("description")
            val aiGenerated = json.boolOrNull("ai_generated")
            val surface = json.obj("surface")
            val type = surface.string("type")
            if (type == SplitWheel.TYPE) {
                val notes = json.obj("notes")
                return InstrumentSpec(
                    format, formatVersion, id, name, description, aiGenerated,
                    surface = SplitWheel(surface.double("radius"), surface.double("rest_radius"), surface.double("octave_band_radius")),
                    chords = Chords(json.obj("chords").oneOf("side", Side.entries) { it.raw }),
                    notes = Notes(
                        source = notes.oneOf("source", NoteSource.entries) { it.raw },
                        octaveBand = notes.bool("octave_band"),
                        highlightChordTones = notes.boolOrNull("highlight_chord_tones"),
                    ),
                    layout = null,
                )
            }
            if (formatVersion < 2) InstrumentJsonReader.fail("$type needs format_version 2")
            return InstrumentSpec(
                format, formatVersion, id, name, description, aiGenerated,
                surface = SplitWheel.UNUSED,
                chords = Chords(Side.LEFT),
                notes = Notes(NoteSource.SCALE_ONE_OCTAVE, octaveBand = false, highlightChordTones = null),
                layout = InstrumentLayout.decode(json),
            )
        }

        fun isValidId(id: String): Boolean = ID_PATTERN.matches(id)

        /** iOS `trim(_:limit:)`: trim whitespace, cut to [limit] characters (grapheme clusters), then trim again. */
        fun trim(text: String, limit: Int): String = TextRules.prefixGraphemes(text.trim(), limit).trim()

        fun clamp(value: Double, range: ClosedFloatingPointRange<Double>): Double =
            minOf(range.endInclusive, maxOf(range.start, value))

        /**
         * iOS `rounded(_:)`: six decimals, half away from zero (Swift's `rounded()`), so sums
         * like 0.5 + 0.25 stay exact and repaired files round-trip. `kotlin.math.round` rounds
         * half to even and must not be used here.
         */
        fun rounded(value: Double): Double {
            val scaled = value * 1_000_000
            val magnitude = abs(scaled)
            // Past 2^52 every double is whole already. Below it `magnitude - whole` is exact, so
            // the half is decided exactly (adding 0.5 first can round the sum up by itself).
            val whole = floor(magnitude)
            val nearest = if (magnitude < 4_503_599_627_370_496.0 && magnitude - whole >= 0.5) whole + 1 else whole
            return nearest.withSign(scaled) / 1_000_000
        }

        private fun rejected(issue: InstrumentIssue) = Loaded(null, listOf(issue))
    }
}

/** iOS `WheelGeometry` (renamed: `ui.studio.common.WheelGeometry` already exists): wheel radii as `SplitWheel` describes them. */
data class InstrumentWheelGeometry(val radius: Double, val restRadius: Double, val octaveBandRadius: Double) {
    companion object {
        /** The Scale and Split wheels' geometry before it moved into `shared/instruments/library/`. */
        val STANDARD = InstrumentWheelGeometry(radius = 1.0, restRadius = 0.36, octaveBandRadius = 0.80)
    }
}

/**
 * iOS `WheelRules`: what the wheel engine, overlay and touch layer need from an instrument, plus
 * the voicing the player's music implies. Chord voicing is a music setting, not part of an
 * instrument: a file only implies which default applies.
 */
data class WheelRules(
    val geometry: InstrumentWheelGeometry,
    val chordsOnRight: Boolean,
    val voicing: ChordVoicing,
    val noteSource: InstrumentSpec.NoteSource,
    val notesOctaveBand: Boolean,
    val highlightChordTones: Boolean,
) {
    /** Chord hand on the right half: the instrument's side, mirrored by the player's swap-hands setting. */
    fun swapHands(playerSwap: Boolean): Boolean = playerSwap != chordsOnRight

    val chordNameSuffix: String get() = voicing.chordNameSuffix

    fun chordTones(key: MusicKey, scale: ScaleSelection, degree: Int): List<Int> = voicing.notes(key, scale, degree)

    /** The notes the note half fans, bottom to top. With an octave band the rim adds ±12 to these. */
    fun noteLanes(key: MusicKey, scale: ScaleSelection, chordDegree: Int): List<Int> = when (noteSource) {
        InstrumentSpec.NoteSource.SCALE_ONE_OCTAVE -> scaleNotesOneOctave(key, scale)
        // The voiced chord across three octaves, de-duplicated and sorted.
        InstrumentSpec.NoteSource.CHORD_TONES_THREE_OCTAVES -> wheelMelodyLanes(key, scale.intervals, chordDegree, voicing)
    }

    /** Indexes of [lanes] that belong to the held chord, for tinting (empty when highlighting is off). */
    fun chordToneLanes(key: MusicKey, scale: ScaleSelection, chordDegree: Int, lanes: List<Int>): Set<Int> {
        if (!highlightChordTones) return emptySet()
        val classes = chordTones(key, scale, chordDegree).map { it % 12 }.toSet()
        return lanes.indices.filter { lanes[it] % 12 in classes }.toSet()
    }
}
