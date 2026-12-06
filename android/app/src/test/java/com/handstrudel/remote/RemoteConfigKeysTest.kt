package com.handstrudel.remote

import com.handstrudel.remote.RemoteConfigKeys.Kind
import com.handstrudel.support.SharedFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * The Kotlin key table equals the repo's `shared/remote-config/keys.json` (iOS
 * `testDefaultsMatchSharedKeys`): key set, types, limits and defaults.
 */
class RemoteConfigKeysTest {
    private val keys = Json.parseToJsonElement(SharedFiles.file("shared/remote-config/keys.json").readText())
        .jsonObject.getValue("keys").jsonObject

    @Test fun testDefaultsMatchSharedKeys() {
        assertEquals(keys.keys, RemoteConfigKeys.definitions.keys)
        for ((key, element) in keys) {
            val definition = element.jsonObject
            assertSameJson(key, definition["default"] ?: kotlinx.serialization.json.JsonNull, RemoteConfigKeys.defaults[key])
            val kind = RemoteConfigKeys.definitions.getValue(key).kind
            when (val type = definition.getValue("type").jsonPrimitive.content) {
                "bool" -> assertEquals(key, Kind.Bool, kind)
                "number" -> assertEquals(
                    key,
                    Kind.Number(definition.getValue("min").jsonPrimitive.double, definition.getValue("max").jsonPrimitive.double),
                    kind,
                )
                "string" -> assertEquals(key, Kind.Text(definition["max_length"]?.jsonPrimitive?.int), kind)
                "string_array" -> assertEquals(
                    key,
                    Kind.TextArray(definition.getValue("max_items").jsonPrimitive.int, definition.getValue("max_length").jsonPrimitive.int),
                    kind,
                )
                "version" -> assertEquals(key, Kind.Version, kind)
                else -> fail("$key: unknown type $type")
            }
        }
    }

    @Test fun remoteValuesDefaultsAreTheResolvedDefaults() {
        assertEquals(RemoteValues(), RemoteConfigKeys.toValues(RemoteConfigKeys.defaults, "1.0.3"))
        assertEquals(RemoteValues(), RemoteConfigKeys.toValues(RemoteConfigKeys.resolve(emptyList(), "any"), "1.0.3"))
        assertEquals(RemoteConfigKeys.DEFAULT_APP_STORE_URL, RemoteConfigKeys.appStoreUrl(RemoteConfigKeys.defaults))
    }

    @Test fun missingOrWronglyTypedValuesReadAsTheirDefault() {
        // iOS `bool(_:)`, `number(_:)`, `string(_:)`, `strings(_:)` fall back to the default.
        val values = RemoteConfigKeys.toValues(
            mapOf(RemoteConfigKeys.FEED_ENABLED to kotlinx.serialization.json.JsonPrimitive("false")),
            "1.0.3",
        )
        assertEquals(RemoteValues(), values)
    }

    @Test fun notesAndMessagesAreTrimmedAndEmptyMeansNone() {
        val resolved = RemoteConfigKeys.defaults + mapOf(
            RemoteConfigKeys.PRO_NOTE to kotlinx.serialization.json.JsonPrimitive("  Holiday sale \n"),
            RemoteConfigKeys.UPDATE_MESSAGE to kotlinx.serialization.json.JsonPrimitive("   "),
        )
        val values = RemoteConfigKeys.toValues(resolved, "1.0.3")
        assertEquals("Holiday sale", values.proNote)
        assertEquals(null, values.updateMessage)
    }
}
