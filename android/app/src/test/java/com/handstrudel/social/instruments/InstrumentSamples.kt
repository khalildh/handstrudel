package com.handstrudel.social.instruments

import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.support.SharedFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject

/** Sample instruments for sharing's tests. */
object InstrumentSamples {
    /**
     * iOS `PostInstrumentTests.generatedJSON`: a valid instrument with fields this app version
     * doesn't read (an AI marker, a future field) and values the loader repairs.
     */
    const val GENERATED_JSON = """
    {"format":"handstrudel.instrument","format_version":1,"id":"gen.orbit","name":"  Orbit  ",
     "ai_generated":true,"generator":{"kind":"ai","prompt":"a wheel for small hands"},"future_field":[1,2.5,"x",null],
     "surface":{"type":"split_wheel","radius":1.3,"rest_radius":0.3,"octave_band_radius":0.7},
     "chords":{"side":"right"},"notes":{"source":"scale_one_octave","octave_band":true}}
    """

    fun generated(): InstrumentDocument = InstrumentDocument.fromBytes(GENERATED_JSON.trimIndent().toByteArray())

    /** The `input` of a file in `shared/instruments/fixtures`. */
    fun fixtureInput(name: String): JsonElement =
        Json.parseToJsonElement(SharedFiles.file("shared/instruments/fixtures/$name").readText()).jsonObject.getValue("input")

    /** The `input` of `shared/instruments/fixtures/<name>` as a document, with a new id so it is not a built-in. */
    fun fixtureDocument(name: String, id: String = "community.sample"): InstrumentDocument =
        InstrumentDocument.fromJson(fixtureInput(name)).edited { it["id"] = kotlinx.serialization.json.JsonPrimitive(id) }
}
