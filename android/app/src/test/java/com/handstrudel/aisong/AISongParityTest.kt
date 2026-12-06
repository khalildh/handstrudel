package com.handstrudel.aisong

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fallback edge cases where Android and iOS must behave the same (docs/ai-songs.md 2.1,
 * 2.5 step 2, 2.15 and 4.2). The same cases as iOS `AISongTests.testEdgeCaseFallbacksMatchAndroid`
 * on release/1.0.2-songs.
 */
class AISongParityTest {
    private fun JsonObject.with(key: String, value: JsonElement?): JsonObject =
        JsonObject(if (value == null) this - key else this + (key to value))

    private fun strings(vararg values: String) = JsonArray(values.map { JsonPrimitive(it) })

    private fun consentStatus(change: (JsonObject) -> JsonObject): AISongStatus {
        val status = AISongFixtures["status_signed_in"]
        val consent = status["consent"]!!.jsonObject
        return AISongStatus.decode(status.with("consent", change(consent)))!!
    }

    @Test fun consentTitleAgreeAndLinksFallBack() {
        val noTitle = consentStatus { it.with("title", null) }
        assertTrue(noTitle.available)
        assertEquals("Before you make an AI song", noTitle.consent!!.title)
        val blankTitle = consentStatus { it.with("title", JsonPrimitive("  ")) }
        assertEquals(AISongConsent.DEFAULT_TITLE, blankTitle.consent!!.title)
        val noAgree = consentStatus { it.with("agree", JsonPrimitive(" ")) }
        assertEquals("I'm 18 or older. Send my takes to Suno", noAgree.consent!!.agree)
        val noLinks = consentStatus { it.with("links", null) }
        assertEquals(emptyList<AISongConsentLink>(), noLinks.consent!!.links)
    }

    @Test fun consentWithoutTextDoesNotDecode() {
        val refused: List<(JsonObject) -> JsonObject> = listOf(
            { it.with("body", null) },
            { it.with("body", JsonArray(emptyList())) },
            { it.with("body", strings("", "  ")) },
            { it.with("body", JsonPrimitive("One paragraph")) },
            { it.with("version", null) },
        )
        for (change in refused) {
            val decoded = consentStatus(change)
            assertNull(decoded.consent)
            assertFalse(decoded.available)
        }
        // One non-blank paragraph is enough; blank ones beside it are kept as sent.
        val oneParagraph = consentStatus { it.with("body", strings(" ", "AI songs are made by Suno.")) }
        assertTrue(oneParagraph.available)
        assertEquals(listOf(" ", "AI songs are made by Suno."), oneParagraph.consent!!.body)
    }

    @Test fun allowanceNeedsResetsAt() {
        val status = AISongFixtures["status_signed_in"]
        val allowance = status["allowance"]!!.jsonObject.with("resets_at", null)
        val decoded = AISongStatus.decode(status.with("allowance", allowance))!!
        assertNull(decoded.allowance)
        assertFalse(decoded.available)
    }

    @Test fun allowanceUsedWithoutAllowanceHidesTheServerText() {
        assertEquals("You've made your AI songs for this month.", AISongText.messageFor("ALLOWANCE_USED", "Server words.", null))
        val signedOut = AISongFixtures.status("status_signed_out_available")
        assertNull(signedOut.allowance)
        assertEquals("You've made your AI songs for this month.", AISongText.messageFor("ALLOWANCE_USED", "Server words.", signedOut))
    }

    @Test fun dayFullWithoutResetTime() {
        assertEquals("Today's AI songs are all taken. Try again tomorrow.", AISongText.dailyFull(null))
        val signedIn = AISongFixtures.status("status_signed_in").copy(dailyResetsAt = null)
        assertEquals("Today's AI songs are all taken. Try again tomorrow.", AISongText.messageFor("DAILY_CAP", null, signedIn))
    }

    @Test fun plusNoteWithoutLimitLeavesItsSentenceOut() {
        assertEquals(
            "A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro.",
            AISongCopy().plusNote(null),
        )
        assertTrue(AISongCopy().plusNote(3).startsWith("Make up to 3 AI songs a month"))
        assertEquals("First. Last", AISongCopy.withoutLimitSentence("First. Up to {limit} songs. Last"))
        assertEquals("", AISongCopy.withoutLimitSentence("Up to {limit} songs"))
        assertEquals("No marker.", AISongCopy.withoutLimitSentence("No marker."))
    }

    @Test fun fileExtensionFollowsExtThenContentTypeThenBin() {
        fun ext(build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): String {
            val version = buildJsonObject { put("n", 1); build() }
            val job = AISongFixtures.job("get_response_ready")
            val raw = AISongFixtures["get_response_ready"]["job"]!!.jsonObject
                .with("versions", JsonArray(listOf(version)))
            val decoded = AISongJob.decode(raw)
            assertNotNull(decoded)
            assertEquals(job.id, decoded!!.id)
            return decoded.versions.single().ext
        }
        assertEquals("mp3", ext { put("content_type", "audio/mpeg"); put("ext", "mp3") })
        assertEquals("mp3", ext { put("content_type", "audio/mpeg") })
        assertEquals("wav", ext { put("content_type", "audio/wav"); put("ext", "./") })
        assertEquals("m4a", ext { put("content_type", "audio/mp4") })
        assertEquals("bin", ext { put("content_type", "audio/ogg") })
        assertEquals("bin", ext { })
        assertEquals("mp3", ext { put("content_type", "audio/mpeg"); put("ext", "m/p3") })
        // Only ASCII letters and digits are kept.
        assertEquals("mp3", ext { put("content_type", "audio/ogg"); put("ext", "mp3é") })
        assertEquals("bin", ext { put("ext", "ü") })

        val noType = AISongJob.decode(
            AISongFixtures["get_response_ready"]["job"]!!.jsonObject.with("versions", JsonArray(listOf(buildJsonObject { put("n", 1) }))),
        )!!.versions.single()
        assertEquals("application/octet-stream", noType.contentType)
    }

    @Test fun fileNameUsesTheSameExtension() {
        val ready = AISongFixtures.job("get_response_ready")
        val v1 = ready.versions[0].copy(ext = "", contentType = "audio/wav")
        assertTrue(AISongText.fileName(ready, v1, AISongCopy()).endsWith(").wav"))
        val unknown = ready.versions[0].copy(ext = "é", contentType = "text/plain")
        assertTrue(AISongText.fileName(ready, unknown, AISongCopy()).endsWith(").bin"))
    }
}
