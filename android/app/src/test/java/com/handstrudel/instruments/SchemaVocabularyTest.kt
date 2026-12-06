package com.handstrudel.instruments

import com.handstrudel.instruments.InstrumentTestSupport.at
import com.handstrudel.support.SharedFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Kotlin vocabulary against `shared/instruments/schema.json`: every word the schema allows
 * is one the loader reads, every word the loader reads is in the schema, and the limits are the
 * schema's. A word added to one side only fails here before it fails in a player's hands.
 */
class SchemaVocabularyTest {
    private val schema: JsonObject = Json.parseToJsonElement(SharedFiles.file("shared/instruments/schema.json").readText()).jsonObject

    private fun words(path: String): List<String> {
        val list = schema.at("$path.enum")
        assertNotNull("$path has no enum in the schema", list)
        return list!!.jsonArray.map { it.jsonPrimitive.content }
    }

    private fun number(path: String): Double {
        val value = schema.at(path)
        assertNotNull("$path is missing from the schema", value)
        return value!!.jsonPrimitive.double
    }

    private fun <E : Enum<E>> assertVocabulary(path: String, entries: List<E>, raw: (E) -> String) {
        val inSchema = words(path)
        val inApp = entries.map(raw)
        assertEquals("$path has a repeated word", inSchema.size, inSchema.toSet().size)
        assertEquals("$path: the app has a repeated word", inApp.size, inApp.toSet().size)
        assertEquals("$path: words only the schema has", emptySet<String>(), inSchema.toSet() - inApp.toSet())
        assertEquals("$path: words only the app has", emptySet<String>(), inApp.toSet() - inSchema.toSet())
    }

    @Test fun theHeaderIsTheSchemas() {
        assertEquals(InstrumentSpec.FORMAT_NAME, schema.at("properties.format.const")!!.jsonPrimitive.content)
        assertEquals(
            InstrumentSpec.SUPPORTED_VERSIONS.toList(),
            schema.at("properties.format_version.enum")!!.jsonArray.map { it.jsonPrimitive.int },
        )
        val pattern = schema.at("properties.id.pattern")!!.jsonPrimitive.content
        assertEquals("^[a-z0-9][a-z0-9._-]{0,79}$", pattern)
        // The loader's id rule is the schema's pattern.
        val regex = Regex(pattern)
        for (id in listOf("a", "builtin.scale-wheel", "gen.orbit_2", "a".repeat(80), "", "A", ".a", "a".repeat(81), "a b")) {
            assertEquals(id, regex.matches(id), InstrumentSpec.isValidId(id))
        }
        assertEquals(InstrumentSpec.NAME_LIMIT, schema.at("properties.name.maxLength")!!.jsonPrimitive.int)
        assertEquals(40, InstrumentSpec.NAME_LIMIT)
        assertEquals(InstrumentSpec.DESCRIPTION_LIMIT, schema.at("properties.description.maxLength")!!.jsonPrimitive.int)
        assertEquals(200, InstrumentSpec.DESCRIPTION_LIMIT)
    }

    @Test fun theWheelsWordsAndRangesAreTheSchemas() {
        assertVocabulary("properties.chords.properties.side", InstrumentSpec.Side.entries) { it.raw }
        assertVocabulary("properties.notes.properties.source", InstrumentSpec.NoteSource.entries) { it.raw }
        val wheel = "\$defs.split_wheel.properties"
        assertEquals(InstrumentSpec.SplitWheel.TYPE, schema.at("$wheel.type.const")!!.jsonPrimitive.content)
        assertEquals(InstrumentSpec.SplitWheel.RADIUS_RANGE, number("$wheel.radius.minimum")..number("$wheel.radius.maximum"))
        assertEquals(InstrumentSpec.SplitWheel.REST_RADIUS_RANGE, number("$wheel.rest_radius.minimum")..number("$wheel.rest_radius.maximum"))
        assertEquals(InstrumentSpec.SplitWheel.OCTAVE_BAND_RADIUS_MIN, number("$wheel.octave_band_radius.minimum"), 0.0)
        assertEquals(InstrumentSpec.SplitWheel.OCTAVE_BAND_RADIUS_MAX, number("$wheel.octave_band_radius.maximum"), 0.0)
    }

    @Test fun theSurfacesWordsAndRangesAreTheSchemas() {
        val surface = "\$defs.surface.properties"
        assertVocabulary("$surface.type", InstrumentLayout.SurfaceType.entries) { it.raw }
        assertVocabulary("$surface.orientation", InstrumentLayout.Orientation.entries) { it.raw }
        assertVocabulary("$surface.motion", InstrumentLayout.Motion.entries) { it.raw }

        val ranges = InstrumentLayout.Surface
        assertEquals(ranges.ROWS_RANGE, number("$surface.rows.minimum").toInt()..number("$surface.rows.maximum").toInt())
        assertEquals(ranges.COLUMNS_RANGE, number("$surface.columns.minimum").toInt()..number("$surface.columns.maximum").toInt())
        assertEquals(ranges.INNER_RADIUS_RANGE, number("$surface.inner_radius.minimum")..number("$surface.inner_radius.maximum"))
        assertEquals(ranges.OUTER_RADIUS_RANGE, number("$surface.outer_radius.minimum")..number("$surface.outer_radius.maximum"))
        assertEquals(ranges.AMOUNT_RANGE, number("$surface.amount.minimum")..number("$surface.amount.maximum"))
        assertEquals(ranges.PERIOD_RANGE, number("$surface.period.minimum")..number("$surface.period.maximum"))
        // An arc starts no later than 60° before the end of the range and ends no earlier than
        // 60° after its start: the schema's two angle ranges say the same.
        assertEquals(ranges.ANGLE_RANGE.start, number("$surface.start_angle.minimum"), 0.0)
        assertEquals(ranges.ANGLE_RANGE.endInclusive - ranges.MINIMUM_ARC_SPAN, number("$surface.start_angle.maximum"), 0.0)
        assertEquals(ranges.ANGLE_RANGE.start + ranges.MINIMUM_ARC_SPAN, number("$surface.end_angle.minimum"), 0.0)
        assertEquals(ranges.ANGLE_RANGE.endInclusive, number("$surface.end_angle.maximum"), 0.0)
        // The defaults the loader fills in.
        assertEquals(3, number("$surface.rows.default").toInt())
        assertEquals(4, number("$surface.columns.default").toInt())
        assertEquals(1.0, number("$surface.outer_radius.default"), 0.0)
        assertEquals(-70.0, number("$surface.start_angle.default"), 0.0)
        assertEquals(70.0, number("$surface.end_angle.default"), 0.0)
        assertEquals(0.02, number("$surface.amount.default"), 0.0)
        assertEquals(8.0, number("$surface.period.default"), 0.0)
    }

    @Test fun theZonesWordsAndRangesAreTheSchemas() {
        val zone = "\$defs.zone.properties"
        assertVocabulary("$zone.role", InstrumentLayout.Role.entries) { it.raw }
        assertVocabulary("$zone.drum", InstrumentLayout.Drum.entries) { it.raw }
        assertVocabulary("$zone.parameter", InstrumentLayout.Expression.entries) { it.raw }
        assertVocabulary("$zone.axis", InstrumentLayout.Axis.entries) { it.raw }
        assertVocabulary("$zone.hand", InstrumentLayout.Hand.entries) { it.raw }
        assertVocabulary("$zone.behavior", InstrumentLayout.Behavior.entries) { it.raw }
        assertVocabulary("$zone.shape", InstrumentLayout.PadShape.entries) { it.raw }

        val limits = InstrumentLayout.Zone
        assertEquals(limits.DEGREE_RANGE, number("$zone.degree.minimum").toInt()..number("$zone.degree.maximum").toInt())
        assertEquals(limits.OCTAVE_RANGE, number("$zone.octave.minimum").toInt()..number("$zone.octave.maximum").toInt())
        assertEquals(limits.SLOT_RANGE, number("$zone.slot.minimum").toInt()..number("$zone.slot.maximum").toInt())
        assertEquals(limits.TONE_RANGE, number("$zone.tone.minimum").toInt()..number("$zone.tone.maximum").toInt())
        assertEquals(limits.LABEL_LIMIT, number("$zone.label.maxLength").toInt())
        assertEquals(12, limits.LABEL_LIMIT)
        assertEquals(setOf("x", "y", "w", "h"), schema.at("$zone.frame.properties")!!.jsonObject.keys)
    }

    @Test fun theGesturesAndVisualsWordsAreTheSchemas() {
        val gestures = "\$defs.gestures.properties"
        assertVocabulary("$gestures.play", InstrumentLayout.Play.entries) { it.raw }
        val expression = "$gestures.expressions.items.properties"
        assertVocabulary("$expression.hand", InstrumentLayout.GestureHand.entries) { it.raw }
        assertVocabulary("$expression.input", InstrumentLayout.GestureInput.entries) { it.raw }
        assertVocabulary("$expression.parameter", InstrumentLayout.Expression.entries) { it.raw }
        assertEquals(InstrumentLayout.Gestures.EXPRESSION_LIMIT, number("$gestures.expressions.maxItems").toInt())

        val visuals = "\$defs.visuals.properties"
        assertVocabulary("$visuals.palette", InstrumentLayout.Palette.entries) { it.raw }
        assertVocabulary("$visuals.shape", InstrumentLayout.Shape.entries) { it.raw }
        assertVocabulary("$visuals.effect", InstrumentLayout.Effect.entries) { it.raw }
        assertVocabulary("$visuals.labels", InstrumentLayout.Labels.entries) { it.raw }
        // The defaults a file without `gestures` or `visuals` gets.
        assertEquals(InstrumentLayout.Gestures().play.raw, schema.at("$gestures.play.default")!!.jsonPrimitive.content)
        val defaults = InstrumentLayout.Visuals()
        assertEquals(defaults.palette.raw, schema.at("$visuals.palette.default")!!.jsonPrimitive.content)
        assertEquals(defaults.shape.raw, schema.at("$visuals.shape.default")!!.jsonPrimitive.content)
        assertEquals(defaults.effect.raw, schema.at("$visuals.effect.default")!!.jsonPrimitive.content)
        assertEquals(defaults.labels.raw, schema.at("$visuals.labels.default")!!.jsonPrimitive.content)
    }

    /** Every `enum` list in the schema is one of the lists checked above, so a new one cannot be missed. */
    @Test fun everyEnumInTheSchemaIsChecked() {
        val checked = setOf(
            "properties.format_version",
            "properties.chords.properties.side", "properties.notes.properties.source",
            "\$defs.surface.properties.type", "\$defs.surface.properties.orientation", "\$defs.surface.properties.motion",
            "\$defs.zone.properties.role", "\$defs.zone.properties.drum", "\$defs.zone.properties.parameter",
            "\$defs.zone.properties.axis", "\$defs.zone.properties.hand", "\$defs.zone.properties.behavior",
            "\$defs.zone.properties.shape",
            "\$defs.gestures.properties.play",
            "\$defs.gestures.properties.expressions.items.properties.hand",
            "\$defs.gestures.properties.expressions.items.properties.input",
            "\$defs.gestures.properties.expressions.items.properties.parameter",
            "\$defs.visuals.properties.palette", "\$defs.visuals.properties.shape", "\$defs.visuals.properties.effect",
            "\$defs.visuals.properties.labels",
        )
        val found = mutableSetOf<String>()
        fun walk(node: JsonObject, path: String) {
            for ((key, value) in node) {
                if (key == "enum") found += path
                if (value is JsonObject) walk(value, if (path.isEmpty()) key else "$path.$key")
            }
        }
        walk(schema, "")
        assertTrue(found.isNotEmpty())
        assertEquals(checked, found)
    }
}
