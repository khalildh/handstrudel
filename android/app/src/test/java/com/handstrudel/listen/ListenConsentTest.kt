package com.handstrudel.listen

import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.social.data.HttpTransport
import com.handstrudel.social.data.RestRequest
import com.handstrudel.social.data.RestResponse
import com.handstrudel.social.data.SupabaseRest
import com.handstrudel.social.listen.ListenConsent
import com.handstrudel.social.listen.ListenIncludedNotice
import com.handstrudel.social.listen.ListenPostState
import com.handstrudel.social.listen.ListenStrings
import com.handstrudel.social.listen.LiveListenService
import com.handstrudel.support.SharedFiles
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Listen is opt-out (owner decision 2026-12-07): no `listen_preferences` row means a creator's
 * public posts are in Listen; the account toggle and the per-post toggle opt out; play-alongs
 * are never included. Plus the one-time "Your posts are in Listen" notice (contract `notice`).
 */
class ListenConsentTest {
    private val contract: JsonObject = Json.parseToJsonElement(SharedFiles.file("shared/listen/contract.json").readText()).jsonObject
    private val user = UUID.fromString("00000000-0000-4000-8000-0000000000a1")
    private val other = UUID.fromString("00000000-0000-4000-8000-0000000000b2")

    // ---- consent ------------------------------------------------------------------------

    @Test fun consentDefaultsMatchTheContract() {
        val consent = contract.getValue("consent").jsonObject
        assertTrue(consent.getValue("account_default").jsonPrimitive.boolean)
        assertEquals(ListenConsent.ACCOUNT_DEFAULT, consent.getValue("account_default").jsonPrimitive.boolean)
        assertEquals(ListenConsent.ACCOUNT_DEFAULT, consent.getValue("account_no_row").jsonPrimitive.boolean)
        assertEquals(ListenConsent.POST_DEFAULT_EXCLUDED, consent.getValue("post_default").jsonPrimitive.boolean)
    }

    @Test fun noPreferenceRowIsIncluded() {
        assertTrue(ListenConsent.isTrack(includePosts = null, listenExcluded = false, isPlayAlong = false))
    }

    @Test fun explicitAccountOptOutIsExcluded() {
        assertFalse(ListenConsent.isTrack(includePosts = false, listenExcluded = false, isPlayAlong = false))
        assertTrue(ListenConsent.isTrack(includePosts = true, listenExcluded = false, isPlayAlong = false))
    }

    @Test fun perPostExclusionIsExcluded() {
        assertFalse(ListenConsent.isTrack(includePosts = null, listenExcluded = true, isPlayAlong = false))
        assertFalse(ListenConsent.isTrack(includePosts = true, listenExcluded = true, isPlayAlong = false))
    }

    @Test fun playAlongsAreAlwaysExcluded() {
        for (include in listOf(null, true, false)) for (excluded in listOf(false, true)) {
            assertFalse("include=$include excluded=$excluded", ListenConsent.isTrack(include, excluded, isPlayAlong = true))
        }
    }

    @Test fun postSheetShowsTheToggleUnlessPlayAlongOrAccountOff() {
        val post = ListenPostState(excluded = false, isPlayAlong = false)
        assertEquals(ListenConsent.PostSheet.TOGGLE, ListenConsent.postSheet(post, accountOn = ListenConsent.ACCOUNT_DEFAULT))
        assertEquals(ListenConsent.PostSheet.TOGGLE, ListenConsent.postSheet(post.copy(excluded = true), accountOn = true))
        assertEquals(ListenConsent.PostSheet.ACCOUNT_OFF, ListenConsent.postSheet(post, accountOn = false))
        assertEquals(ListenConsent.PostSheet.PLAY_ALONG, ListenConsent.postSheet(post.copy(isPlayAlong = true), accountOn = true))
        assertEquals(ListenConsent.PostSheet.PLAY_ALONG, ListenConsent.postSheet(post.copy(isPlayAlong = true), accountOn = false))
    }

    private fun service(reply: () -> RestResponse, requests: MutableList<RestRequest> = mutableListOf()) =
        LiveListenService(SupabaseRest("https://example.supabase.co", "anon", HttpTransport { requests += it; reply() }, accessToken = { "jwt" }), "1.0.3")

    @Test fun serviceReadsNoRowAsIncludedAndARowAsStored() = runBlocking {
        val requests = mutableListOf<RestRequest>()
        var body = "[]"
        val service = service({ RestResponse(200, body) }, requests)

        assertTrue("no listen_preferences row: included", service.includePosts(user))
        val read = requests.single()
        assertEquals("GET", read.method)
        assertTrue(read.url.contains("listen_preferences"))
        assertTrue(read.url.contains("user_id=eq.$user"))

        body = """[{"include_posts":false}]"""
        assertFalse("explicit opt-out", service.includePosts(user))
        body = """[{"include_posts":true}]"""
        assertTrue(service.includePosts(user))
    }

    @Test fun hasAnyPostsProbesOnePublicPostAndFailsToNull() = runBlocking {
        val requests = mutableListOf<RestRequest>()
        var reply = RestResponse(200, """[{"id":"$other"}]""")
        val service = service({ reply }, requests)
        assertEquals(true, service.hasAnyPosts(user))
        val probe = requests.single()
        assertTrue(probe.url.contains("feed_videos"))
        assertTrue(probe.url.contains("user_id=eq.$user"))
        assertTrue(probe.url.contains("limit=1"))

        reply = RestResponse(200, "[]")
        assertEquals(false, service.hasAnyPosts(user))
        reply = RestResponse(500, """{"message":"boom"}""")
        assertNull(service.hasAnyPosts(user))
    }

    // ---- copy -------------------------------------------------------------------------------

    @Test fun copySaysEveryoneIsIncludedByDefault() {
        assertEquals("Posts show up here as people share them.", ListenStrings.EMPTY_BODY)
        assertEquals("Include my posts in Listen", ListenStrings.SETTINGS_TOGGLE)
        assertTrue(ListenStrings.SETTINGS_FOOTER.startsWith(
            "Your public posts' audio is in Listen unless you turn this off. Play-alongs are never included."))
        assertEquals("Your posts aren't in Listen. Turn it on in Settings → Listen.", ListenStrings.POST_ACCOUNT_OFF)
        assertEquals("Your posts are in Listen", ListenStrings.NOTICE_TITLE)
        assertEquals(
            "Listen plays the audio from public posts. You can turn this off for all your posts in Settings → Listen, " +
                "or for one post from its menu.",
            ListenStrings.NOTICE_BODY,
        )
        assertEquals("Settings", ListenStrings.NOTICE_SETTINGS)
        assertEquals("OK", ListenStrings.NOTICE_OK)
        // Nothing says creators have to opt in any more.
        for ((id, text) in ListenStrings.byId) {
            assertFalse(id, text.contains("when their creators include", ignoreCase = true))
            assertFalse(id, text.contains("opt in", ignoreCase = true))
        }
        val noticeStrings = contract.getValue("notice").jsonObject.getValue("strings").jsonArray.map { it.jsonPrimitive.content }
        for (id in noticeStrings) assertTrue(id, id in ListenStrings.byId)
    }

    // ---- the one-time notice ------------------------------------------------------------

    @Test fun noticeRuleMatchesTheContractCases() {
        val cases = contract.getValue("notice_cases").jsonArray.map { it.jsonObject }
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            fun b(key: String) = case.getValue(key).jsonPrimitive.boolean
            val shown = ListenIncludedNotice.shouldShow(
                enabled = b("enabled"),
                user = if (b("signed_in")) user else null,
                hasPosts = b("has_posts"),
                shownForUser = b("shown_for_user"),
                capturing = b("capturing"),
            )
            assertEquals(case.getValue("id").jsonPrimitive.content, b("expect_show"), shown)
        }
    }

    @Test fun aFailedPostsProbeIsNotYes() {
        assertFalse(ListenIncludedNotice.shouldShow(enabled = true, user = user, hasPosts = null, shownForUser = false, capturing = false))
    }

    @Test fun noticeShowsOncePerUserAndIsRemembered() = runBlocking {
        val store = InMemoryPrefsStore()
        var probes = 0
        val hasPosts: suspend (UUID) -> Boolean? = { probes++; true }

        assertTrue(ListenIncludedNotice.check(enabled = true, user = user, capturing = false, store = store, hasPosts = hasPosts))
        assertTrue(ListenIncludedNotice.wasShown(store, user))
        assertEquals("true", store.getString("listenIncludedNoticeShown.${user.toString().lowercase()}"))

        // Second time: not shown, and the server is not asked again.
        assertFalse(ListenIncludedNotice.check(enabled = true, user = user, capturing = false, store = store, hasPosts = hasPosts))
        assertEquals(1, probes)

        // Another account on the same device still gets it once.
        assertFalse(ListenIncludedNotice.wasShown(store, other))
        assertTrue(ListenIncludedNotice.check(enabled = true, user = other, capturing = false, store = store, hasPosts = hasPosts))
        assertEquals(2, probes)
    }

    @Test fun noticeWaitsWithoutRememberingWhenItCannotShow() = runBlocking {
        val store = InMemoryPrefsStore()
        var probes = 0
        val yes: suspend (UUID) -> Boolean? = { probes++; true }

        // Switch off, signed out, capturing: no probe, nothing remembered.
        assertFalse(ListenIncludedNotice.check(enabled = false, user = user, capturing = false, store = store, hasPosts = yes))
        assertFalse(ListenIncludedNotice.check(enabled = true, user = null, capturing = false, store = store, hasPosts = yes))
        assertFalse(ListenIncludedNotice.check(enabled = true, user = user, capturing = true, store = store, hasPosts = yes))
        assertEquals(0, probes)

        // No posts, or a failed / throwing probe: not shown, not remembered.
        assertFalse(ListenIncludedNotice.check(enabled = true, user = user, capturing = false, store = store, hasPosts = { false }))
        assertFalse(ListenIncludedNotice.check(enabled = true, user = user, capturing = false, store = store, hasPosts = { null }))
        assertFalse(ListenIncludedNotice.check(enabled = true, user = user, capturing = false, store = store,
            hasPosts = { throw java.io.IOException("offline") }))
        // The screen stopped being calm during the probe (capture started, sheet opened).
        assertFalse(ListenIncludedNotice.check(enabled = true, user = user, capturing = false, store = store, hasPosts = yes,
            stillCalm = { false }))
        assertFalse(ListenIncludedNotice.wasShown(store, user))

        // Once everything lines up, it shows.
        assertTrue(ListenIncludedNotice.check(enabled = true, user = user, capturing = false, store = store, hasPosts = yes))
    }
}
