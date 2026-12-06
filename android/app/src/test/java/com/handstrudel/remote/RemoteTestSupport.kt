package com.handstrudel.remote

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.fail

/** JSON equality the way iOS `JSONValue` compares: numbers by value (`10` equals `10.0`). */
internal fun sameJson(a: JsonElement?, b: JsonElement?): Boolean = when {
    a == null || b == null -> a == b
    a is JsonNull || b is JsonNull -> a is JsonNull && b is JsonNull
    a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { sameJson(a[it], b[it]) }
    a is JsonObject && b is JsonObject -> a.keys == b.keys && a.keys.all { sameJson(a[it], b[it]) }
    a is JsonPrimitive && b is JsonPrimitive -> when {
        a.isString || b.isString -> a.isString && b.isString && a.content == b.content
        a.numberOrNull() != null && b.numberOrNull() != null -> a.numberOrNull() == b.numberOrNull()
        else -> a.content == b.content
    }
    else -> false
}

internal fun assertSameJson(message: String, expected: JsonElement?, actual: JsonElement?) {
    if (!sameJson(expected, actual)) fail("$message: expected <$expected> but was <$actual>")
}

/** A test clock in epoch milliseconds. */
internal class FakeClock(var now: Long = 1_000_000_000L) {
    val read: () -> Long = { now }
}
