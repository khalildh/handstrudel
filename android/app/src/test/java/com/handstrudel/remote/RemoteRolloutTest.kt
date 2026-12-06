package com.handstrudel.remote

import com.handstrudel.support.SharedFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** iOS `RemoteConfigTests.testBucketFixtures` and `testRaisingARolloutOnlyAddsInstalls`. */
class RemoteRolloutTest {
    @Test fun testBucketFixtures() {
        val file = Json.parseToJsonElement(SharedFiles.file("shared/remote-config/fixtures/buckets.json").readText()).jsonObject
        val cases = file.getValue("cases").jsonArray
        assertTrue(cases.size >= 15)
        for (item in cases) {
            val case = item.jsonObject
            val key = case.getValue("key").jsonPrimitive.content
            val install = case.getValue("install_id").jsonPrimitive.content
            assertEquals("$key $install", case.getValue("bucket").jsonPrimitive.int, RemoteRollout.bucket(key, install))
        }
    }

    @Test fun testRaisingARolloutOnlyAddsInstalls() {
        val installs = List(500) { UUID.randomUUID().toString().uppercase() }
        var previous = emptySet<String>()
        for (percent in listOf(0, 5, 25, 50, 100)) {
            val included = installs.filter { RemoteRollout.includes("feed.enabled", it, percent) }.toSet()
            assertTrue("$percent%", included.containsAll(previous))
            previous = included
        }
        assertEquals(500, previous.size)
        val tenPercent = installs.count { RemoteRollout.includes("feed.page_size", it, 10) }
        assertTrue("roughly 10% of 500, got $tenPercent", tenPercent in 20..80)
    }

    @Test fun bucketsAreAlwaysZeroToNinetyNine() {
        repeat(1000) {
            val bucket = RemoteRollout.bucket("store.pro_note", UUID.randomUUID().toString())
            assertTrue(bucket in 0..99)
        }
        // The id is used as is: case matters.
        val upper = RemoteRollout.bucket("feed.enabled", "2F6C9A7E-1B4D-4C11-9E0A-5D2B7C3E8F10")
        val lower = RemoteRollout.bucket("feed.enabled", "2f6c9a7e-1b4d-4c11-9e0a-5d2b7c3e8f10")
        assertTrue(upper != lower)
    }
}
