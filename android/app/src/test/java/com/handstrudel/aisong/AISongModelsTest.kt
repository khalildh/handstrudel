package com.handstrudel.aisong

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

/** Decoding every answer of the contract fixtures (docs/ai-songs.md 4.2 to 4.10). */
class AISongModelsTest {
    private fun JsonObject.with(key: String, value: kotlinx.serialization.json.JsonElement?): JsonObject =
        JsonObject(if (value == null) this - key else this + (key to value))

    @Test fun theFixturesAreVersionOne() {
        assertEquals(JsonPrimitive(1), AISongFixtures.all["contract"])
    }

    @Test fun signedOutAnswers() {
        val off = AISongFixtures.status("status_signed_out_unavailable")
        assertFalse(off.available)
        assertFalse(off.signedIn)
        assertFalse(off.library)
        assertNull(off.source)
        assertEquals(AISongCopy(), off.copy)

        val on = AISongFixtures.status("status_signed_out_available")
        assertTrue(on.available)
        assertFalse(on.signedIn)
        assertFalse(on.dailyCapacityFull)
        assertEquals(Instant.parse("2026-12-11T00:00:00Z"), on.dailyResetsAt)
        assertEquals(AISongSourceSpec(AISongFormat.WAV, "audio/wav", 6.0, 60.0, 12_582_912), on.source)
        assertTrue("defaults while signed out", on.requiresPlus)
        assertEquals(AISongStatus.DEFAULT_POLL_SECONDS, on.pollSeconds)
    }

    @Test fun signedInAnswer() {
        val s = AISongFixtures.status("status_signed_in")
        assertTrue(s.available)
        assertTrue(s.signedIn)
        assertTrue(s.library)
        assertFalse(s.requiresPlus)
        assertEquals(AISongAllowance(3, 1, 2, Instant.parse("2027-01-01T00:00:00Z")), s.allowance)
        val consent = s.consent!!
        assertEquals(1, consent.version)
        assertTrue(consent.accepted)
        assertEquals(Instant.parse("2026-12-10T18:03:11Z"), consent.acceptedAt)
        assertEquals("Before you make an AI song", consent.title)
        assertEquals(2, consent.body.size)
        assertEquals(AISongConsent.DEFAULT_AGREE, consent.agree)
        assertEquals(listOf("Suno Terms of Service", "HandStrudel Privacy Policy"), consent.links.map { it.label })
        assertTrue(consent.links.all { it.isOpenable })
        assertEquals(AISongStyleSpec(3, 120, listOf(AISongPreset("lofi", "Lo-fi"), AISongPreset("pop", "Pop"))), s.style)
        assertNull(s.activeJob)
        assertFalse(s.vocals)
        assertTrue(s.save)
        assertTrue(s.share)
        assertEquals(5, s.pollSeconds)
        assertEquals(AISongCopy(), s.copy)
    }

    @Test fun firstUseMakingAndOffWithLibrary() {
        val first = AISongFixtures.status("status_signed_in_first_use")
        assertTrue(first.available)
        assertFalse(first.consent!!.accepted)
        assertNull(first.consent!!.acceptedAt)
        assertFalse(first.library)

        val making = AISongFixtures.status("status_signed_in_making")
        assertEquals(AISongActiveJob(AISongFixtures.JOB_ID, AISongFixtures.DRAFT_ID, Instant.parse("2026-12-10T18:04:00Z")), making.activeJob)

        val off = AISongFixtures.status("status_signed_in_off_with_library")
        assertFalse(off.available)
        assertTrue(off.library)
    }

    @Test fun aMissingRequiredKeyIsNoAnswer() {
        val base = AISongFixtures["status_signed_in"]
        for (key in listOf("contract", "available", "signed_in", "library")) {
            assertNull(key, AISongStatus.decode(base.with(key, null)))
        }
        assertNull(AISongStatus.decode("not json"))
        assertNull(AISongStatus.decode("[]"))
        assertNotNull(AISongStatus.decode(base.toString()))
    }

    @Test fun availableButIncompleteReadsAsNotAvailable() {
        val base = AISongFixtures["status_signed_in"]
        for (key in listOf("source", "consent", "allowance", "style", "daily_capacity")) {
            val s = AISongStatus.decode(base.with(key, null))!!
            assertFalse(key, s.available)
            assertTrue("library still counts", s.library)
        }
        assertFalse(AISongStatus.decode(base.with("daily_capacity", JsonPrimitive("half")))!!.available)
        val badFormat = JsonObject(base["source"]!!.jsonObject + ("format" to JsonPrimitive("flac")))
        assertFalse(AISongStatus.decode(base.with("source", badFormat))!!.available)
        assertFalse("another contract version", AISongStatus.decode(base.with("contract", JsonPrimitive(2)))!!.available)
        // Signed out needs only the source.
        val out = AISongFixtures["status_signed_out_available"]
        assertTrue(AISongStatus.decode(out.with("copy", null))!!.available)
        assertFalse(AISongStatus.decode(out.with("source", null))!!.available)
    }

    @Test fun capacityFullAndUnknownKeys() {
        val base = AISongFixtures["status_signed_in"]
        val full = AISongStatus.decode(base.with("daily_capacity", JsonPrimitive("full")).with("extra", JsonPrimitive(1)))!!
        assertTrue(full.available)
        assertTrue(full.dailyCapacityFull)
    }

    @Test fun copyFallsBackKeyByKey() {
        val copy = AISongCopy.from(JsonObject(mapOf("label" to JsonPrimitive("Custom label"), "share_text" to JsonPrimitive(" "))))
        assertEquals("Custom label", copy.label)
        assertEquals(AISongCopy.SHARE_TEXT, copy.shareText)
        assertEquals(AISongCopy.FILE_SUFFIX, copy.fileSuffix)
        assertEquals(AISongCopy(), AISongCopy.from(null))
        assertTrue(AISongCopy().plusNote(3).startsWith("Make up to 3 AI songs a month"))
        assertEquals(AISongCopy(), AISongFixtures.status("status_signed_in").copy)
    }

    @Test fun jobs() {
        val created = AISongCreateResult.decode(AISongFixtures["create_response"])!!
        assertEquals(AISongFixtures.JOB_ID, created.job.id)
        assertEquals(AISongJobStatus.AWAITING_UPLOAD, created.job.status)
        assertEquals("Lo-fi", created.job.style.label)
        assertEquals("lofi", created.job.style.preset)
        assertFalse(created.job.isFake)
        val upload = created.upload!!
        assertEquals("PUT", upload.method)
        assertEquals(mapOf("Content-Type" to "audio/wav", "Content-Length" to "7497644", "If-None-Match" to "*"), upload.headers)
        assertEquals(Instant.parse("2026-12-10T18:14:00Z"), upload.expiresAt)

        val replay = AISongCreateResult.decode(AISongFixtures["create_response_replay_after_upload"])!!
        assertNull(replay.upload)
        assertEquals(AISongJobStatus.QUEUED, replay.job.status)

        assertEquals(AISongJobStatus.GENERATING, AISongFixtures.job("get_response_generating").status)

        val ready = AISongFixtures.job("get_response_ready")
        assertEquals(AISongJobStatus.READY, ready.status)
        assertEquals(listOf(1, 2), ready.versions.map { it.n })
        assertEquals(131.2, ready.versions[0].seconds!!, 0.0)
        assertNull(ready.versions[1].seconds)
        assertNotNull(ready.versions[0].url)

        val reported = AISongFixtures.job("get_response_ready_one_reported")
        assertTrue(reported.versions[1].reported)
        assertNull(reported.versions[1].url)

        val failed = AISongFixtures.job("get_response_failed")
        assertEquals(AISongJobStatus.FAILED, failed.status)
        assertEquals("rejected", failed.failure)
        assertNull(failed.style.preset)
        assertEquals("dreamy synth pop", failed.style.text)
    }

    @Test fun pagesAndUnknownStatus() {
        val page = AISongPage.decode(AISongFixtures["list_response"])!!
        assertEquals(1, page.jobs.size)
        assertEquals("2026-12-10T18:04:00.000Z|0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", page.next)
        assertTrue(page.jobs[0].versions.all { it.url == null })
        val empty = AISongPage.decode(AISongFixtures["list_response_empty"])!!
        assertTrue(empty.jobs.isEmpty())
        assertNull(empty.next)

        assertEquals(AISongJobStatus.FAILED, AISongJobStatus.of("exploded"))
        assertEquals(AISongJobStatus.FAILED, AISongJobStatus.of(null))
        assertTrue(AISongJobStatus.QUEUED.isActive)
        assertTrue(AISongJobStatus.GENERATING.isActive)
        assertFalse(AISongJobStatus.AWAITING_UPLOAD.isActive)
        assertFalse(AISongJobStatus.READY.isActive)
    }

    @Test fun errorEnvelope() {
        val e = aiSongError(409, AISongFixtures["error_response"].toString())
        assertEquals("ALLOWANCE_USED", e.code)
        assertEquals("You've made your AI songs for this month.", e.serverMessage)
        assertEquals(409, e.httpStatus)
        assertFalse(e.isTransient)
        val proxy = aiSongError(502, "<html>Bad gateway</html>")
        assertNull(proxy.code)
        assertTrue(proxy.isTransient)
        assertTrue(AISongException(null).isTransient)
        assertFalse(AISongException(null, httpStatus = 400).isTransient)
    }

    @Test fun theLinkIsExact() {
        assertTrue(AISongLink.isLink("handstrudel://ai-songs"))
        assertEquals(AISongLink.URL, AISongFixtures["push_ready"]["link"]!!.let { (it as JsonPrimitive).content })
        for (other in listOf("handstrudel://ai-songs/", "handstrudel://AI-songs", "https://handstrudel.com/ai-songs", "handstrudel://ai-songs?x=1", "", null)) {
            assertFalse(other.toString(), AISongLink.isLink(other))
        }
    }

    @Test fun consentLinksOpenOnlyHttps() {
        assertTrue(AISongConsentLink("a", "HTTPS://example.com").isOpenable)
        assertFalse(AISongConsentLink("a", "http://example.com").isOpenable)
        assertFalse(AISongConsentLink("a", "javascript:alert(1)").isOpenable)
    }

    @Test fun idsAreSentLowercase() {
        assertEquals("0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11", UUID.fromString("0B6F0C1E-6A55-4D0E-9A53-0E3F0A3F2C11").wire())
    }
}
