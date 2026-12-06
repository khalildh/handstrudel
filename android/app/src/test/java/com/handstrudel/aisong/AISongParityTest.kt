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

    /**
     * 4.2: one incomplete link, copy key, preset, version or job is dropped (or falls back) on
     * its own. The same JSON and expectations as iOS `AISongTests.testLenientPartsMatchAndroid`.
     */
    @Test fun lenientPartsDecodeItemByItem() {
        fun json(text: String): JsonElement = AISongContract.json.parseToJsonElement(text)
        fun signedIn(key: String, value: String): AISongStatus =
            AISongStatus.decode(AISongFixtures["status_signed_in"].with(key, json(value)))!!

        // Links: only the incomplete ones are dropped.
        val links = consentStatus {
            it.with("links", json("""[{"label":"Terms","url":"https://handstrudel.com/terms"},{"label":"No url"},{"url":"https://handstrudel.com/privacy"},{"label":7,"url":"https://handstrudel.com/x"},null,"text"]"""))
        }
        assertTrue(links.available)
        assertEquals(listOf(AISongConsentLink("Terms", "https://handstrudel.com/terms")), links.consent!!.links)

        // Copy: a null, number or blank value falls back for that key only.
        val copy = signedIn("copy", """{"label":null,"share_text":"Server share text","file_suffix":5,"button_note":"  ","send_note":"Server send note"}""")
        assertTrue(copy.available)
        assertEquals("AI-generated · Made with Suno", copy.copy.label)
        assertEquals("Server share text", copy.copy.shareText)
        assertEquals("Made with Suno", copy.copy.fileSuffix)
        assertEquals("AI-generated with Suno", copy.copy.buttonNote)
        assertEquals("Server send note", copy.copy.sendNote)

        // Style: text bounds default to 3 and 120; an incomplete preset is dropped; presets are required.
        val style = signedIn("style", """{"presets":[{"id":"lofi","label":"Lo-fi"},{"id":"pop"},{"label":"No id"},"rock"]}""")
        assertTrue(style.available)
        assertEquals(3, style.style!!.textMin)
        assertEquals(120, style.style!!.textMax)
        assertEquals(listOf(AISongPreset("lofi", "Lo-fi")), style.style!!.presets)
        val noPresets = signedIn("style", """{"text_min":3,"text_max":120}""")
        assertNull(noPresets.style)
        assertFalse(noPresets.available)

        // Active job: created_at may be missing.
        val active = signedIn("active_job", """{"id":"0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11","source_id":null}""")
        assertEquals(java.util.UUID.fromString("0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11"), active.activeJob!!.id)
        assertNull(active.activeJob!!.sourceId)
        assertNull(active.activeJob!!.createdAt)

        // Versions: one without a whole `n` is dropped; the rest are kept, ordered by n.
        val got = AISongJob.decode(
            json("""{"job":{"id":"0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11","status":"ready","provider":"suno","versions":[{"n":2,"content_type":"audio/mpeg","ext":"mp3"},{"content_type":"audio/mpeg","ext":"mp3"},{"n":"three"},null,{"n":1,"content_type":"audio/wav"}]}}""")
                .jsonObject["job"]!!.jsonObject,
        )!!
        assertEquals(AISongJobStatus.READY, got.status)
        assertNull(got.createdAt)
        assertEquals("Your own", got.style.label)
        assertEquals(listOf(1, 2), got.versions.map { it.n })
        assertEquals(listOf("wav", "mp3"), got.versions.map { it.ext })

        // Jobs: one that doesn't decode is dropped; only `id` is required.
        val page = AISongPage.decode(
            json("""{"jobs":[{"id":"0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11","status":"ready","created_at":"2026-12-10T18:04:00.000Z","style":{"preset":"lofi","label":"Lo-fi","text":null}},{"status":"ready"},{"id":"not-a-uuid"},"text",null,{"id":"5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10"}],"next":null}""").jsonObject,
        )!!
        assertEquals(
            listOf("0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10"),
            page.jobs.map { it.id.toString() },
        )
        assertNull(page.next)
        assertEquals(java.time.Instant.parse("2026-12-10T18:04:00.000Z"), page.jobs[0].createdAt)
        assertEquals("Lo-fi", page.jobs[0].style.label)
        val bare = page.jobs[1]
        assertEquals(AISongJobStatus.FAILED, bare.status)
        assertNull(bare.createdAt)
        assertEquals("Your own", bare.style.label)
        assertEquals("suno", bare.provider)
        assertTrue(bare.instrumental)
        assertTrue(bare.versions.isEmpty())
        assertNull(AISongPage.decode(json("""{"jobs":"none"}""").jsonObject))

        // Upload: expires_at may be missing and method defaults to PUT; without url there is no upload.
        val upload = AISongCreateResult.decode(
            json("""{"job":{"id":"0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11","status":"awaiting_upload"},"upload":{"url":"https://handstrudel.com/upload","headers":{"Content-Type":"audio/wav"}}}""").jsonObject,
        )!!
        assertEquals(AISongJobStatus.AWAITING_UPLOAD, upload.job.status)
        assertEquals("PUT", upload.upload!!.method)
        assertEquals("https://handstrudel.com/upload", upload.upload!!.url)
        assertEquals(mapOf("Content-Type" to "audio/wav"), upload.upload!!.headers)
        assertNull(upload.upload!!.expiresAt)
        val noUrl = AISongCreateResult.decode(
            json("""{"job":{"id":"0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11","status":"awaiting_upload"},"upload":{"method":"PUT"}}""").jsonObject,
        )!!
        assertNull(noUrl.upload)
        // A header that is not a string, or is blank, is left out; the string headers are kept.
        val mixed = AISongCreateResult.decode(
            json("""{"job":{"id":"0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11","status":"awaiting_upload"},"upload":{"url":"https://handstrudel.com/upload","headers":{"Content-Type":"audio/wav","Content-Length":5,"X-Flag":true,"X-Null":null,"X-Blank":"  ","X-Object":{"a":"b"},"If-None-Match":"*"}}}""").jsonObject,
        )!!
        assertEquals(mapOf("Content-Type" to "audio/wav", "If-None-Match" to "*"), mixed.upload!!.headers)
    }

    @Test fun fileNameUsesTheSameExtension() {
        val ready = AISongFixtures.job("get_response_ready")
        val v1 = ready.versions[0].copy(ext = "", contentType = "audio/wav")
        assertTrue(AISongText.fileName(ready, v1, AISongCopy()).endsWith(").wav"))
        val unknown = ready.versions[0].copy(ext = "é", contentType = "text/plain")
        assertTrue(AISongText.fileName(ready, unknown, AISongCopy()).endsWith(").bin"))
    }
}
