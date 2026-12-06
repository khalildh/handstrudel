package com.handstrudel.instruments

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

/**
 * iOS `PostInstrumentTests`, "Documents" and the file half of `testExportAndImportRoundTrip`:
 * an instrument file as it travels between posts, the account and the file system.
 */
class InstrumentDocumentTest {
    private lateinit var directory: File

    @Before fun createDirectory() {
        directory = Files.createTempDirectory("InstrumentDocumentTest").toFile()
    }

    @After fun removeDirectory() {
        directory.deleteRecursively()
    }

    private fun generated(text: String = GENERATED_JSON): InstrumentDocument = InstrumentDocument.fromBytes(text.toByteArray())

    private fun rejection(block: () -> Unit): InstrumentLoadException {
        val error = runCatching(block).exceptionOrNull()
        assertTrue("expected the loader to refuse it, got $error", error is InstrumentLoadException)
        return error as InstrumentLoadException
    }

    // ---- Documents ----

    @Test fun documentKeepsTheFileAndPlaysTheRepairedSpec() {
        val document = generated()
        assertEquals("The loader trims the name for playing…", "Orbit", document.spec.name)
        assertEquals("…and clamps the wheel.", 1.0, document.spec.surface.radius, 0.0)
        assertEquals("Orbit", document.name)
        assertEquals("The file itself is kept as received.", JsonPrimitive("  Orbit  "), document.json["name"])
        assertEquals(
            JsonArray(listOf(JsonPrimitive(1L), JsonPrimitive(2.5), JsonPrimitive("x"), JsonNull)),
            document.json["future_field"],
        )
        // Repairs live only in the spec: the file still says 1.3.
        assertEquals(JsonPrimitive(1.3), document.json.getValue("surface").jsonObject["radius"])
        assertTrue(document.isAIGenerated)
        assertFalse(InstrumentDocument.fromSpec(InstrumentTestSupport.library("split-wheel")).isAIGenerated)

        val again = InstrumentDocument.fromBytes(document.data)
        assertEquals("The compact encoding round-trips exactly.", document, again)
        assertEquals(document.hashCode(), again.hashCode())
        assertEquals(document.spec, again.spec)
        val coded = Json.decodeFromString(InstrumentDocument.serializer(), Json.encodeToString(InstrumentDocument.serializer(), document))
        assertEquals(document, coded)
    }

    @Test fun theCompactEncodingIsSortedAndStable() {
        val text = generated().data.toString(Charsets.UTF_8)
        // Keys in order at every level, no spaces, slashes as they are.
        assertTrue(text, text.startsWith("""{"ai_generated":true,"chords":{"side":"right"},"format":"handstrudel.instrument","format_version":1,"future_field":[1,2.5,"x",null],"generator":{"kind":"ai","prompt":"a wheel for small hands"},"id":"gen.orbit","name":"  Orbit  ","notes":{"octave_band":true,"source":"scale_one_octave"},"surface":{"octave_band_radius":0.7,"radius":1.3,"rest_radius":0.3,"type":"split_wheel"}}"""))
        assertFalse(text.contains('\n'))

        // The same file with its keys in another order and other spellings of the same numbers.
        val shuffled = """
            {"surface":{"type":"split_wheel","rest_radius":0.30,"radius":1.3,"octave_band_radius":0.7},
             "notes":{"octave_band":true,"source":"scale_one_octave"},"name":"  Orbit  ","id":"gen.orbit",
             "generator":{"prompt":"a wheel for small hands","kind":"ai"},"future_field":[1.0,2.5,"x",null],
             "format_version":1,"format":"handstrudel.instrument","chords":{"side":"right"},"ai_generated":true}
        """.trimIndent()
        assertEquals(generated(), generated(shuffled))
        assertEquals(text, generated(shuffled).data.toString(Charsets.UTF_8))

        val slashed = generated().edited { it["description"] = JsonPrimitive("left/right") }
        assertTrue(slashed.data.toString(Charsets.UTF_8).contains(""""description":"left/right""""))
    }

    @Test fun aSpecBecomesADocumentOfItsOwnEncoding() {
        for (name in listOf("scale-wheel", "wide-wheel", "note-grid", "floating-orbs")) {
            val spec = InstrumentTestSupport.library(name)
            val document = InstrumentDocument.fromSpec(spec)
            assertSame(spec, document.spec)
            assertEquals(name, spec, InstrumentDocument.fromBytes(document.data).spec)
            assertEquals(name, document, InstrumentDocument.fromBytes(document.data))
        }
    }

    @Test fun receivedFilesAreValidatedBeforeUse() {
        val badId = rejection { generated(GENERATED_JSON.replace("\"gen.orbit\"", "\"Not An Id\"")) }
        assertEquals(InstrumentIssue.ID_INVALID, badId.issue)
        assertEquals("This isn't a HandStrudel instrument this app can play.", badId.message)

        // The first format this build can't read (format 2, the zone surfaces, loads since 1.0.3).
        val newer = InstrumentSpec.FORMAT_VERSION + 1
        val tooNew = rejection { generated(GENERATED_JSON.replace("\"format_version\":1", "\"format_version\":$newer")) }
        assertEquals(InstrumentIssue.UNSUPPORTED_VERSION, tooNew.issue)
        assertEquals("This instrument was made with a newer HandStrudel. Update the app to play it.", tooNew.message)

        val tooLarge = rejection { InstrumentDocument.fromBytes(ByteArray(InstrumentSpec.BYTE_LIMIT + 1) { 32 }) }
        assertEquals(InstrumentIssue.TOO_LARGE, tooLarge.issue)
        assertEquals("This instrument file is too large.", tooLarge.message)

        assertEquals(InstrumentIssue.MALFORMED, rejection { InstrumentDocument.fromBytes("not json".toByteArray()) }.issue)
        assertEquals(InstrumentIssue.UNSUPPORTED_FORMAT, rejection { InstrumentDocument.fromJson(Json.parseToJsonElement("""{"format":"x"}""")) }.issue)
        // Decoding a stored document validates it too.
        assertTrue(runCatching { Json.decodeFromString(InstrumentDocument.serializer(), """{"format":"x"}""") }.isFailure)
        // The texts for every other rejection are the generic one.
        assertEquals("This isn't a HandStrudel instrument this app can play.", InstrumentLoadException(null).message)
        assertEquals("This isn't a HandStrudel instrument this app can play.", InstrumentLoadException(InstrumentIssue.ZONES_OVERLAP).message)
    }

    @Test fun remixCopyGetsItsOwnIdAndKeepsUnknownFields() {
        val copy = generated().remixCopy(suffix = "abc123")
        assertEquals("gen.orbit.remix-abc123", copy.spec.id)
        assertEquals("Orbit remix", copy.spec.name)
        assertTrue(copy.isAIGenerated)
        assertNotNull(copy.json["future_field"])
        // The original is untouched.
        assertEquals("gen.orbit", generated().spec.id)

        val long = generated().edited { it["id"] = JsonPrimitive("a".repeat(80)) }
        val longCopy = long.remixCopy(suffix = "abc123")
        assertEquals("Remix ids stay within the 80-character limit.", 80, longCopy.spec.id.length)
        assertEquals("a".repeat(67) + ".remix-abc123", longCopy.spec.id)

        // A long name is cut to the 40-character limit.
        val named = generated().edited { it["name"] = JsonPrimitive("A name that is exactly forty characters!") }
        assertEquals(40, named.spec.name.length)
        assertEquals("A name that is exactly forty characters!", named.remixCopy(suffix = "abc123").spec.name)

        // The default suffix is six lowercase characters of a UUID.
        val suffix = generated().remixCopy().spec.id.removePrefix("gen.orbit.remix-")
        assertTrue(suffix, Regex("^[0-9a-f]{6}$").matches(suffix))

        val edited = copy.setting(listOf("chords", "side"), JsonPrimitive("left")).setting("surface.rest_radius", JsonPrimitive(0.4))
        assertEquals(InstrumentSpec.Side.LEFT, edited.spec.chords.side)
        assertEquals(0.4, edited.spec.surface.restRadius, 0.0)
        assertEquals("gen.orbit.remix-abc123", edited.spec.id)
        // Edits are validated like any received file.
        assertEquals(InstrumentIssue.MALFORMED, rejection { copy.setting(listOf("chords", "side"), JsonPrimitive("up")) }.issue)
        assertEquals(InstrumentIssue.ID_INVALID, rejection { copy.edited { it["id"] = JsonPrimitive("Not An Id") } }.issue)
        // A path through something that is not an object changes nothing.
        assertEquals(copy, copy.setting(listOf("name", "first"), JsonPrimitive("x")))
        // A missing object on the way is created (and the loader ignores what it does not know).
        val added = copy.setting(listOf("x_future", "depth"), JsonPrimitive(3))
        assertEquals(JsonObject(mapOf("depth" to JsonPrimitive(3))), added.json["x_future"])
    }

    @Test fun aiGeneratedIsReadFromEitherMarker() {
        val plain = InstrumentTestSupport.fixtureInput("valid-scale-wheel")
        assertFalse(InstrumentDocument.fromJson(plain).isAIGenerated)
        assertTrue(InstrumentDocument.fromJson(JsonObject(plain + ("ai_generated" to JsonPrimitive(true)))).isAIGenerated)
        assertFalse(InstrumentDocument.fromJson(JsonObject(plain + ("ai_generated" to JsonPrimitive(false)))).isAIGenerated)
        val byGenerator = JsonObject(plain + ("generator" to JsonObject(mapOf("kind" to JsonPrimitive("ai")))))
        assertTrue(InstrumentDocument.fromJson(byGenerator).isAIGenerated)
        // The spec only reads `ai_generated`; the document reads both.
        assertFalse(InstrumentDocument.fromJson(byGenerator).spec.isAIGenerated)
        val byHand = JsonObject(plain + ("generator" to JsonObject(mapOf("kind" to JsonPrimitive("human")))))
        assertFalse(InstrumentDocument.fromJson(byHand).isAIGenerated)
    }

    // ---- Files ----

    @Test fun exportAndImportRoundTrip() {
        val document = generated()
        val file = document.exportFile(directory)
        assertEquals(InstrumentDocument.FILE_EXTENSION, file.extension)
        assertEquals("handstrudel-instrument", InstrumentDocument.FILE_EXTENSION)
        assertEquals("Orbit", file.nameWithoutExtension)
        assertTrue(file.parentFile!!.name.startsWith("instrument-export-"))
        assertEquals(directory, file.parentFile!!.parentFile)
        assertTrue(InstrumentDocument.isInstrumentFile(file.name))
        assertEquals("Exported files import exactly.", document, InstrumentDocument.importBytes(file.readBytes()))

        // Pretty-printed, keys sorted, readable by any HandStrudel app.
        val text = file.readText()
        assertTrue(text.contains('\n'))
        val keys = Regex("^ {4}\"([a-z_]+)\"", RegexOption.MULTILINE).findAll(text).map { it.groupValues[1] }.toList()
        assertEquals(
            listOf("ai_generated", "chords", "format", "format_version", "future_field", "generator", "id", "name", "notes", "surface"),
            Json.parseToJsonElement(text).jsonObject.keys.toList(),
        )
        assertTrue(keys.toString(), keys == keys.sorted())
        // Nothing is left beside the file.
        assertEquals(listOf(file.name), file.parentFile!!.list()!!.toList())

        // Two exports never collide.
        assertNotEquals(file.parentFile, document.exportFile(directory).parentFile)
    }

    @Test fun exportedFileNamesAreSafe() {
        fun exportedName(name: String) =
            generated().edited { it["name"] = JsonPrimitive(name) }.exportFile(directory).name
        assertEquals("AB.handstrudel-instrument", exportedName("A/B"))
        assertEquals("Lead Pad.handstrudel-instrument", exportedName(" Lead: Pad? "))
        assertEquals("Instrument.handstrudel-instrument", exportedName("<>|*"))
        assertEquals("50 off.handstrudel-instrument", exportedName("50% \"off\""))
    }

    @Test fun importAllowsPrettyFilesUpToFourTimesTheLoaderLimit() {
        assertEquals(16 * 1024, InstrumentSpec.BYTE_LIMIT)
        // Padded with whitespace to just under 64 KB: the compact form is what the loader measures.
        val padded = GENERATED_JSON + " ".repeat(InstrumentSpec.BYTE_LIMIT * 4 - GENERATED_JSON.toByteArray().size)
        assertEquals(InstrumentSpec.BYTE_LIMIT * 4, padded.toByteArray().size)
        assertEquals(generated(), InstrumentDocument.importBytes(padded.toByteArray()))
        // The same bytes are too large as a post (a received file is measured as it arrives).
        assertEquals(InstrumentIssue.TOO_LARGE, rejection { InstrumentDocument.fromBytes(padded.toByteArray()) }.issue)

        val over = rejection { InstrumentDocument.importBytes((padded + " ").toByteArray()) }
        assertEquals(InstrumentIssue.TOO_LARGE, over.issue)
        assertEquals("This instrument file is too large.", over.message)

        // Imported files are validated by the loader.
        assertEquals(InstrumentIssue.MALFORMED, rejection { InstrumentDocument.importBytes(GENERATED_JSON.replace("split_wheel", "hexagon").toByteArray()) }.issue)
        assertEquals(InstrumentIssue.MALFORMED, rejection { InstrumentDocument.importBytes("not json".toByteArray()) }.issue)
        // A file whose compact form is still over 16 KB is too large.
        val heavy = generated().json + ("x_padding" to JsonPrimitive("x".repeat(InstrumentSpec.BYTE_LIMIT)))
        assertEquals(InstrumentIssue.TOO_LARGE, rejection { InstrumentDocument.importBytes(JsonObject(heavy).toString().toByteArray()) }.issue)
    }

    @Test fun instrumentFilesAreKnownByTheirExtension() {
        assertTrue(InstrumentDocument.isInstrumentFile("Orbit.handstrudel-instrument"))
        assertTrue(InstrumentDocument.isInstrumentFile("ORBIT.HANDSTRUDEL-INSTRUMENT"))
        assertFalse(InstrumentDocument.isInstrumentFile("Orbit.json"))
        assertFalse(InstrumentDocument.isInstrumentFile("handstrudel-instrument"))
        assertEquals("application/vnd.handstrudel.instrument+json", InstrumentDocument.MIME_TYPE)
    }

    // ---- Posted instruments ----

    @Test fun aPostedInstrumentRoundTripsThroughJson() {
        val source = UUID.fromString("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b")
        val posted = PostedInstrument(generated(), source)
        val text = Json.encodeToString(PostedInstrument.serializer(), posted)
        val tree = Json.parseToJsonElement(text).jsonObject
        assertEquals(setOf("document", "sourceVideoId"), tree.keys)
        // The document is posted as received, unknown fields included.
        assertEquals(generated().json, tree["document"])
        assertEquals(JsonPrimitive("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b"), tree["sourceVideoId"])
        assertEquals(posted, Json.decodeFromString(PostedInstrument.serializer(), text))

        // Without a source post.
        val own = PostedInstrument(generated())
        assertNull(own.sourceVideoId)
        assertEquals(own, Json.decodeFromString(PostedInstrument.serializer(), Json.encodeToString(PostedInstrument.serializer(), own)))
        assertNotEquals(own, posted)
        assertEquals(own, Json.decodeFromString(PostedInstrument.serializer(), """{"document":${generated().json}}"""))
    }

    private companion object {
        /** A valid instrument with fields this app version doesn't read (an AI marker, a future field). */
        const val GENERATED_JSON =
            """{"format":"handstrudel.instrument","format_version":1,"id":"gen.orbit","name":"  Orbit  ","ai_generated":true,"generator":{"kind":"ai","prompt":"a wheel for small hands"},"future_field":[1,2.5,"x",null],"surface":{"type":"split_wheel","radius":1.3,"rest_radius":0.3,"octave_band_radius":0.7},"chords":{"side":"right"},"notes":{"source":"scale_one_octave","octave_band":true}}"""
    }
}
