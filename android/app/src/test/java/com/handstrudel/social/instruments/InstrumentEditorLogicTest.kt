package com.handstrudel.social.instruments

import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.ui.social.instruments.InstrumentEditorLogic
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

/** The instrument editor's save (docs/android-1.0.3-parity.md 1.4 "Editor"; iOS `InstrumentEditorView.apply()`). */
class InstrumentEditorLogicTest {
    private val document = InstrumentSamples.generated()

    @Test fun theFiveFieldsAreSetAndTheRadiiRounded() {
        val edited = InstrumentEditorLogic.editedDocument(document, "Small hands", false, false, 0.876, 0.444)
        val json = edited.json
        assertEquals(JsonPrimitive("Small hands"), json["name"])
        assertEquals(JsonPrimitive("left"), (json["chords"] as JsonObject)["side"])
        assertEquals(JsonPrimitive(false), (json["notes"] as JsonObject)["octave_band"])
        val surface = json["surface"] as JsonObject
        assertEquals(0.88, (surface["radius"] as JsonPrimitive).content.toDouble(), 0.0)
        assertEquals(0.44, (surface["rest_radius"] as JsonPrimitive).content.toDouble(), 0.0)
        // The result is a validated document that plays the edits.
        assertEquals("Small hands", edited.spec.name)
        assertEquals(InstrumentSpec.Side.LEFT, edited.spec.chords.side)
        assertFalse(edited.spec.notes.octaveBand)
        assertEquals(0.88, edited.spec.surface.radius, 1e-9)
        assertEquals(0.44, edited.spec.surface.restRadius, 1e-9)
        assertEquals(edited, InstrumentDocument.fromBytes(edited.data))
    }

    @Test fun unknownFieldsAndTheAiMarkerAreKept() {
        val edited = InstrumentEditorLogic.editedDocument(document, "Orbit", true, true, 1.0, 0.36)
        assertNotNull(edited.json["future_field"])
        assertNotNull(edited.json["generator"])
        assertTrue(edited.isAIGenerated)
        assertEquals(document.json["id"], edited.json["id"])
        assertEquals(JsonPrimitive(0.7), (edited.json["surface"] as JsonObject)["octave_band_radius"])
    }

    @Test fun roundingIsTwoDecimalsHalfAwayFromZero() {
        assertEquals(0.38, InstrumentEditorLogic.roundTwo(0.375), 1e-12)
        assertEquals(0.5, InstrumentEditorLogic.roundTwo(0.499999), 1e-12)
        assertEquals(1.0, InstrumentEditorLogic.roundTwo(0.999), 1e-12)
        assertEquals(-0.38, InstrumentEditorLogic.roundTwo(-0.375), 1e-12)
        assertEquals(0.2, InstrumentEditorLogic.roundTwo(0.2), 1e-12)
        // A whole value is written as a whole number, like iOS's `InstrumentJSON`.
        val whole = InstrumentEditorLogic.editedDocument(document, "Orbit", true, true, 1.0, 0.36)
        assertEquals("1", ((whole.json["surface"] as JsonObject)["radius"] as JsonPrimitive).content)
    }

    @Test fun theFieldsStartFromThePlayedSpec() {
        // The repaired spec, not the raw file: the radius 1.3 in the file plays as 1.0.
        val fields = InstrumentEditorLogic.Fields.of(document.spec)
        assertEquals(InstrumentEditorLogic.Fields("Orbit", true, true, 1.0, 0.3), fields)
        assertEquals(
            InstrumentEditorLogic.editedDocument(document, "Orbit", true, true, 1.0, 0.3),
            InstrumentEditorLogic.editedDocument(document, fields),
        )
    }

    @Test fun anEmptyNameIsRefusedByTheLoader() {
        val error = runCatching { InstrumentEditorLogic.editedDocument(document, "   ", true, true, 1.0, 0.36) }.exceptionOrNull()
        assertNotNull(error)
        assertEquals("This isn't a HandStrudel instrument this app can play.", error?.message)
    }

    @Test fun theRemixLineNamesTheSource() {
        val now = Instant.now()
        fun item(kind: MyInstrument.Kind, user: String?) = MyInstrument(UUID.randomUUID(), document, kind, null, user, now, now)
        assertEquals("Remix of @ana's instrument", InstrumentEditorLogic.remixLine(item(MyInstrument.Kind.REMIXED, "ana")))
        assertNull(InstrumentEditorLogic.remixLine(item(MyInstrument.Kind.REMIXED, null)))
        assertNull(InstrumentEditorLogic.remixLine(item(MyInstrument.Kind.CREATED, "ana")))
    }
}
