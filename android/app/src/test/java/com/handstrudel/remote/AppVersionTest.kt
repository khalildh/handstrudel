package com.handstrudel.remote

import com.handstrudel.support.SharedFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** iOS `RemoteConfigTests.testVersionFixtures` and `testUpdateRequirement`, on `shared/remote-config/fixtures/versions.json`. */
class AppVersionTest {
    private val file = Json.parseToJsonElement(SharedFiles.file("shared/remote-config/fixtures/versions.json").readText()).jsonObject

    @Test fun testVersionFixtures() {
        val parse = file.getValue("parse").jsonArray
        check(parse.isNotEmpty())
        for (item in parse) {
            val input = item.jsonObject.getValue("input").jsonPrimitive.content
            val parts = item.jsonObject["parts"]
            val expected = if (parts == null || parts == JsonNull) null else parts.jsonArray.map { it.jsonPrimitive.int }
            assertEquals(input, expected, AppVersion.parse(input)?.parts)
        }
        val compare = file.getValue("compare").jsonArray
        check(compare.isNotEmpty())
        for (item in compare) {
            val a = checkNotNull(AppVersion.parse(item.jsonObject.getValue("a").jsonPrimitive.content))
            val b = checkNotNull(AppVersion.parse(item.jsonObject.getValue("b").jsonPrimitive.content))
            val result = if (a < b) -1 else if (a == b) 0 else 1
            assertEquals("${a.parts} vs ${b.parts}", item.jsonObject.getValue("result").jsonPrimitive.int, result)
        }
    }

    @Test fun piecesAreOneToSixAsciiDigits() {
        assertEquals(listOf(123456, 0, 0), AppVersion.parse("123456")?.parts)
        assertNull(AppVersion.parse("1234567"))
        assertNull(AppVersion.parse("1.0."))
        assertNull(AppVersion.parse(".1"))
        assertNull(AppVersion.parse("1.٣"))   // Arabic-Indic digit: not ASCII
        assertNull(AppVersion.parse(" 1.0"))
        assertNull(AppVersion.parse("+1"))
        assertEquals(listOf(1, 0, 3), AppVersion.parse("01.00.003")?.parts)
    }

    @Test fun testUpdateRequirement() {
        assertEquals(UpdateRequirement.Required("1.0.2"), updateRequirement("1.0.1", "1.0.2", "1.0.3"))
        assertEquals(UpdateRequirement.Recommended("1.0.3"), updateRequirement("1.0.2", "1.0.2", "1.0.3"))
        assertEquals(UpdateRequirement.None, updateRequirement("1.0.3", "1.0.2", "1.0.3"))
        assertEquals(UpdateRequirement.None, updateRequirement("1.0.10", "1.0.9", null))
        assertEquals(UpdateRequirement.None, updateRequirement("1.0.3", null, null))
        assertEquals(UpdateRequirement.Recommended("2"), updateRequirement("1.0.3", "garbage", "2"))
        // An unparseable build version is never blocked.
        assertEquals(UpdateRequirement.None, updateRequirement("dev", "9.9.9", null))
    }
}
