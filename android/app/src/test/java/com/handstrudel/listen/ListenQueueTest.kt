package com.handstrudel.listen

import com.handstrudel.social.data.RestJson
import com.handstrudel.social.listen.ListenMode
import com.handstrudel.social.listen.ListenQueue
import com.handstrudel.social.listen.ListenSource
import com.handstrudel.social.listen.ListenStrings
import com.handstrudel.social.listen.ListenTrack
import com.handstrudel.support.SharedFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.UUID

/** Every `player_cases` entry of `shared/listen/contract.json` against the [ListenQueue] reducer. */
class ListenQueueTest {
    private val contract: JsonObject = Json.parseToJsonElement(SharedFiles.file("shared/listen/contract.json").readText()).jsonObject
    private val sample: List<ListenTrack> = RestJson.decodeFromString(contract.getValue("sample_page").toString())
    private val source = ListenSource(ListenMode.LATEST)

    /** [n] tracks cycling through the sample rows (so creators repeat), each with its own id. */
    private fun tracks(n: Int, salt: Int = 0): List<ListenTrack> = (0 until n).map { i ->
        sample[i % sample.size].copy(id = UUID(0x1157EL + salt, i.toLong()))
    }

    @Test fun everyPlayerCase() {
        val cases = contract.getValue("player_cases").jsonArray.map { it.jsonObject }
        assertTrue(cases.size >= 17)
        for (case in cases) {
            val id = case.getValue("id").jsonPrimitive.content
            val list = tracks(case.getValue("queue").jsonPrimitive.int)
            val hasMore = case["has_more"]?.jsonPrimitive?.booleanOrNull ?: false
            var q = ListenQueue().play(list, case.getValue("index").jsonPrimitive.int, source, hasMore)
            val playing = case["playing"]?.jsonPrimitive?.booleanOrNull
            if (playing != null) q = q.setPlaying(playing)
            val position = case["position_s"]?.jsonPrimitive?.double ?: 0.0
            val before = q
            q = when (val action = case.getValue("action").jsonPrimitive.content) {
                "previous" -> q.previous(position)
                "ended" -> q.ended()
                "no_audio" -> q.failed(q.current!!.id)
                "fail_x3" -> q.failed(q.current!!.id).let { it.failed(it.current!!.id) }.let { it.failed(it.current!!.id) }
                "background_then_foreground" -> q.background().foreground()
                // Android has no "inactive" phase that pauses: ON_PAUSE (a dialog, the shade) changes nothing.
                "inactive_then_active" -> q
                "interruption_should_resume" -> q.interruptionBegan().interruptionEnded(shouldResume = true)
                "http_404" -> q.gone(q.current!!.id)
                "switch_mode" -> q // lists change; the queue is a snapshot
                "refresh_source_list" -> q
                "tap_row_0_of_other_list_of_2" -> q.play(tracks(2, salt = 1), 0, ListenSource(ListenMode.TOP), hasMore = false)
                "block_creator_of_index_0" -> q.blocked(q.tracks[0].userId)
                else -> { fail("$id: unknown action $action"); q }
            }

            case["expect_index"]?.let { assertEquals(id, it.jsonPrimitive.int, q.index) }
            case["expect_playing"]?.let { assertEquals(id, it.jsonPrimitive.boolean, q.playing) }
            case["expect_queue"]?.let { assertEquals(id, it.jsonPrimitive.int, q.tracks.size) }
            case["expect_load_more"]?.let { assertEquals(id, it.jsonPrimitive.boolean, q.wantsMore) }
            case["expect_position_s"]?.let {
                // Position 0 means the current track starts again.
                assertEquals(id, 0.0, it.jsonPrimitive.double, 0.0)
                assertNotEquals("$id restarts", before.restartToken, q.restartToken)
            }
            case["expect_failed"]?.let { failed ->
                assertEquals(id, failed.jsonArray.map { list[it.jsonPrimitive.int].id }.toSet(), q.failedIds)
            }
            case["expect_error"]?.let { assertEquals(id, ListenStrings.PLAY_FAILED, q.error); assertEquals("play_failed", it.jsonPrimitive.content) }
            if (case["expect_queue_excludes_creator"]?.jsonPrimitive?.boolean == true) {
                val blocked = list[0].userId
                assertTrue(id, q.tracks.none { it.userId == blocked })
                assertTrue(id, q.tracks.isNotEmpty())
            }
        }
    }

    @Test fun endOfQueueContinuesWhenThePageArrives() {
        val list = tracks(3)
        var q = ListenQueue().play(list, 2, source, hasMore = true).ended()
        assertTrue(q.wantsMore)
        assertEquals(2, q.index)
        q = q.appended(tracks(2, salt = 9), hasMore = false)
        assertEquals(5, q.tracks.size)
        assertEquals(3, q.index)
        assertTrue(q.playing)
        assertFalse(q.wantsMore)
    }

    @Test fun repeatedRowsAreDroppedWhenPagesMerge() {
        val list = tracks(3)
        val q = ListenQueue().play(list, 0, source, hasMore = true).appended(list.drop(1) + tracks(1, salt = 4), hasMore = true)
        assertEquals(4, q.tracks.size)
        assertEquals(q.tracks.map { it.id }.toSet().size, q.tracks.size)
    }

    @Test fun playAfterTheLastPageStartsAgainFromTheFirstTrack() {
        var q = ListenQueue().play(tracks(2), 1, source, hasMore = false).ended()
        assertFalse(q.playing)
        assertEquals(1, q.index)
        q = q.setPlaying(true)
        assertEquals(0, q.index)
        assertTrue(q.playing)
    }

    @Test fun aSuccessfulTrackResetsTheFailureStreak() {
        val list = tracks(5)
        var q = ListenQueue().play(list, 0, source, hasMore = false)
        q = q.failed(q.current!!.id).failed(q.tracks[1].id)
        assertEquals(2, q.consecutiveFailures)
        q = q.started()
        assertEquals(0, q.consecutiveFailures)
        q = q.failed(q.current!!.id)
        assertTrue(q.playing)
        assertEquals(null, q.error)
    }

    @Test fun tryAgainAfterThreeFailuresPlaysAgain() {
        var q = ListenQueue().play(tracks(4), 0, source, hasMore = false)
        repeat(3) { q = q.failed(q.current!!.id) }
        assertFalse(q.playing)
        q = q.setPlaying(true)
        assertTrue(q.playing)
        assertEquals(null, q.error)
    }

    @Test fun reportRemovesOnlyThatPost() {
        val list = tracks(3)
        val q = ListenQueue().play(list, 2, source, hasMore = false).reported(list[0].id)
        assertEquals(2, q.tracks.size)
        assertEquals(list[2].id, q.current?.id)
    }

    @Test fun goneLastTrackStops() {
        val list = tracks(2)
        val q = ListenQueue().play(list, 1, source, hasMore = false).gone(list[1].id)
        assertEquals(1, q.tracks.size)
        assertFalse(q.playing)
    }

    @Test fun nextNearTheEndPrefetches() {
        val q = ListenQueue().play(tracks(5), 2, source, hasMore = true).prefetch()
        assertTrue(q.wantsMore)
        assertFalse(ListenQueue().play(tracks(10), 1, source, hasMore = true).prefetch().wantsMore)
    }
}
