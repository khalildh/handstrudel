package com.handstrudel.instruments

import com.handstrudel.support.SharedFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

// Owner: format. Helpers shared by the instrument tests. Every file is read from the repo's
// `shared/instruments` through SharedFiles, never from a copy.

internal object InstrumentTestSupport {
    /** A starter instrument as its bytes, for example `libraryBytes("note-grid")`. */
    fun libraryBytes(name: String): ByteArray = SharedFiles.file("shared/instruments/library/$name.json").readBytes()

    /** A starter instrument loaded and repaired; fails the test when it does not load. */
    fun library(name: String): InstrumentSpec =
        checkNotNull(InstrumentSpec.load(libraryBytes(name)).spec) { "$name.json did not load" }

    /** Every file of `shared/instruments/library` by its name without `.json`, sorted. */
    fun starterNames(): List<String> = SharedFiles.instrumentLibrary().map { it.name.removeSuffix(".json") }

    /** A starter instrument as JSON, for building variations. */
    fun libraryJson(name: String): JsonObject =
        Json.parseToJsonElement(libraryBytes(name).toString(Charsets.UTF_8)).jsonObject

    /** The `input` of a shared fixture, for example `fixtureInput("valid-scale-wheel")`. */
    fun fixtureInput(name: String): JsonObject =
        Json.parseToJsonElement(SharedFiles.file("shared/instruments/fixtures/$name.json").readText())
            .jsonObject.getValue("input").jsonObject

    /** Loads an instrument written as JSON text. */
    fun load(text: String): InstrumentSpec.Loaded = InstrumentSpec.load(text.toByteArray())

    /** Loads a JSON object as an instrument file. */
    fun load(json: JsonObject): InstrumentSpec.Loaded = InstrumentSpec.load(json.toString().toByteArray())

    /** `zones.0.frame.w`: object keys and list indexes, separated by dots. */
    fun JsonElement.at(path: String): JsonElement? = path.split('.').fold<String, JsonElement?>(this) { node, key ->
        when (node) {
            is JsonObject -> node[key]
            is JsonArray -> key.toIntOrNull()?.let(node::getOrNull)
            else -> null
        }
    }
}
