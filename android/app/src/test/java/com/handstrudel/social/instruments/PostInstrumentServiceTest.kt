package com.handstrudel.social.instruments

import com.handstrudel.instruments.InstrumentLoadException
import com.handstrudel.social.data.PostgrestException
import com.handstrudel.social.data.SocialException
import com.handstrudel.social.fakeRest
import com.handstrudel.social.model.InstrumentChainLink
import com.handstrudel.social.model.PostInstrumentSummary
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

/**
 * A post's instrument and its remix chain (docs/android-1.0.3-parity.md 1.4 "Backend contract";
 * iOS `FeedService.instrument(for:)`, `instrumentChain(for:)`).
 */
class PostInstrumentServiceTest {
    private val post = UUID.fromString("3F2B8C1E-4A5D-4E6F-9A0B-1C2D3E4F5A6B")
    private val document = InstrumentSamples.generated()

    @Test fun theInstrumentIsReadFromThePostAsTheViewer() = runTest {
        val (rest, seen) = fakeRest(token = "viewer-jwt") { 200 to """[{"instrument_spec":${document.json}}]""" }
        val loaded = PostInstrumentService(rest).instrument(post)
        assertEquals(document, loaded)
        assertEquals("The file is kept as received.", JsonPrimitive("  Orbit  "), loaded.json["name"])
        val request = seen.single()
        assertEquals("GET", request.method)
        assertEquals("/videos", request.path)
        assertEquals("instrument_spec", request.query("select"))
        assertEquals("eq.3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b", request.query("id"))
        assertEquals("1", request.query("limit"))
        assertEquals("Bearer viewer-jwt", request.raw.headers["Authorization"])
    }

    @Test fun aMissingRowOrANullSpecIsNoLongerAvailable() = runTest {
        for (body in listOf("[]", """[{"instrument_spec":null}]""", """[{}]""")) {
            val (rest, _) = fakeRest { 200 to body }
            val error = runCatching { PostInstrumentService(rest).instrument(post) }.exceptionOrNull()
            assertTrue(body, error is SocialException)
            assertEquals("This post's instrument is no longer available.", error?.message)
            assertEquals("This post's instrument is no longer available.", PostInstrumentService.message(error!!))
        }
    }

    @Test fun aRejectedFileShowsTheDocumentsText() = runTest {
        val newer = Json.parseToJsonElement(InstrumentSamples.GENERATED_JSON.replace("\"format_version\":1", "\"format_version\":3"))
        val (rest, _) = fakeRest { 200 to """[{"instrument_spec":$newer}]""" }
        val error = runCatching { PostInstrumentService(rest).instrument(post) }.exceptionOrNull()
        assertTrue(error is InstrumentLoadException)
        assertEquals("This instrument was made with a newer HandStrudel. Update the app to play it.", PostInstrumentService.message(error!!))

        val (bad, _) = fakeRest { 200 to """[{"instrument_spec":"not an instrument"}]""" }
        val malformed = runCatching { PostInstrumentService(bad).instrument(post) }.exceptionOrNull()!!
        assertEquals("This isn't a HandStrudel instrument this app can play.", PostInstrumentService.message(malformed))
    }

    @Test fun failuresShowTheServersTextOrTheConnectionText() = runTest {
        val (rest, _) = fakeRest { 401 to """{"code":"PGRST301","message":"JWT expired"}""" }
        val error = runCatching { PostInstrumentService(rest).instrument(post) }.exceptionOrNull()!!
        assertTrue(error is PostgrestException)
        assertEquals("JWT expired", PostInstrumentService.message(error))
        assertEquals(PostInstrumentService.LOAD_FAILED, PostInstrumentService.message(IOException("host unreachable")))
        assertNull(PostInstrumentService.message(kotlinx.coroutines.CancellationException()))
    }

    @Test fun theRemixChainComesFromTheRpc() = runTest {
        val source = UUID.randomUUID()
        val (rest, seen) = fakeRest {
            200 to """[{"depth":0,"video_id":"$post","username":"cyd","instrument_name":"Orbit remix","instrument_kind":"remix"},
                       {"depth":1,"video_id":"$source","username":null,"instrument_name":"Orbit","instrument_kind":"own"}]"""
        }
        val chain = PostInstrumentService(rest).chain(post)
        assertEquals(
            listOf(
                InstrumentChainLink(0, post, "cyd", "Orbit remix", "remix"),
                InstrumentChainLink(1, source, null, "Orbit", "own"),
            ),
            chain,
        )
        assertEquals(PostInstrumentSummary.Kind.REMIX, chain[0].kind)
        assertEquals(PostInstrumentSummary.Kind.OWN, chain[1].kind)
        val request = seen.single()
        assertEquals("POST", request.method)
        assertEquals("/rpc/instrument_remix_chain", request.path)
        assertEquals("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b", Json.parseToJsonElement(request.body!!).jsonObject["target_video"]?.let { (it as JsonPrimitive).content })
        assertEquals(setOf("target_video"), Json.parseToJsonElement(request.body!!).jsonObject.keys)
    }

    @Test fun aChainLinkWithoutAKindHasNone() = runTest {
        val (rest, _) = fakeRest { 200 to """[{"depth":0,"video_id":"$post"}]""" }
        val link = PostInstrumentService(rest).chain(post).single()
        assertNull(link.kind)
        assertNull(link.username)
        assertNull(link.instrumentName)
        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking { PostInstrumentService(fakeRest { 500 to "{}" }.first).chain(post) }
        }
    }
}
