package com.handstrudel.social

import com.handstrudel.social.data.PostgrestException
import com.handstrudel.social.sound.SoundService
import com.handstrudel.social.sound.SoundTakeOrder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.UUID

/** The sound-page requests, as PostgREST sees them (iOS `FeedService.soundSummary` / `soundTakeCounts` / `soundTakes`). */
class SoundServiceTest {
    private val post = UUID.fromString("67000000-0000-0000-0000-0000000000AB")
    private val sound = UUID.fromString("67000000-0000-0000-0000-000000000001")

    @Test fun summaryCallsTheRpcWithTheLowercasePostId() = runBlocking {
        val (rest, seen) = fakeRest {
            200 to """[{"sound_id":"$sound","take_count":142,"original_video_id":"$sound"}]"""
        }
        val summary = SoundService(rest).summary(post)!!
        assertEquals("POST", seen.single().method)
        assertEquals("/rpc/sound_summary", seen.single().path)
        assertEquals("""{"target_video":"67000000-0000-0000-0000-0000000000ab"}""", seen.single().body)
        assertEquals(sound, summary.soundId)
        assertEquals(142, summary.takeCount)
        assertEquals(sound, summary.originalVideoId)
    }

    @Test fun aPostTheViewerCannotSeeHasNoSummary() = runBlocking {
        assertNull(SoundService(fakeRest { 200 to "[]" }.first).summary(post))
    }

    @Test fun takeCountsSendOneArrayOfIds() = runBlocking {
        val other = UUID.fromString("67000000-0000-0000-0000-0000000000CD")
        val (rest, seen) = fakeRest {
            200 to """[{"video_id":"$post","sound_id":"$sound","take_count":7},{"video_id":"$other","sound_id":"$other","take_count":1}]"""
        }
        val counts = SoundService(rest).takeCounts(listOf(post, other))
        assertEquals("/rpc/sound_take_counts", seen.single().path)
        assertEquals(
            """{"target_videos":["67000000-0000-0000-0000-0000000000ab","67000000-0000-0000-0000-0000000000cd"]}""",
            seen.single().body,
        )
        assertEquals(listOf(post to 7, other to 1), counts.map { it.videoId to it.takeCount })
    }

    @Test fun takeCountsNeverSendMoreThanFiftyIdsInOneCall() = runBlocking {
        val ids = List(120) { UUID.randomUUID() }
        val (rest, seen) = fakeRest { r ->
            val asked = Json.parseToJsonElement(r.body!!).jsonObject["target_videos"]!!.jsonArray.map { it.jsonPrimitive.content }
            200 to asked.joinToString(",", "[", "]") { """{"video_id":"$it","sound_id":"$it","take_count":2}""" }
        }
        val counts = SoundService(rest).takeCounts(ids)
        val sizes = seen.map { Json.parseToJsonElement(it.body!!).jsonObject["target_videos"]!!.jsonArray.size }
        assertEquals(listOf(50, 50, 20), sizes)
        assertEquals(ids, counts.map { it.videoId })
        // Nothing to ask: no request at all.
        val (idle, idleSeen) = fakeRest { 200 to "[]" }
        assertTrue(SoundService(idle).takeCounts(emptyList()).isEmpty())
        assertTrue(idleSeen.isEmpty())
    }

    @Test fun topTakesOrderByLikesAndPageOnLikesThenId() = runBlocking {
        val (rest, seen) = fakeRest { 200 to "[]" }
        val service = SoundService(rest)
        service.takes(sound, SoundTakeOrder.TOP, after = null)
        val first = seen.last()
        assertEquals("GET", first.method)
        assertEquals("/sound_takes", first.path)
        assertEquals("*", first.query("select"))
        assertEquals("eq.$sound", first.query("sound_id"))
        assertEquals("like_count.desc.nullslast,id.desc.nullslast", first.query("order"))
        assertEquals("24", first.query("limit"))
        assertNull(first.query("or"))

        val last = video(id = post, likes = 7, createdAt = "2026-11-20T10:00:00.123456+00:00")
        service.takes(sound, SoundTakeOrder.TOP, after = last)
        assertEquals("(like_count.lt.7,and(like_count.eq.7,id.lt.67000000-0000-0000-0000-0000000000ab))", seen.last().query("or"))
        assertEquals("like_count.desc.nullslast,id.desc.nullslast", seen.last().query("order"))
    }

    @Test fun recentTakesOrderByDateAndPageOnTheRawServerTimestamp() = runBlocking {
        val (rest, seen) = fakeRest { 200 to "[]" }
        val last = video(id = post, likes = 7, createdAt = "2026-11-20T10:00:00.123456+00:00")
        SoundService(rest).takes(sound, SoundTakeOrder.RECENT, after = last)
        assertEquals("created_at.desc.nullslast,id.desc.nullslast", seen.single().query("order"))
        assertEquals(
            "(created_at.lt.2026-11-20T10:00:00.123456+00:00,and(created_at.eq.2026-11-20T10:00:00.123456+00:00,id.lt.67000000-0000-0000-0000-0000000000ab))",
            seen.single().query("or"),
        )
        assertEquals("24", seen.single().query("limit"))
        assertEquals(24, SoundService.PAGE_SIZE)
    }

    @Test fun takesDecodeTheViewRowsWithTheirExtraColumns() = runBlocking {
        val (rest, _) = fakeRest {
            200 to """[{"id":"$post","user_id":"$DISCOVERY_USER","video_key":"v.mp4","thumb_key":"t.jpg","caption":"Take",
                "like_count":3,"created_at":"2026-11-20T10:00:00+00:00","username":"ana","has_note_track":true,
                "sound_id":"$sound","is_original":false}]"""
        }
        val take = SoundService(rest).takes(sound, SoundTakeOrder.TOP, null).single()
        assertEquals(post, take.id)
        assertEquals("ana", take.username)
        assertTrue(take.hasNotes)
    }

    @Test fun serverErrorsReachTheCaller() = runBlocking {
        val service = SoundService(fakeRest { 500 to """{"code":"XX000","message":"boom"}""" }.first)
        try { service.summary(post); fail() } catch (e: PostgrestException) { assertEquals("boom", e.message) }
        try { service.takes(sound, SoundTakeOrder.TOP, null); fail() } catch (e: PostgrestException) { assertEquals("XX000", e.code) }
        try { service.takeCounts(listOf(post)); fail() } catch (e: PostgrestException) { assertEquals(500, e.status) }
    }
}
