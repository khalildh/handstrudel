package com.handstrudel.instruments

import com.handstrudel.instruments.InstrumentTestSupport.at
import com.handstrudel.support.SharedFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * iOS `InstrumentSpecTests.testSharedFixtures`: every file in `shared/instruments/fixtures`
 * loads exactly as it expects. The same files pin the iOS loader and the server validators, so
 * a difference here is a difference between platforms.
 */
class InstrumentFixturesTest {
    @Test fun everySharedFixtureLoadsAsItExpects() {
        val files = SharedFiles.instrumentFixtures()
        // A missing checkout or a renamed folder must fail, not pass with nothing checked.
        assertTrue("only ${files.size} fixtures found", files.size >= FIXTURE_COUNT)

        for (file in files) {
            val name = file.name
            val fixture = Json.parseToJsonElement(file.readText()).jsonObject
            val input = fixture.getValue("input")
            val expect = fixture.getValue("expect").jsonObject
            val result = InstrumentSpec.load(input.toString().toByteArray())

            assertEquals(name, expect.getValue("accepted").jsonPrimitive.boolean, result.accepted)
            assertEquals(name, expect.getValue("issues").jsonArray.map { it.jsonPrimitive.content }, result.issues.map { it.code })
            val spec = result.spec ?: continue

            expect["surface"]?.jsonObject?.let { surface ->
                assertEquals(name, surface.getValue("radius").jsonPrimitive.double, spec.surface.radius, 0.0)
                assertEquals(name, surface.getValue("rest_radius").jsonPrimitive.double, spec.surface.restRadius, 0.0)
                assertEquals(name, surface.getValue("octave_band_radius").jsonPrimitive.double, spec.surface.octaveBandRadius, 0.0)
            }
            expect["name"]?.let { assertEquals(name, it.jsonPrimitive.content, spec.name) }
            expect["zone_count"]?.let { assertEquals(name, it.jsonPrimitive.int, spec.layout?.zones?.size) }
            expect["values"]?.jsonObject?.let { values ->
                val encoded = spec.toJson()
                for ((path, expected) in values) {
                    val want = expected.jsonPrimitive
                    val actual = encoded.at(path) as? JsonPrimitive
                    if (actual == null) {
                        fail("$name: $path is missing from the repaired instrument")
                        continue
                    }
                    when {
                        want.isString -> {
                            assertTrue("$name: $path", actual.isString)
                            assertEquals("$name: $path", want.content, actual.content)
                        }
                        want.booleanOrNull != null -> assertEquals("$name: $path", want.boolean, actual.booleanOrNull)
                        else -> assertEquals("$name: $path", want.double, actual.doubleOrNull ?: Double.NaN, 0.000001)
                    }
                }
            }
            // A repaired instrument loads cleanly the second time, and comes back the same.
            val again = InstrumentSpec.load(spec.toJson().toString().toByteArray())
            assertEquals(name, emptyList<InstrumentIssue>(), again.issues)
            assertEquals(name, spec, again.spec)
        }
    }

    /** Every issue code a fixture expects is one this loader can report. */
    @Test fun everyExpectedIssueCodeIsKnown() {
        val known = InstrumentIssue.entries.map { it.code }.toSet()
        assertEquals(InstrumentIssue.entries.size, known.size)
        val expected = SharedFiles.instrumentFixtures().flatMap { file ->
            Json.parseToJsonElement(file.readText()).jsonObject.getValue("expect").jsonObject
                .getValue("issues").jsonArray.map { it.jsonPrimitive.content }
        }.toSet()
        assertEquals(emptySet<String>(), expected - known)
    }

    private companion object {
        /** The files in `shared/instruments/fixtures` when 1.0.3 was ported. */
        const val FIXTURE_COUNT = 33
    }
}
