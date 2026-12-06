package com.handstrudel.remote

import com.handstrudel.remote.RemoteConfigKeys.Kind
import com.handstrudel.support.SharedFiles
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** iOS `RemoteConfigTests.testResolveFixtures` and the normalisation rules of `RemoteConfigKeys.normalize`. */
class RemoteConfigResolveTest {
    private val install = "2F6C9A7E-1B4D-4C11-9E0A-5D2B7C3E8F10"

    private fun row(id: Long, key: String, value: JsonElement, rollout: Int = 100, priority: Int = 0) =
        RemoteRow(id, key, value, rollout, priority)

    @Test fun testResolveFixtures() {
        val file = Json.parseToJsonElement(SharedFiles.file("shared/remote-config/fixtures/resolve.json").readText()).jsonObject
        val cases = file.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (item in cases) {
            val case = item.jsonObject
            val name = case.getValue("name").jsonPrimitive.content
            val rows = RemoteConfig.json.decodeFromJsonElement(ListSerializer(RemoteRow.serializer()), case.getValue("rows"))
            val values = RemoteConfigKeys.resolve(rows, case.getValue("install_id").jsonPrimitive.content)
            assertNull(name, values["unknown.key"])
            val expect = case.getValue("expect").jsonObject
            assertTrue(expect.isNotEmpty())
            for ((key, expected) in expect) {
                // `null` in the fixture means "no value": a version key with nothing set.
                assertSameJson("$name: $key", expected, values[key] ?: JsonNull)
            }
        }
    }

    @Test fun unknownKeysAreIgnored() {
        val values = RemoteConfigKeys.resolve(listOf(row(1, "unknown.key", JsonPrimitive(true))), install)
        assertNull(values["unknown.key"])
        assertEquals(RemoteConfigKeys.defaults.keys, values.keys)
    }

    @Test fun testWronglyTypedValuesKeepTheDefault() {
        val values = RemoteConfigKeys.resolve(
            listOf(
                row(1, RemoteConfigKeys.FEED_ENABLED, JsonPrimitive("false")),
                row(2, RemoteConfigKeys.FEED_PAGE_SIZE, JsonPrimitive(3)),
                row(3, RemoteConfigKeys.PRO_FEATURES, JsonPrimitive("one")),
                row(4, RemoteConfigKeys.PRO_TITLE, JsonPrimitive(true)),
                row(5, RemoteConfigKeys.REMOTE_INSTRUMENTS, JsonPrimitive(0)),
                row(6, RemoteConfigKeys.MINIMUM_VERSION, JsonPrimitive(2)),
            ),
            install,
        )
        val typed = RemoteConfigKeys.toValues(values, "1.0.3")
        assertTrue(typed.feedEnabled)
        assertEquals("numbers are clamped", 5, typed.feedPageSize)
        assertEquals(4, typed.proFeatures.size)
        assertEquals("Pro", typed.proTitle)
        assertTrue(typed.remoteInstrumentsEnabled)
        assertEquals(UpdateRequirement.None, typed.updateRequirement)
    }

    @Test fun numbersRoundHalfAwayFromZeroThenClamp() {
        val kind = Kind.Number(-100.0, 100.0)
        fun normalized(value: Double) = (RemoteConfigKeys.normalize(JsonPrimitive(value), "k", kind) as JsonPrimitive).numberOrNull()
        assertEquals(13.0, normalized(12.6))
        assertEquals(13.0, normalized(12.5))
        assertEquals(12.0, normalized(12.4))
        assertEquals(-1.0, normalized(-0.5))
        assertEquals(-13.0, normalized(-12.5))
        assertEquals(0.0, normalized(0.49999999999999994))
        assertEquals(100.0, normalized(1e9))
        assertEquals(-100.0, normalized(-1e9))
        assertNull(RemoteConfigKeys.normalize(JsonPrimitive(Double.NaN), "k", kind))
        assertNull(RemoteConfigKeys.normalize(JsonPrimitive("12"), "k", kind))
        assertNull(RemoteConfigKeys.normalize(JsonPrimitive(true), "k", kind))
    }

    @Test fun stringsAreCutToTheirLimitInCharacters() {
        val title = RemoteConfigKeys.normalize(JsonPrimitive("x".repeat(50)), RemoteConfigKeys.PRO_TITLE, Kind.Text(40))
        assertEquals("x".repeat(40), (title as JsonPrimitive).content)
        // A character is a grapheme (Swift `String.prefix`): a flag counts once.
        val flags = RemoteConfigKeys.normalize(JsonPrimitive("🇫🇷".repeat(3)), "k", Kind.Text(2))
        assertEquals("🇫🇷".repeat(2), (flags as JsonPrimitive).content)
        // No limit: kept whole.
        val long = "https://apps.apple.com/" + "a".repeat(500)
        assertEquals(long, (RemoteConfigKeys.normalize(JsonPrimitive(long), RemoteConfigKeys.APP_STORE_URL, Kind.Text(null)) as JsonPrimitive).content)
    }

    @Test fun stringArraysAreCutAndAMixedArrayIsRejected() {
        val kind = Kind.TextArray(maxItems = 6, maxLength = 80)
        val items = JsonArray((1..8).map { JsonPrimitive("y".repeat(90)) })
        val cut = RemoteConfigKeys.normalize(items, RemoteConfigKeys.PRO_FEATURES, kind) as JsonArray
        assertEquals(6, cut.size)
        assertTrue(cut.all { it.jsonPrimitive.content == "y".repeat(80) })
        assertNull(RemoteConfigKeys.normalize(JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive(2))), RemoteConfigKeys.PRO_FEATURES, kind))
        assertNull(RemoteConfigKeys.normalize(JsonArray(listOf(JsonPrimitive("a"), JsonNull)), RemoteConfigKeys.PRO_FEATURES, kind))
        assertEquals(0, (RemoteConfigKeys.normalize(JsonArray(emptyList()), RemoteConfigKeys.PRO_FEATURES, kind) as JsonArray).size)
    }

    @Test fun theAppStoreUrlMustBeAnAppStoreLink() {
        val kind = Kind.Text(null)
        assertNull(RemoteConfigKeys.normalize(JsonPrimitive("https://example.com/evil"), RemoteConfigKeys.APP_STORE_URL, kind))
        assertNull(RemoteConfigKeys.normalize(JsonPrimitive("http://apps.apple.com/app/id1"), RemoteConfigKeys.APP_STORE_URL, kind))
        assertEquals(
            "https://apps.apple.com/us/app/handstrudel/id6764415289",
            (RemoteConfigKeys.normalize(JsonPrimitive("https://apps.apple.com/us/app/handstrudel/id6764415289"), RemoteConfigKeys.APP_STORE_URL, kind) as JsonPrimitive).content,
        )
        // The prefix rule is only for that key.
        assertEquals(
            "https://example.com/evil",
            (RemoteConfigKeys.normalize(JsonPrimitive("https://example.com/evil"), RemoteConfigKeys.UPDATE_MESSAGE, Kind.Text(200)) as JsonPrimitive).content,
        )
    }

    @Test fun versionsAcceptAVersionStringOrNull() {
        assertEquals(JsonNull, RemoteConfigKeys.normalize(JsonNull, RemoteConfigKeys.MINIMUM_VERSION, Kind.Version))
        assertEquals(JsonPrimitive("1.0.4"), RemoteConfigKeys.normalize(JsonPrimitive("1.0.4"), RemoteConfigKeys.MINIMUM_VERSION, Kind.Version))
        assertNull(RemoteConfigKeys.normalize(JsonPrimitive("1.0.x"), RemoteConfigKeys.MINIMUM_VERSION, Kind.Version))
        // A null row wins over a lower-priority version: "no minimum".
        val values = RemoteConfigKeys.resolve(
            listOf(
                row(1, RemoteConfigKeys.MINIMUM_VERSION, JsonPrimitive("9.0.0"), priority = 0),
                row(2, RemoteConfigKeys.MINIMUM_VERSION, JsonNull, priority = 1),
            ),
            install,
        )
        assertEquals(JsonNull, values[RemoteConfigKeys.MINIMUM_VERSION])
        assertEquals(UpdateRequirement.None, RemoteConfigKeys.toValues(values, "1.0.3").updateRequirement)
    }

    @Test fun aJsonNullValueDecodesFromTheWire() {
        val rows = RemoteConfig.json.decodeFromString(
            ListSerializer(RemoteRow.serializer()),
            """[{"id":1,"key":"update.minimum_version","value":null,"rollout_percent":100,"priority":0,"extra":1}]""",
        )
        assertEquals(JsonNull, rows.single().value)
    }

    @Test fun tiesOnPriorityGoToTheNewestRow() {
        val values = RemoteConfigKeys.resolve(
            listOf(
                row(7, RemoteConfigKeys.PRO_TITLE, JsonPrimitive("Older")),
                row(9, RemoteConfigKeys.PRO_TITLE, JsonPrimitive("Newest")),
                row(8, RemoteConfigKeys.PRO_TITLE, JsonPrimitive("Middle")),
            ),
            install,
        )
        assertEquals("Newest", values.getValue(RemoteConfigKeys.PRO_TITLE).jsonPrimitive.content)
    }
}
