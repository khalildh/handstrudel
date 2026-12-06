package com.handstrudel.aisong

import com.handstrudel.social.AccountChangedException
import com.handstrudel.social.FunctionResponse
import com.handstrudel.social.SupabaseFunctionsInvoker
import com.handstrudel.social.fakeRest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID

/** The exact request shapes of section 4, against the contract fixtures and through the live service. */
class AISongRequestsTest {
    private val account = UUID.fromString("11111111-aaaa-1111-1111-111111111111")

    private fun parse(body: String?): JsonObject = AISongContract.json.parseToJsonElement(body!!).jsonObject

    @Test fun createRequestsMatchTheFixtures() {
        val own = AISongCreateRequest(
            requestId = UUID.fromString("7f1e2d3c-4b5a-4c6d-8e9f-0a1b2c3d4e60"), build = 12, region = null,
            preset = null, text = "dreamy synth pop", instrumental = true, sourceId = null,
            format = AISongFormat.WAV, bytes = 7_497_644, seconds = 42.5,
        )
        assertEquals(AISongFixtures["create_request_own_style"], AISongRequests.create(own))

        val preset = AISongCreateRequest(
            requestId = UUID.fromString("7F1E2D3C-4B5A-4C6D-8E9F-0A1B2C3D4E5F"), build = 44, region = "US",
            preset = "lofi", text = null, instrumental = true, sourceId = AISongFixtures.DRAFT_ID,
            format = AISongFormat.WAV, bytes = 7_497_644, seconds = 42.5, platform = "ios",
        )
        assertEquals(AISongFixtures["create_request"], AISongRequests.create(preset))
    }

    @Test fun otherBodiesMatchTheFixtures() {
        val id = AISongFixtures.JOB_ID
        assertEquals(AISongFixtures["submit_request"], AISongRequests.job("submit", id))
        assertEquals(AISongFixtures["get_request"], AISongRequests.job("get", id))
        assertEquals(AISongFixtures["delete_request"], AISongRequests.job("delete", id))
        assertEquals(AISongFixtures["list_request"], AISongRequests.list(null, 20))
        assertEquals(AISongFixtures["report_request"], AISongRequests.report(id, 1, "offensive", null))
        assertEquals(AISongFixtures["accept_terms_request"], AISongRequests.acceptTerms(1, platform = "ios"))
        assertEquals("android", (AISongRequests.acceptTerms(1)["p_platform"] as JsonPrimitive).content)
    }

    @Test fun aReportNoteNeverCarriesNul() {
        val id = UUID.randomUUID()
        assertEquals(JsonPrimitive("loud ending"), AISongRequests.report(id, 1, "other", "loud\u0000 ending")["note"])
        assertEquals(kotlinx.serialization.json.JsonNull, AISongRequests.report(id, 1, "other", "\u0000")["note"])
        assertEquals(kotlinx.serialization.json.JsonNull, AISongRequests.report(id, 1, "other", null)["note"])
    }

    @Test fun uploadHeadersAreExactlyTheSignedOnes() {
        val upload = AISongCreateResult.decode(AISongFixtures["create_response"])!!.upload!!
        assertEquals(upload.headers, AISongRequests.uploadHeaders(upload, 7_497_644))
        try {
            AISongRequests.uploadHeaders(upload, 7_497_645)
            fail("a different length must not be sent with this link")
        } catch (_: IOException) {
        }
    }

    private class Invoker(override val accountId: UUID, val seen: MutableList<Pair<String, JsonElement>>, val respond: () -> FunctionResponse) :
        SupabaseFunctionsInvoker {
        override suspend fun invoke(function: String, body: JsonElement): FunctionResponse {
            seen += function to body
            return respond()
        }
    }

    private object NoTransfer : AISongFileTransfer {
        override suspend fun put(url: String, headers: Map<String, String>, file: File, onProgress: (Float) -> Unit): Int = 200
        override suspend fun get(url: String, to: File) = Unit
    }

    @Test fun theRpcsAreCalledWithTheirParams() = runBlocking {
        val statusBody = AISongFixtures["status_signed_in"].toString()
        val (rest, seen) = fakeRest(token = "jwt") { r ->
            when (r.path) {
                "/rpc/ai_song_status" -> 200 to statusBody
                "/rpc/ai_song_accept_terms" -> 200 to AISongFixtures["accept_terms_response"].toString()
                else -> 200 to "null"
            }
        }
        val service = LiveAISongService(rest, { error("no function call") }, NoTransfer, build = 12, region = { "DE" })
        val status = service.status()
        assertTrue(status.available)
        service.acceptTerms(1)
        service.withdrawConsent()
        assertEquals(listOf("/rpc/ai_song_status", "/rpc/ai_song_accept_terms", "/rpc/ai_song_withdraw_consent"), seen.map { it.path })
        assertTrue(seen.all { it.method == "POST" })
        assertEquals(
            parse("""{"p_platform":"android","p_build":12,"p_contract":1,"p_region":"DE"}"""),
            parse(seen[0].body),
        )
        assertEquals(parse("""{"p_version":1,"p_platform":"android"}"""), parse(seen[1].body))
        assertEquals(JsonObject(emptyMap()), parse(seen[2].body))
    }

    @Test fun aStatusThatDoesNotDecodeIsNoAnswer() = runBlocking {
        val (rest, _) = fakeRest { 200 to """{"available":true}""" }
        val service = LiveAISongService(rest, { error("no function call") }, NoTransfer, build = 12, region = { null })
        try {
            service.status()
            fail()
        } catch (e: AISongException) {
            assertNull(e.code)
        }
    }

    @Test fun aRefusedConsentVersionHasItsCode() = runBlocking {
        val (rest, _) = fakeRest { 400 to """{"code":"P0001","message":"CONSENT_VERSION"}""" }
        val service = LiveAISongService(rest, { error("no function call") }, NoTransfer, build = 12, region = { null })
        try {
            service.acceptTerms(1)
            fail()
        } catch (e: AISongException) {
            assertEquals("CONSENT_VERSION", e.code)
        }
    }

    @Test fun functionCallsArePinnedToTheAccount() = runBlocking {
        val seen = mutableListOf<Pair<String, JsonElement>>()
        val pinned = mutableListOf<UUID>()
        var answer = FunctionResponse(200, AISongFixtures["submit_response"].toString())
        val service = LiveAISongService(
            fakeRest { 500 to "" }.first,
            { id -> pinned += id; Invoker(id, seen) { answer } },
            NoTransfer, build = 12, region = { null },
        )
        val job = service.submit(account, AISongFixtures.JOB_ID)
        assertEquals(AISongFixtures.JOB_ID, job.id)
        assertEquals("ai-songs", seen.single().first)
        assertEquals(AISongFixtures["submit_request"], seen.single().second)
        assertEquals(listOf(account), pinned)

        answer = FunctionResponse(409, AISongFixtures["error_response"].toString())
        try {
            service.get(account, AISongFixtures.JOB_ID)
            fail()
        } catch (e: AISongException) {
            assertEquals("ALLOWANCE_USED", e.code)
            assertEquals(409, e.httpStatus)
        }

        answer = FunctionResponse(200, AISongFixtures["list_response"].toString())
        assertEquals(1, service.list(account, null).jobs.size)
        assertEquals(AISongFixtures["list_request"], seen.last().second)

        answer = FunctionResponse(200, AISongFixtures["delete_response"].toString())
        service.delete(account, AISongFixtures.JOB_ID)
        assertEquals(AISongFixtures["delete_request"], seen.last().second)
    }

    @Test fun anAccountChangeIsSignedOut() = runBlocking {
        val service = LiveAISongService(
            fakeRest { 500 to "" }.first,
            { throw AccountChangedException() },
            NoTransfer, build = 12, region = { null },
        )
        try {
            service.get(account, AISongFixtures.JOB_ID)
            fail()
        } catch (e: AISongException) {
            assertEquals("SIGNED_OUT", e.code)
        }
    }
}
