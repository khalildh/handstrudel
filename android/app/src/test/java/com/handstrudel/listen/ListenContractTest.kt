package com.handstrudel.listen

import com.handstrudel.remote.RemoteConfigKeys
import com.handstrudel.remote.RemoteValues
import com.handstrudel.social.data.HttpTransport
import com.handstrudel.social.data.PostgrestException
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.data.RestRequest
import com.handstrudel.social.data.RestResponse
import com.handstrudel.social.data.SupabaseRest
import com.handstrudel.social.listen.ListenCursor
import com.handstrudel.social.listen.ListenError
import com.handstrudel.social.listen.ListenMode
import com.handstrudel.social.listen.ListenPlayback
import com.handstrudel.social.listen.ListenSource
import com.handstrudel.social.listen.ListenStrings
import com.handstrudel.social.listen.ListenTags
import com.handstrudel.social.listen.ListenTrack
import com.handstrudel.social.listen.LiveListenService
import com.handstrudel.social.listen.listenTrackParams
import com.handstrudel.social.listen.mergeListenPages
import com.handstrudel.support.SharedFiles
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.UUID

/**
 * Listen against the shared contract `shared/listen/contract.json` (docs/listen.md 7.1, 7.4),
 * read from the repo, never a copy: switches, decoding, cursors, labels, strings, tags, and the
 * pgTAP visibility cases.
 */
class ListenContractTest {
    private val contract: JsonObject = Json.parseToJsonElement(SharedFiles.file("shared/listen/contract.json").readText()).jsonObject

    private fun samplePage(): List<ListenTrack> =
        RestJson.decodeFromString(contract.getValue("sample_page").toString())

    @Test fun switchesAreTheRemoteKeysAndDefaultOff() {
        val switches = contract.getValue("switches").jsonObject
        val enabled = switches.getValue("enabled").jsonObject
        val controls = switches.getValue("creator_controls").jsonObject
        assertEquals(RemoteConfigKeys.LISTEN, enabled.getValue("key").jsonPrimitive.content)
        assertEquals(RemoteConfigKeys.LISTEN_CREATOR_CONTROLS, controls.getValue("key").jsonPrimitive.content)
        assertFalse(enabled.getValue("default").jsonPrimitive.boolean)
        assertFalse(controls.getValue("default").jsonPrimitive.boolean)
        assertEquals(RemoteConfigKeys.Kind.Bool, RemoteConfigKeys.definitions.getValue(RemoteConfigKeys.LISTEN).kind)
        assertEquals(RemoteConfigKeys.Kind.Bool, RemoteConfigKeys.definitions.getValue(RemoteConfigKeys.LISTEN_CREATOR_CONTROLS).kind)

        // Nothing is on until the server says so.
        assertFalse(RemoteValues().listenEnabled)
        assertFalse(RemoteValues().listenCreatorControls)
        val defaults = RemoteConfigKeys.toValues(RemoteConfigKeys.defaults, "1.0.3")
        assertFalse(defaults.listenEnabled)
        assertFalse(defaults.listenCreatorControls)
    }

    @Test fun creatorControlsAreImpliedByEnabled() {
        val on = JsonPrimitive(true)
        val enabledOnly = RemoteConfigKeys.toValues(RemoteConfigKeys.defaults + (RemoteConfigKeys.LISTEN to on), "1.0.3")
        assertTrue(enabledOnly.listenEnabled)
        assertTrue(enabledOnly.listenCreatorControls)
        val controlsOnly = RemoteConfigKeys.toValues(RemoteConfigKeys.defaults + (RemoteConfigKeys.LISTEN_CREATOR_CONTROLS to on), "1.0.3")
        assertFalse(controlsOnly.listenEnabled)
        assertTrue(controlsOnly.listenCreatorControls)
        // A wrongly typed value keeps the default (off).
        val wrong = RemoteConfigKeys.toValues(RemoteConfigKeys.defaults + (RemoteConfigKeys.LISTEN to JsonPrimitive("true")), "1.0.3")
        assertFalse(wrong.listenEnabled)
    }

    @Test fun samplePageDecodesIncludingNullDuration() {
        val tracks = samplePage()
        assertEquals(3, tracks.size)
        val columns = contract.getValue("rpc").jsonObject.getValue("columns").jsonArray.map { it.jsonPrimitive.content }
        // Every column is a field of the row.
        val first = contract.getValue("sample_page").jsonArray[0].jsonObject
        assertEquals(columns.toSet(), first.keys)
        assertEquals(42.5, tracks[0].durationS!!, 0.0)
        assertEquals(15.0, tracks[1].durationS!!, 0.0)
        assertNull(tracks[2].durationS)
        assertNull(tracks[2].thumbKey)
        assertNull(tracks[2].thumbUrl)
        assertTrue(tracks[1].likedByMe)
        assertEquals("lina", tracks[0].username)
        assertEquals(UUID.fromString("00000000-0000-4000-8000-0000000000a1"), tracks[0].userId)
    }

    @Test fun titlesAndRowLabelsMatchTheFixture() {
        val labels = contract.getValue("sample_row_labels").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(labels, samplePage().map { it.rowLabel() })
        assertEquals(listOf("night wheel", ListenStrings.FALLBACK_TITLE, "Night Glass"), samplePage().map { it.title })
        assertEquals("night wheel, by @lina, 0:43, Playing", samplePage()[0].rowLabel(playing = true))
        assertEquals("Night Glass, by @lina, No sound", samplePage()[2].rowLabel(noSound = true))
    }

    @Test fun cursorsMatchTheContract() {
        val rpc = contract.getValue("rpc").jsonObject
        val cursor = rpc.getValue("cursor").jsonObject
        assertEquals(listOf("like_count", "created_at", "id"), cursor.getValue("top").jsonArray.map { it.jsonPrimitive.content })
        val last = samplePage().last()
        val next = contract.getValue("sample_next_cursor").jsonObject

        val top = listenTrackParams("android", "1.0.3", ListenSource(ListenMode.TOP), ListenCursor.after(ListenMode.TOP, last), 20)
        val topExpected = next.getValue("top").jsonObject
        for ((k, v) in topExpected) assertEquals(k, v.jsonPrimitive.content, top.getValue(k).jsonPrimitive.content)

        for (mode in listOf(ListenMode.LATEST, ListenMode.FOLLOWING)) {
            val params = listenTrackParams("android", "1.0.3", ListenSource(mode), ListenCursor.after(mode, last), 20)
            val expected = next.getValue("latest").jsonObject
            for ((k, v) in expected) assertEquals(k, v.jsonPrimitive.content, params.getValue(k).jsonPrimitive.content)
            assertFalse("$mode never sends likes", "p_after_likes" in params)
        }

        val creator = UUID.fromString("00000000-0000-4000-8000-0000000000a1")
        val creatorParams = listenTrackParams("android", "1.0.3", ListenSource(ListenMode.CREATOR, creator), null, 20)
        assertEquals("creator", creatorParams.getValue("p_mode").jsonPrimitive.content)
        assertEquals(creator.toString(), creatorParams.getValue("p_creator").jsonPrimitive.content)
        assertFalse("p_after_id" in creatorParams)

        // Every key sent is a declared parameter; the limit is clamped to the server's range.
        val declared = rpc.getValue("params").jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertTrue(declared.containsAll(top.keys))
        val limit = rpc.getValue("limit").jsonObject
        assertEquals(limit.getValue("max").jsonPrimitive.int,
            listenTrackParams("android", "1.0.3", ListenSource(ListenMode.TOP), null, 99).getValue("p_limit").jsonPrimitive.int)
        assertEquals(limit.getValue("min").jsonPrimitive.int,
            listenTrackParams("android", "1.0.3", ListenSource(ListenMode.TOP), null, 0).getValue("p_limit").jsonPrimitive.int)
        assertEquals(rpc.getValue("platforms").jsonArray.map { it.jsonPrimitive.content }.contains(LiveListenService.PLATFORM), true)
        assertEquals(rpc.getValue("modes").jsonArray.map { it.jsonPrimitive.content }, ListenMode.entries.map { it.raw })
    }

    @Test fun pagesMergeWithoutDuplicates() {
        val page = samplePage()
        val merged = mergeListenPages(page.take(2), page.drop(1))
        assertEquals(page.map { it.id }, merged.map { it.id })
    }

    @Test fun stringsEqualTheFixture() {
        val strings = contract.getValue("strings").jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertEquals(strings, ListenStrings.byId)
    }

    @Test fun tagsEqualTheFixture() {
        val ids = contract.getValue("accessibility_ids").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(ids, ListenTags.all)
    }

    @Test fun playerConstantsEqualTheFixture() {
        val player = contract.getValue("player").jsonObject
        assertEquals(player.getValue("previous_restart_threshold_s").jsonPrimitive.double, ListenPlayback.PREVIOUS_RESTART_THRESHOLD_S, 0.0)
        assertEquals(player.getValue("max_consecutive_failures").jsonPrimitive.int, ListenPlayback.MAX_CONSECUTIVE_FAILURES)
        assertEquals(player.getValue("load_more_within_rows").jsonPrimitive.int, ListenPlayback.LOAD_MORE_WITHIN_ROWS)
        assertEquals(player.getValue("scrubber_step_s").jsonPrimitive.double, ListenPlayback.SCRUBBER_STEP_S, 0.0)
    }

    @Test fun everyVisibilityCaseIsInThePgTapSuite() {
        val sql = SharedFiles.file("supabase/tests/database/listen.test.sql").readText()
        val cases = contract.getValue("visibility_cases").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertTrue(cases.isNotEmpty())
        for (id in cases) assertTrue("missing -- case:$id", Regex("--\\s*case:${Regex.escape(id)}\\b").containsMatchIn(sql))
    }

    @Test fun serverErrorsMapToListenErrors() {
        val errors = contract.getValue("rpc").jsonObject.getValue("errors").jsonObject
        val off = errors.getValue("off").jsonPrimitive.content
        val bad = errors.getValue("bad_request").jsonPrimitive.content
        assertSame(ListenError.Off, LiveListenService.mapError(PostgrestException("P0001", off, 400)))
        assertSame(ListenError.BadRequest, LiveListenService.mapError(PostgrestException("P0001", bad, 400)))
        assertTrue(LiveListenService.mapError(java.io.IOException("offline")) is ListenError.Failed)
    }

    @Test fun serviceSendsTheRpcAndMapsListenOff() = runBlocking {
        val requests = mutableListOf<RestRequest>()
        var reply = RestResponse(200, contract.getValue("sample_page").toString())
        val rest = SupabaseRest("https://example.supabase.co", "anon", HttpTransport { requests += it; reply }, accessToken = { null })
        val service = LiveListenService(rest, appVersion = "1.0.3")

        val tracks = service.tracks(ListenSource(ListenMode.LATEST), null, 10)
        assertEquals(3, tracks.size)
        val request = requests.single()
        assertEquals("POST", request.method)
        assertTrue(request.url.endsWith("/rest/v1/rpc/listen_tracks"))
        val body = Json.parseToJsonElement(String(request.body!!)).jsonObject
        assertEquals("android", body.getValue("p_platform").jsonPrimitive.content)
        assertEquals("1.0.3", body.getValue("p_app_version").jsonPrimitive.content)
        assertEquals("latest", body.getValue("p_mode").jsonPrimitive.content)

        reply = RestResponse(400, """{"code":"P0001","message":"LISTEN_OFF","details":null,"hint":null}""")
        try {
            service.tracks(ListenSource(ListenMode.TOP), null, 10)
            fail("expected LISTEN_OFF")
        } catch (e: ListenError) {
            assertSame(ListenError.Off, e)
        }
    }

    @Test fun postToggleTreatsZeroChangedRowsAsSaveFailed() = runBlocking {
        val requests = mutableListOf<RestRequest>()
        var reply = RestResponse(200, "[]")
        val rest = SupabaseRest("https://example.supabase.co", "anon", HttpTransport { requests += it; reply }, accessToken = { "jwt" })
        val service = LiveListenService(rest, appVersion = "1.0.3")
        val id = UUID.fromString("00000000-0000-4000-8000-000000000001")
        try {
            service.setPostExcluded(id, true)
            fail("0 rows must fail")
        } catch (e: ListenError.SaveFailed) {
            assertEquals(ListenStrings.SAVE_FAILED, e.message)
        }
        val patch = requests.single()
        assertEquals("PATCH", patch.method)
        assertTrue(patch.url.contains("id=eq.$id"))
        assertTrue(patch.headers.getValue("Prefer").contains("return=representation"))
        assertEquals("""{"listen_excluded":true}""", String(patch.body!!))

        reply = RestResponse(200, """[{"id":"$id"}]""")
        service.setPostExcluded(id, false) // one row changed: no error

        // The account toggle upserts include_posts only, never user_id.
        requests.clear()
        reply = RestResponse(201, "")
        service.setIncludePosts(true)
        val upsert = requests.single()
        assertEquals("POST", upsert.method)
        assertTrue(upsert.url.contains("listen_preferences"))
        assertTrue(upsert.url.contains("on_conflict=user_id"))
        assertEquals("""{"include_posts":true}""", String(upsert.body!!))
    }
}
