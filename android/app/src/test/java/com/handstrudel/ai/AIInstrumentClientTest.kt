package com.handstrudel.ai

import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentLibrary
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import com.handstrudel.social.fakeRest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** Port of the client cases of iOS `AIInstrumentTests.swift`, with a fake function. */
class AIInstrumentClientTest {
    private fun decodeError(body: String, status: Int): AIInstrumentError =
        try {
            AIInstrumentClient.decode(body, status)
            fail("HTTP $status should fail"); throw AssertionError()
        } catch (e: AIInstrumentError) {
            e
        }

    @Test
    fun testGeneratedInstrumentLoadsThroughTheLoaderWithItsAIMarker() {
        val generated = AIInstrumentClient.decode(AIFixtures.response(), 200)
        assertEquals("Glow Wheel", generated.spec.name)
        assertTrue(generated.spec.isAIGenerated)
        assertEquals(AIFixtures.ID, generated.spec.id)
        assertEquals(InstrumentSpec.Side.LEFT, generated.spec.chords.side)
        assertEquals("ok", generated.status)
        assertEquals(4, generated.quotaRemaining)
        assertNull(generated.suggestion)
        assertFalse(generated.isFallback)
        assertNotNull("the file is kept as sent, including fields this app doesn't know", generated.body["future_field"])
        assertEquals(InstrumentSpec.NoteSource.SCALE_ONE_OCTAVE, generated.spec.rules.noteSource)
        assertFalse(InstrumentLibrary.scaleWheel.isAIGenerated)
        // The document built from the body keeps the AI marker and the unknown field.
        val document = InstrumentDocument.fromJson(generated.body)
        assertTrue(document.isAIGenerated)
        assertNotNull(document.json["future_field"])
    }

    @Test
    fun testBodyIsTheInstrumentAsSentWithSortedKeys() {
        val generated = AIInstrumentClient.decode(AIFixtures.response(), 200)
        assertEquals(generated.body.keys.sorted(), generated.body.keys.toList())
        val surface = generated.body.getValue("surface").jsonObject
        assertEquals(surface.keys.sorted(), surface.keys.toList())
        // Exactly the fields sent: the generator's instrument, not a re-encoding of the spec.
        assertEquals(AIFixtures.instrument().keys, generated.body.keys)
        assertEquals(AIFixtures.instrument(), generated.body)
    }

    @Test
    fun testMusicComesBackOnlyAsASuggestion() {
        val generated = AIInstrumentClient.decode(AIFixtures.response(suggestion = """{"key":"D","scale":"Minor","bpm":70}"""), 200)
        val suggestion = generated.suggestion!!
        assertEquals(MusicKey.D, suggestion.musicKey)
        assertEquals(Scale.MINOR, suggestion.builtInScale)
        assertEquals("D Minor · 70 BPM", suggestion.summary)
        // The instrument itself carries no music settings.
        assertNull(generated.body["key"])
        val empty = AIInstrumentClient.decode(AIFixtures.response(suggestion = """{"key":"H","scale":null,"bpm":null}"""), 200)
        assertNull("unknown values are dropped", empty.suggestion)
        val wrongType = AIInstrumentClient.decode(AIFixtures.response(suggestion = """{"key":"D","bpm":"fast"}"""), 200)
        assertNull("a field of the wrong type drops the suggestion, like JSONDecoder", wrongType.suggestion)
        val notObject = AIInstrumentClient.decode(AIFixtures.response(suggestion = "\"D minor\""), 200)
        assertNull(notObject.suggestion)
        val extra = AIInstrumentClient.decode(AIFixtures.response(suggestion = """{"bpm":90,"mood":"calm"}"""), 200)
        assertEquals(MusicSuggestion(bpm = 90), extra.suggestion)
    }

    @Test
    fun testFallbackIsAPlayableBuiltIn() {
        // The fixture's input is the built-in Scale wheel, unchanged.
        val generated = AIInstrumentClient.decode(AIFixtures.response(instrument = AIFixtures.scaleWheelInput, status = "fallback", remaining = null), 200)
        assertTrue(generated.isFallback)
        assertFalse(generated.spec.isAIGenerated)
        assertTrue(generated.spec.isBuiltIn)
        assertNull(generated.quotaRemaining)
    }

    @Test
    fun testErrorsMapToMessagesNotCrashes() {
        val text = "You've made 5 instruments today. Try again tomorrow."
        val body = """{"error":"$text","code":"x"}"""
        assertEquals(AIInstrumentError.SignInRequired, decodeError(body, 401))
        assertEquals(AIInstrumentError.QuotaExceeded(text), decodeError(body, 429))
        assertEquals(AIInstrumentError.PromptBlocked(text), decodeError(body, 422))
        assertEquals(AIInstrumentError.InvalidPrompt(text), decodeError(body, 400))
        assertEquals(AIInstrumentError.Server(text), decodeError(body, 500))
        assertEquals(AIInstrumentError.Server(text), decodeError(body, 201))
        assertEquals("Sign in to make instruments.", AIInstrumentError.SignInRequired.text)
        assertEquals(text, decodeError(body, 429).message)
    }

    @Test
    fun testServerMessagesForEachCode() {
        fun error(code: String, message: String) = """{"error":"$message","code":"$code"}"""
        assertEquals(AIInstrumentError.InvalidPrompt("Describe the instrument you want."),
            decodeError(error("prompt_missing", "Describe the instrument you want."), 400))
        assertEquals(AIInstrumentError.InvalidPrompt("Keep it under 300 characters."),
            decodeError(error("prompt_too_long", "Keep it under 300 characters."), 400))
        assertEquals(AIInstrumentError.InvalidPrompt("That instrument can't be refined."),
            decodeError(error("current_invalid", "That instrument can't be refined."), 400))
        val blocked = "That prompt can't be used. Try describing the layout or look you want."
        assertEquals(AIInstrumentError.PromptBlocked(blocked), decodeError(error("prompt_blocked", blocked), 422))
        assertEquals(AIInstrumentError.Server("Something went wrong"), decodeError("""{"error":"Something went wrong"}""", 500))
        // No `error` (or not a string, or not JSON): the app's own text.
        val fallback = "Something went wrong. Try again."
        assertEquals(AIInstrumentError.Server(fallback), decodeError("{}", 502))
        assertEquals(AIInstrumentError.QuotaExceeded(fallback), decodeError("""{"error":5}""", 429))
        assertEquals(AIInstrumentError.Server(fallback), decodeError("<html>Bad gateway</html>", 502))
        assertEquals(AIInstrumentError.SignInRequired, decodeError("", 401))
    }

    @Test
    fun testMissingOrRejectedInstrumentTexts() {
        assertEquals(AIInstrumentError.Server("The instrument didn't arrive. Try again."), decodeError("""{"status":"ok"}""", 200))
        assertEquals(AIInstrumentError.Server("The instrument didn't arrive. Try again."), decodeError("""{"instrument":"x"}""", 200))
        assertEquals(AIInstrumentError.Server("The instrument didn't arrive. Try again."), decodeError("not json", 200))
        val newer = """{"instrument":{"format":"handstrudel.instrument","format_version":99,"id":"ai.x","name":"X"},"status":"ok"}"""
        assertEquals(AIInstrumentError.Server("That instrument needs a newer version of HandStrudel."), decodeError(newer, 200))
    }

    @Test
    fun testStatusAndQuotaDefaults() {
        val bare = AIInstrumentClient.decode("""{"instrument":${AIFixtures.instrument()}}""", 200)
        assertEquals("ok", bare.status)
        assertNull(bare.quotaRemaining)
        assertNull(bare.suggestion)
        assertEquals("repaired", AIInstrumentClient.decode(AIFixtures.response(status = "repaired"), 200).status)
        assertEquals(0, AIInstrumentClient.decode(AIFixtures.response(remaining = 0), 200).quotaRemaining)
        val stringQuota = """{"instrument":${AIFixtures.instrument()},"quota":{"remaining":"3"}}"""
        assertNull(AIInstrumentClient.decode(stringQuota, 200).quotaRemaining)
        val wholeDouble = """{"instrument":${AIFixtures.instrument()},"quota":{"remaining":3.0}}"""
        assertEquals(3, AIInstrumentClient.decode(wholeDouble, 200).quotaRemaining)
    }

    @Test
    fun testRequestCarriesThePromptAndForRefinesTheCurrentFile() = runBlocking {
        val sent = mutableListOf<Pair<JsonObject, String>>()
        val client = AIInstrumentClient(token = { "token-1" }) { body, token ->
            sent += Json.parseToJsonElement(body.toString(Charsets.UTF_8)).jsonObject to token
            200 to AIFixtures.response()
        }
        val first = client.generate(AIInstrumentRequest(prompt = "glow wheel")).getOrThrow()
        client.generate(AIInstrumentRequest(prompt = "bigger zones", current = first.body, originalPrompt = "glow wheel")).getOrThrow()

        assertEquals(2, sent.size)
        assertEquals("token-1", sent[0].second)
        val create = sent[0].first
        assertEquals(setOf("prompt"), create.keys)
        assertEquals("glow wheel", create.getValue("prompt").jsonPrimitive.content)
        val refine = sent[1].first
        assertEquals(setOf("prompt", "current", "original_prompt"), refine.keys)
        assertEquals("bigger zones", refine.getValue("prompt").jsonPrimitive.content)
        assertEquals("glow wheel", refine.getValue("original_prompt").jsonPrimitive.content)
        assertEquals(AIFixtures.ID, refine.getValue("current").jsonObject.getValue("id").jsonPrimitive.content)
        assertEquals("the instrument exactly as the server returned it", first.body, refine.getValue("current"))
    }

    @Test
    fun testSignedOutAndOfflineAreFriendlyErrors() = runBlocking {
        var calls = 0
        val signedOut = AIInstrumentClient(token = { null }) { _, _ -> calls += 1; 200 to AIFixtures.response() }
        assertEquals(AIInstrumentError.SignInRequired, signedOut.generate(AIInstrumentRequest("x")).exceptionOrNull())
        assertEquals("nothing is sent", 0, calls)

        val failingToken = AIInstrumentClient(token = { throw IllegalStateException("no session") }) { _, _ -> calls += 1; 200 to "" }
        assertEquals(AIInstrumentError.SignInRequired, failingToken.generate(AIInstrumentRequest("x")).exceptionOrNull())
        assertEquals(0, calls)

        val offline = AIInstrumentClient(token = { "t" }) { _, _ -> throw IOException("offline") }
        assertEquals(AIInstrumentError.Unreachable, offline.generate(AIInstrumentRequest("x")).exceptionOrNull())
        assertEquals("Couldn't reach HandStrudel. Check your connection and try again.", AIInstrumentError.Unreachable.text)

        val quota = AIInstrumentClient(token = { "t" }) { _, _ -> 429 to """{"error":"You've made 5 instruments today. Try again tomorrow."}""" }
        assertEquals(
            AIInstrumentError.QuotaExceeded("You've made 5 instruments today. Try again tomorrow."),
            quota.generate(AIInstrumentRequest("x")).exceptionOrNull(),
        )
    }

    @Test
    fun testSupabaseBackendPostsToTheFunctionWithTheUsersToken() = runBlocking {
        val (rest, seen) = fakeRest(token = "session-token") { 200 to AIFixtures.response() }
        val client = AIInstrumentClient(token = { "user-token" }, backend = SupabaseAIInstrumentBackend { rest })
        val generated = client.generate(AIInstrumentRequest(prompt = "glow wheel")).getOrThrow()
        assertEquals("Glow Wheel", generated.spec.name)
        val request = seen.single()
        assertEquals("POST", request.method)
        assertEquals("/functions/v1/generate-instrument", request.path)
        assertEquals("anon-key", request.raw.headers["apikey"])
        assertEquals("Bearer user-token", request.raw.headers["Authorization"])
        assertEquals("application/json", request.raw.headers["Content-Type"])
        assertEquals("""{"prompt":"glow wheel"}""", request.body)

        // Social not configured: no REST helper, so no call; the token check comes first anyway.
        val unconfigured = AIInstrumentClient(token = { "t" }, backend = SupabaseAIInstrumentBackend { null })
        assertEquals(AIInstrumentError.Unreachable, unconfigured.generate(AIInstrumentRequest("x")).exceptionOrNull())
        val live = AIInstrumentClient.live()
        assertEquals("no SocialServices in a unit test: signed out", AIInstrumentError.SignInRequired,
            live.generate(AIInstrumentRequest("x")).exceptionOrNull())
    }

    @Test
    fun testRequestBodyEncoding() {
        assertEquals("""{"prompt":"a \"b\""}""", AIInstrumentRequest("a \"b\"").body().toString())
        val current = JsonObject(mapOf("id" to JsonPrimitive("ai.1")))
        assertEquals(
            """{"prompt":"p","current":{"id":"ai.1"},"original_prompt":"o"}""",
            AIInstrumentRequest("p", current, "o").body().toString(),
        )
    }

    @Test
    fun testInstrumentSpecRoundTripsTheAIMarker() {
        val spec = InstrumentSpec.load(AIFixtures.instrument().toString().toByteArray()).spec!!
        assertEquals(JsonPrimitive(true), spec.toJson()["ai_generated"])
        assertNull("absent unless set", InstrumentLibrary.splitWheel.toJson()["ai_generated"])
    }
}
