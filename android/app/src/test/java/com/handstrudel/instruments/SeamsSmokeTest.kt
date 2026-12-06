package com.handstrudel.instruments

import com.handstrudel.support.SharedFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.UUID

/**
 * The 1.0.3 seams commit's check that the instrument types it created hold together
 * (docs/android-1.0.3-parity.md 3.12): three shared fixtures load as they expect, a document
 * keeps what the loader does not read, and the library sorts like iOS.
 *
 * Created by Seams; owner: format, whose `InstrumentFixturesTest`, `InstrumentDocumentTest` and
 * `InstrumentLibraryTest` cover all of this in full. Fixtures are read from the repo's
 * `shared/instruments` through [SharedFiles], never from a copy.
 */
class SeamsSmokeTest {
    @Before @After fun restore() {
        InstalledInstruments.setCatalog(emptyList())
        InstrumentLibrary.resetForTests()
    }

    private class Fixture(name: String) {
        private val json = Json.parseToJsonElement(SharedFiles.file("shared/instruments/fixtures/$name").readText()).jsonObject
        val input: JsonObject = json.getValue("input").jsonObject
        val expect: JsonObject = json.getValue("expect").jsonObject
        val loaded: InstrumentSpec.Loaded = InstrumentSpec.load(input.toString().toByteArray())

        fun checkHeader() {
            assertEquals(expect.getValue("accepted").jsonPrimitive.boolean, loaded.accepted)
            assertEquals(expect.getValue("issues").jsonArray.map { it.jsonPrimitive.content }, loaded.issues.map { it.code })
        }
    }

    /** `zones.1.octave`: object keys and list indexes, separated by dots. */
    private fun JsonElement.at(path: String): JsonElement? = path.split('.').fold<String, JsonElement?>(this) { node, key ->
        when (node) {
            is JsonObject -> node[key]
            is JsonArray -> key.toIntOrNull()?.let(node::getOrNull)
            else -> null
        }
    }

    // ---- Fixtures -------------------------------------------------------------------------

    @Test fun theBuiltInScaleWheelLoadsUnchanged() {
        val fixture = Fixture("valid-scale-wheel.json")
        fixture.checkHeader()
        val spec = fixture.loaded.spec!!
        assertEquals("Scale Wheel", spec.name)
        assertEquals(InstrumentSpec.SplitWheel(radius = 1.0, restRadius = 0.36, octaveBandRadius = 0.8), spec.surface)
        assertTrue(spec.isBuiltIn)
        assertFalse(spec.isSurfaceInstrument)
        assertNull(spec.layout)
    }

    @Test fun outOfRangeRadiiAreClampedInAFixedOrder() {
        val fixture = Fixture("clamps-geometry.json")
        fixture.checkHeader()
        assertEquals(
            listOf(InstrumentIssue.RADIUS_CLAMPED, InstrumentIssue.REST_RADIUS_CLAMPED, InstrumentIssue.OCTAVE_BAND_RADIUS_CLAMPED),
            fixture.loaded.issues,
        )
        val expected = fixture.expect.getValue("surface").jsonObject
        val surface = fixture.loaded.spec!!.surface
        assertEquals(expected.getValue("radius").jsonPrimitive.double, surface.radius, 1e-6)
        assertEquals(expected.getValue("rest_radius").jsonPrimitive.double, surface.restRadius, 1e-6)
        assertEquals(expected.getValue("octave_band_radius").jsonPrimitive.double, surface.octaveBandRadius, 1e-6)

        // The repaired instrument encodes and loads again with nothing left to repair.
        val again = InstrumentSpec.load(fixture.loaded.spec!!.toJson().toString().toByteArray())
        assertEquals(fixture.loaded.spec, again.spec)
        assertTrue(again.issues.isEmpty())
    }

    @Test fun aFormatTwoGridDecodesIntoALayout() {
        val fixture = Fixture("v2-valid-grid.json")
        fixture.checkHeader()
        val spec = fixture.loaded.spec!!
        val layout = spec.layout
        assertNotNull(layout)
        assertTrue(spec.isSurfaceInstrument)
        assertEquals("grid", spec.surfaceType)
        assertEquals(fixture.expect.getValue("zone_count").jsonPrimitive.int, layout!!.zones.size)

        val encoded = spec.toJson()
        for ((path, expected) in fixture.expect.getValue("values").jsonObject) {
            val actual = encoded.at(path)?.jsonPrimitive ?: return fail("$path is missing from the encoded instrument")
            val number = expected.jsonPrimitive.doubleOrNull
            if (number != null && !expected.jsonPrimitive.isString) {
                assertEquals(path, number, actual.double, 1e-6)
            } else {
                assertEquals(path, expected.jsonPrimitive.content, actual.content)
            }
        }
        // A surface instrument writes its layout, not the placeholder wheel fields.
        assertFalse(encoded.containsKey("chords"))
        assertFalse(encoded.containsKey("notes"))
    }

    @Test fun theLoaderRejectsWhatItCannotRead() {
        fun issue(text: String) = InstrumentSpec.load(text.toByteArray()).also { assertFalse(it.accepted) }.issues.single()
        assertEquals(InstrumentIssue.MALFORMED, issue("not json"))
        assertEquals(InstrumentIssue.MALFORMED, issue("[1, 2]"))
        assertEquals(InstrumentIssue.UNSUPPORTED_FORMAT, issue("""{"format_version": 1}"""))
        assertEquals(InstrumentIssue.UNSUPPORTED_FORMAT, issue("""{"format": "something.else", "format_version": 1}"""))
        assertEquals(InstrumentIssue.UNSUPPORTED_VERSION, issue("""{"format": "handstrudel.instrument"}"""))
        assertEquals(InstrumentIssue.UNSUPPORTED_VERSION, issue("""{"format": "handstrudel.instrument", "format_version": 3}"""))
        // A header of the wrong type is malformed, not unsupported (iOS decodes the header first).
        assertEquals(InstrumentIssue.MALFORMED, issue("""{"format": 7, "format_version": 1}"""))
        assertEquals(InstrumentIssue.MALFORMED, issue("""{"format": "handstrudel.instrument", "format_version": "1"}"""))
        assertEquals(InstrumentIssue.TOO_LARGE, issue(" ".repeat(InstrumentSpec.BYTE_LIMIT + 1)))
    }

    // ---- Documents ------------------------------------------------------------------------

    private fun wheelWith(vararg extra: Pair<String, JsonElement>): JsonObject =
        JsonObject(Fixture("valid-scale-wheel.json").input + extra)

    @Test fun aDocumentRoundTripsAFieldTheLoaderDoesNotKnow() {
        val future = JsonObject(mapOf("depth" to JsonPrimitive(3), "tags" to JsonArray(listOf(JsonPrimitive("a")))))
        val document = InstrumentDocument.fromJson(wheelWith("x_future" to future, "ai_generated" to JsonPrimitive(true)))
        assertEquals(future, document.json["x_future"])
        assertTrue(document.isAIGenerated)
        assertEquals("Scale Wheel", document.name)

        // As bytes (a post, an exported file) and back.
        val again = InstrumentDocument.fromBytes(document.data)
        assertEquals(document, again)
        assertEquals(future, again.json["x_future"])
        assertEquals(document.data.toString(Charsets.UTF_8), again.data.toString(Charsets.UTF_8))

        // Through the serializer (a draft, My instruments).
        val posted = PostedInstrument(document, UUID.fromString("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b"))
        val text = Json.encodeToString(PostedInstrument.serializer(), posted)
        assertTrue(text, text.contains(""""sourceVideoId":"3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b""""))
        assertEquals(posted, Json.decodeFromString(PostedInstrument.serializer(), text))
    }

    @Test fun documentsCompareNumbersByValue() {
        val text = wheelWith().toString()
        val respelled = text.replace("\"radius\":1.0", "\"radius\":1").replace("\"rest_radius\":0.36", "\"rest_radius\":0.360")
        assertNotEquals(text, respelled)
        val whole = InstrumentDocument.fromBytes(text.toByteArray())
        val spelled = InstrumentDocument.fromBytes(respelled.toByteArray())
        assertEquals(whole, spelled)
        assertEquals(whole.hashCode(), spelled.hashCode())
        assertEquals(JsonPrimitive(1L), whole.json.at("surface.radius"))
        assertEquals(JsonPrimitive(0.36), whole.json.at("surface.rest_radius"))
    }

    @Test fun aDocumentOnlyExistsForAFileTheLoaderAccepts() {
        val refused = runCatching { InstrumentDocument.fromJson(wheelWith("format_version" to JsonPrimitive(9))) }.exceptionOrNull()
        assertTrue(refused is InstrumentLoadException)
        assertEquals(InstrumentIssue.UNSUPPORTED_VERSION, (refused as InstrumentLoadException).issue)
        assertEquals("This instrument was made with a newer HandStrudel. Update the app to play it.", refused.message)

        // A stored instrument that no longer loads fails a strict decode and reads as null leniently.
        val stored = """{"document":${wheelWith("format_version" to JsonPrimitive(9))}}"""
        assertTrue(runCatching { Json.decodeFromString(PostedInstrument.serializer(), stored) }.isFailure)
        assertNull(Json.decodeFromString(LenientPostedInstrumentSerializer, stored))
        assertNull(Json.decodeFromString(LenientPostedInstrumentSerializer, "null"))
        assertEquals(JsonNull, Json.encodeToJsonElement(LenientPostedInstrumentSerializer, null))
        val good = PostedInstrument(InstrumentDocument.fromJson(wheelWith()))
        assertEquals(good, Json.decodeFromString(LenientPostedInstrumentSerializer, Json.encodeToString(LenientPostedInstrumentSerializer, good)))
    }

    // ---- Library --------------------------------------------------------------------------

    @Test fun theLibraryStartsAsTheTwoWheelsOfOneZeroTwo() {
        assertEquals(listOf("builtin.scale-wheel", "builtin.split-wheel"), InstrumentLibrary.all.map { it.id })
        assertEquals(InstrumentLibrary.all, InstalledInstruments.all.value)
        for (wheel in InstrumentLibrary.all) {
            assertEquals(InstrumentWheelGeometry.STANDARD, wheel.rules.geometry)
            assertTrue(wheel.validated().issues.isEmpty())
        }
        assertTrue(InstrumentLibrary.scaleWheel.rules.notesOctaveBand)
        assertFalse(InstrumentLibrary.splitWheel.rules.notesOctaveBand)
    }

    @Test fun theSharedLibraryInstallsSortedLikeIos() {
        val fallbackScale = InstrumentLibrary.scaleWheel.rules
        val fallbackSplit = InstrumentLibrary.splitWheel.rules
        val files = SharedFiles.instrumentLibrary()
        assertEquals(15, files.size)

        InstrumentLibrary.installFrom(files.map { it.readBytes() })
        val all = InstrumentLibrary.all
        assertEquals(15, all.size)
        // Built-ins first, wheels before other surfaces, then by name.
        assertEquals(listOf("builtin.scale-wheel", "builtin.split-wheel"), all.take(2).map { it.id })
        assertEquals("demo.wide-wheel", all.last().id)
        val surfaces = all.subList(2, 14)
        assertTrue(surfaces.all { it.isBuiltIn && it.isSurfaceInstrument })
        assertEquals(surfaces.map { it.name }.sorted(), surfaces.map { it.name })
        // The bundled wheel files play exactly like the code fallbacks.
        assertEquals(fallbackScale, InstrumentLibrary.scaleWheel.rules)
        assertEquals(fallbackSplit, InstrumentLibrary.splitWheel.rules)
        assertEquals(all, InstalledInstruments.all.value)

        // Nothing loadable: the code fallbacks stay.
        InstrumentLibrary.installFrom(listOf("nope".toByteArray()))
        assertEquals(listOf("builtin.scale-wheel", "builtin.split-wheel"), InstrumentLibrary.all.map { it.id })
    }
}
