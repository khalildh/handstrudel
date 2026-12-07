package com.handstrudel.aisong

import com.handstrudel.aisong.AISongEmbed.Navigation.ALLOW
import com.handstrudel.aisong.AISongEmbed.Navigation.BLOCK
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Embed versions (docs/ai-songs.md 4.5, 15.10, 15.11): decoding `playback` and the Suno fields,
 * the trusted links, and the player's navigation policy.
 *
 * Parity: iOS has no embed decoder yet. When it gets one, iOS `AISongTests` must mirror
 * [playbackDecodesLeniently] and [onlyTheExactEmbedLinkIsTrusted] against the same
 * `contract-v1.json` fixture `get_response_ready_embed` (as [AISongParityTest] mirrors
 * `testEdgeCaseFallbacksMatchAndroid`); until then the server must not hand out embed versions
 * in production (docs 15.10, 15.11 "Rollout").
 */
class AISongEmbedTest {
    private val clip = "c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b"
    private val embed = "https://suno.com/embed/$clip"

    private fun json(text: String): JsonElement = AISongContract.json.parseToJsonElement(text)

    private fun versions(vararg items: String): List<AISongVersion> {
        val raw = AISongFixtures["get_response_ready_embed"]["job"]!!.jsonObject
        val job = JsonObject(raw + ("versions" to JsonArray(items.map { json(it) })))
        return AISongJob.decode(job)!!.versions
    }

    private fun one(text: String): AISongVersion = versions(text).single()

    @Test fun theEmbedFixtureDecodes() {
        val job = AISongFixtures.job("get_response_ready_embed")
        assertEquals(AISongJobStatus.READY, job.status)
        val (v1, v2) = job.versions
        assertEquals(1, v1.n)
        assertEquals(AISongPlaybackKind.EMBED, v1.playback)
        assertTrue(v1.isEmbed)
        assertTrue(v1.playsInEmbed)
        assertFalse(v1.isUnavailable)
        assertEquals(embed, v1.embedUrl)
        assertEquals(clip, v1.clipId)
        assertEquals("HandStrudel AI song", v1.title)
        assertEquals("lo-fi, warm keys", v1.style)
        assertEquals("https://suno.com/song/$clip", v1.songUrl)
        assertEquals("https://cdn2.suno.ai/image_$clip.jpeg", v1.coverImageUrl)
        assertEquals(55.16, v1.seconds!!, 0.0)
        assertNull(v1.url)
        assertNull(v1.bytes)
        assertEquals("application/octet-stream", v1.contentType)

        // Reported: no player, no link, no controls; not "unavailable" (it has its own text).
        assertTrue(v2.reported)
        assertTrue(v2.isEmbed)
        assertNull(v2.embedUrl)
        assertNull(v2.songUrl)
        assertFalse(v2.playsInEmbed)
        assertFalse(v2.isUnavailable)

        // The library row's artwork skips the reported version.
        assertEquals(v1.coverImageUrl, job.coverImageUrl)
        assertNull(job.copy(versions = listOf(v2)).coverImageUrl)
    }

    @Test fun audioFixturesStayAudio() {
        for (name in listOf("get_response_ready", "get_response_ready_one_reported")) {
            val job = AISongFixtures.job(name)
            assertTrue(job.versions.all { it.playback == AISongPlaybackKind.AUDIO && !it.isEmbed && !it.isUnavailable })
            assertNull(job.coverImageUrl)
        }
        val ready = AISongFixtures.job("get_response_ready").versions[0]
        assertTrue(ready.url!!.startsWith("https://"))
        assertNull(ready.embedUrl)
        assertNull(ready.title)
        assertNull(AISongPage.decode(AISongFixtures["list_response"])!!.jobs.single().coverImageUrl)
    }

    /** Item by item, as in [AISongParityTest.lenientPartsDecodeItemByItem]: one bad field never drops the version. */
    @Test fun playbackDecodesLeniently() {
        // No `playback` (a 1.0.2 server), or null: audio.
        assertEquals(AISongPlaybackKind.AUDIO, one("""{"n":1,"content_type":"audio/mpeg","url":"https://example.com/v1.mp3"}""").playback)
        assertEquals(AISongPlaybackKind.AUDIO, one("""{"n":1,"playback":null}""").playback)
        assertEquals(AISongPlaybackKind.AUDIO, one("""{"n":1,"playback":{"kind":"audio","embed_url":null}}""").playback)

        // An unknown kind, a missing kind, or a playback that is not an object: unavailable.
        for (playback in listOf("""{"kind":"stream"}""", """{}""", """{"kind":7}""", "\"embed\"", "[]", """{"kind":null}""")) {
            val v = one("""{"n":1,"playback":$playback}""")
            assertEquals(playback, AISongPlaybackKind.UNKNOWN, v.playback)
            assertTrue(playback, v.isUnavailable)
            assertFalse(playback, v.playsInEmbed)
        }

        // An embed with a missing, null or untrusted link: kept, but unavailable.
        for (link in listOf("", ""","embed_url":null""", ""","embed_url":"https://evil.example/embed/$clip"""", ""","embed_url":5""")) {
            val v = one("""{"n":1,"playback":{"kind":"embed"$link}}""")
            assertEquals(AISongPlaybackKind.EMBED, v.playback)
            assertNull(v.embedUrl)
            assertTrue(v.isUnavailable)
        }

        // An embed never uses a file link, even if one is sent.
        val stray = one("""{"n":1,"url":"https://example.com/v1.mp3","url_expires_at":"2026-12-10T18:21:41.000Z","playback":{"kind":"embed","embed_url":"$embed"}}""")
        assertNull(stray.url)
        assertNull(stray.urlExpiresAt)
        assertTrue(stray.playsInEmbed)

        // Suno's fields: wrong types, blanks and untrusted links read as null, each on its own.
        val odd = one("""{"n":1,"playback":{"kind":"embed","embed_url":"$embed"},"clip_id":" ","title":"  ","style":3,"song_url":"https://suno.com/song/not-a-clip","cover_image_url":"http://cdn2.suno.ai/a.jpeg"}""")
        assertTrue(odd.playsInEmbed)
        assertNull(odd.clipId)
        assertNull(odd.title)
        assertNull(odd.style)
        assertNull(odd.songUrl)
        assertNull(odd.coverImageUrl)
        val trimmed = one("""{"n":1,"playback":{"kind":"embed","embed_url":"$embed"},"title":"  Night drive ","style":" lo-fi "}""")
        assertEquals("Night drive", trimmed.title)
        assertEquals("lo-fi", trimmed.style)

        // Versions stay ordered by n, and one without n is dropped, whatever their kinds.
        val mixed = versions(
            """{"n":2,"playback":{"kind":"embed","embed_url":"$embed"}}""",
            """{"playback":{"kind":"embed","embed_url":"$embed"}}""",
            """{"n":1,"playback":{"kind":"later"}}""",
            "null",
        )
        assertEquals(listOf(1, 2), mixed.map { it.n })
        assertEquals(listOf(AISongPlaybackKind.UNKNOWN, AISongPlaybackKind.EMBED), mixed.map { it.playback })
    }

    @Test fun onlyTheExactEmbedLinkIsTrusted() {
        assertTrue(AISongEmbed.isEmbedUrl(embed))
        assertEquals(clip, AISongEmbed.clipId(embed))
        assertEquals(clip, AISongEmbed.clipId(embed.uppercase().replace("HTTPS://SUNO.COM/EMBED/", "https://suno.com/embed/")))
        assertTrue(AISongEmbed.isEmbedUrl("https://suno.com/embed/00000000-0000-4000-8000-00000000000a"))
        val refused = listOf(
            null, "", "http://suno.com/embed/$clip", "https://www.suno.com/embed/$clip", "https://suno.com.evil.example/embed/$clip",
            "https://evil.example/https://suno.com/embed/$clip", "https://suno.com/song/$clip", "https://suno.com/embed/$clip/",
            "https://suno.com/embed/$clip?autoplay=1", "https://suno.com/embed/$clip#t=1", "https://suno.com:443/embed/$clip",
            "https://user@suno.com/embed/$clip", "https://suno.com/embed/not-a-clip", "https://suno.com/embed/$clip ",
            " https://suno.com/embed/$clip", "HTTPS://suno.com/embed/$clip", "https://SUNO.com/embed/$clip",
            "https://suno.com/embed/../embed/$clip", "javascript:https://suno.com/embed/$clip", "https://suno.com/embed/${clip}0",
        )
        for (url in refused) assertFalse("$url", AISongEmbed.isEmbedUrl(url))
    }

    @Test fun songAndCoverLinks() {
        assertTrue(AISongEmbed.isSongUrl("https://suno.com/song/$clip"))
        for (url in listOf(null, "http://suno.com/song/$clip", "https://suno.com/song/$clip?x=1", "https://evil.example/song/$clip", "https://suno.com/embed/$clip")) {
            assertFalse("$url", AISongEmbed.isSongUrl(url))
        }
        for (url in listOf("https://cdn2.suno.ai/image_$clip.jpeg", "https://suno.ai/a.png", "https://cdn1.suno.com/a/b.webp")) {
            assertTrue(url, AISongEmbed.isCoverUrl(url))
        }
        val refused = listOf(
            null, "", "http://cdn2.suno.ai/a.jpeg", "https://cdn2.suno.ai/a.jpeg?sig=1", "https://cdn2.suno.ai/a.jpeg#x",
            "https://evilsuno.ai/a.jpeg", "https://suno.ai.evil.example/a.jpeg", "https://u@cdn2.suno.ai/a.jpeg",
            "https://cdn2.suno.ai:8443/a.jpeg", "https://cdn2.suno.ai", "https://cdn2.suno.ai/", "data:image/png;base64,AAAA", "not a url",
        )
        for (url in refused) assertFalse("$url", AISongEmbed.isCoverUrl(url))
    }

    @Test fun navigationStaysOnTheEmbed() {
        fun main(url: String?) = AISongEmbed.navigation(embed, url, isMainFrame = true)
        fun frame(url: String?) = AISongEmbed.navigation(embed, url, isMainFrame = false)

        // The main frame: only this clip's embed (a reload, or with a fragment).
        assertEquals(ALLOW, main(embed))
        assertEquals(ALLOW, main("$embed#play"))
        assertEquals(ALLOW, main(embed.replace(clip, clip.uppercase())))
        for (url in listOf(
            null, "https://suno.com/song/$clip", "https://suno.com/", "https://suno.com/embed/00000000-0000-4000-8000-00000000000a",
            "https://suno.com/embed/$clip?ref=logo", "http://suno.com/embed/$clip", "https://evil.example/",
            "intent://suno.com#Intent;scheme=https;end", "market://details?id=com.suno.android", "javascript:alert(1)",
            "about:blank", "file:///etc/hosts", "data:text/html,hi", "mailto:a@b.c",
        )) assertEquals("$url", BLOCK, main(url))

        // Frames inside the embed: https only.
        assertEquals(ALLOW, frame("https://www.youtube-nocookie.com/embed/x"))
        assertEquals(ALLOW, frame("https://suno.com/embed/$clip"))
        for (url in listOf(null, "http://example.com/", "intent://x#Intent;end", "javascript:void(0)", "file:///sdcard/x", "data:text/html,x", "about:blank", "https:///nohost", "not a url")) {
            assertEquals("$url", BLOCK, frame(url))
        }

        // A player that was handed an untrusted link blocks everything.
        assertEquals(BLOCK, AISongEmbed.navigation("https://evil.example/embed/$clip", "https://evil.example/embed/$clip", true))
    }

    @Test fun embedCopy() {
        val job = AISongFixtures.job("get_response_ready_embed")
        val song = job.versions[0].songUrl!!
        assertEquals("AI-generated song made with HandStrudel and Suno. $song", AISongText.embedShareText(job, AISongCopy(), song))
        assertEquals("Test song from HandStrudel. $song", AISongText.embedShareText(job.copy(provider = "fake"), AISongCopy(), song))
        assertEquals("Suno player for version 2", AISongText.embedDescription(2))
        assertEquals("Plays from Suno", AISongText.PLAYS_FROM_SUNO)
        assertTrue(AISongEmbed.PAUSE_SCRIPT.contains("pause()"))
    }

    /** A 4xx on the embed page means the clip is not there: no Try again. 408, 429 and 5xx can be retried. */
    @Test fun httpErrorsOnTheEmbedPage() {
        for (ok in listOf(200, 204, 301, 304, 399)) assertNull(AISongEmbed.httpFailure(ok))
        for (gone in listOf(400, 401, 403, 404, 410, 451, 499)) assertEquals(AISongEmbed.HttpFailure.GONE, AISongEmbed.httpFailure(gone))
        for (retry in listOf(408, 429, 500, 502, 503, 504, 599)) assertEquals(AISongEmbed.HttpFailure.RETRY, AISongEmbed.httpFailure(retry))
    }
}
