package com.handstrudel.instruments

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.math.floor

// Owner: format (docs/android-1.0.3-parity.md 3.2). Created by the 1.0.3 seams commit.
//
// Reads instrument JSON with the rules of Swift's `JSONDecoder`, which the iOS loader gets
// from `Codable` (`iOS/Models/InstrumentSpec.swift`, `InstrumentLayout.swift`): a missing key
// or JSON null is "absent"; a value of the wrong type, or outside an enum's vocabulary, fails
// the whole decode (the loader then reports `malformed`). Unknown keys are ignored.

/** A value the instrument decoder cannot accept. The loader turns it into `malformed`. */
internal class InstrumentDecodeException(message: String) : Exception(message)

internal object InstrumentJsonReader {
    fun fail(message: String): Nothing = throw InstrumentDecodeException(message)

    private fun JsonObject.present(key: String): JsonElement? = this[key]?.takeIf { it !is JsonNull }

    fun JsonObject.objOrNull(key: String): JsonObject? =
        present(key)?.let { it as? JsonObject ?: fail("$key is not an object") }

    fun JsonObject.obj(key: String): JsonObject = objOrNull(key) ?: fail("$key is missing")

    fun JsonObject.arrayOrNull(key: String): JsonArray? =
        present(key)?.let { it as? JsonArray ?: fail("$key is not an array") }

    fun JsonObject.array(key: String): JsonArray = arrayOrNull(key) ?: fail("$key is missing")

    fun JsonObject.stringOrNull(key: String): String? = present(key)?.let { value ->
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fail("$key is not a string")
    }

    fun JsonObject.string(key: String): String = stringOrNull(key) ?: fail("$key is missing")

    fun JsonObject.boolOrNull(key: String): Boolean? = present(key)?.let { value ->
        val primitive = (value as? JsonPrimitive)?.takeIf { !it.isString } ?: fail("$key is not a boolean")
        when (primitive.content) {
            "true" -> true
            "false" -> false
            else -> fail("$key is not a boolean")
        }
    }

    fun JsonObject.bool(key: String): Boolean = boolOrNull(key) ?: fail("$key is missing")

    fun JsonObject.doubleOrNull(key: String): Double? = present(key)?.let { number(it) ?: fail("$key is not a number") }

    fun JsonObject.double(key: String): Double = doubleOrNull(key) ?: fail("$key is missing")

    /**
     * Swift decodes an `Int` from any JSON number with a whole value (`2`, `2.0`, `2e0`) and
     * fails on a fraction. Swift's `Int` is 64-bit; values outside Kotlin's `Int` saturate,
     * which the range checks that follow treat the same way.
     */
    fun JsonObject.intOrNull(key: String): Int? = present(key)?.let { value ->
        val number = number(value) ?: fail("$key is not a number")
        if (number != floor(number) || abs(number) >= 9.2e18) fail("$key is not a whole number")
        number.coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).toInt()
    }

    fun JsonObject.int(key: String): Int = intOrNull(key) ?: fail("$key is missing")

    /** An enum by its JSON name; a name outside [entries] fails the decode. */
    fun <E> JsonObject.oneOfOrNull(key: String, entries: List<E>, raw: (E) -> String): E? =
        stringOrNull(key)?.let { name -> entries.firstOrNull { raw(it) == name } ?: fail("$key has an unknown value") }

    fun <E> JsonObject.oneOf(key: String, entries: List<E>, raw: (E) -> String): E =
        oneOfOrNull(key, entries, raw) ?: fail("$key is missing")

    /** A JSON number (never a string or a boolean) as a finite double, or null. */
    fun number(element: JsonElement): Double? {
        val primitive = (element as? JsonPrimitive)?.takeIf { !it.isString } ?: return null
        if (primitive.content == "true" || primitive.content == "false") return null
        return primitive.content.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /**
     * A double the way Swift's `JSONEncoder` writes it: whole values without a fraction
     * (`1`, not `1.0`), so a re-encoded instrument reads the same on both platforms.
     */
    fun jsonNumber(value: Double): JsonPrimitive =
        if (value.isFinite() && value == floor(value) && abs(value) < 1e15) JsonPrimitive(value.toLong()) else JsonPrimitive(value)
}
