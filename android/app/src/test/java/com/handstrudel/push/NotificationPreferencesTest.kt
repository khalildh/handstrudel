package com.handstrudel.push

import com.handstrudel.social.data.RestJson
import com.handstrudel.social.fakeRest
import com.handstrudel.ui.settings.NotificationSettingsCopy
import com.handstrudel.ui.settings.USAGE_ANALYTICS_FOOTER
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

/** iOS `NotificationPreferences`, its requests and the settings sheet's save-and-revert rule. */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationPreferencesTest {
    private val user = UUID.fromString("a7000000-0000-0000-0000-000000000001")

    // ---- the model ----------------------------------------------------------------------

    @Test fun everythingIsOnByDefault() {
        val defaults = NotificationPreferences()
        for (toggle in NotificationPreferences.Toggle.entries) assertTrue(toggle.name, defaults[toggle])
    }

    @Test fun togglesAreTheSixOfTheSheetInOrder() {
        assertEquals(
            listOf(
                Triple("Play-alongs", "Someone plays along with or remixes your post", "notification-toggle-play-alongs"),
                Triple("Take replies", "Someone replies to your post with a take", "notification-toggle-take-replies"),
                Triple("Likes", "At most one per post per hour", "notification-toggle-likes"),
                Triple("Comments", "Someone comments on your post", "notification-toggle-comments"),
                Triple("New posts", "Someone you follow posts", "notification-toggle-new-posts"),
                Triple("Weekly challenge", "A new challenge starts", "notification-toggle-weekly-challenge"),
            ),
            NotificationPreferences.Toggle.entries.map { Triple(it.title, it.detail, it.testTag) },
        )
    }

    @Test fun eachToggleChangesItsOwnColumn() {
        for (toggle in NotificationPreferences.Toggle.entries) {
            val changed = NotificationPreferences().with(toggle, false)
            assertFalse(changed[toggle])
            for (other in NotificationPreferences.Toggle.entries - toggle) assertTrue(changed[other])
            val json = changed.toJson()
            assertEquals(false, json.getValue(toggle.column).jsonPrimitive.boolean)
            assertEquals(changed, RestJson.decodeFromString(NotificationPreferences.serializer(), json.toString()))
        }
    }

    @Test fun theColumnListIsTheOneIosSelects() {
        assertEquals("remixes,take_replies,likes,comments,following_posts,challenges", NotificationPreferences.COLUMNS)
    }

    @Test fun theSavedBodyHasAllSixColumnsAndNothingElse() {
        // The insert grant covers exactly these columns; `user_id` defaults to auth.uid() on the server.
        val json = NotificationPreferences(likes = false).toJson()
        assertEquals(listOf("remixes", "take_replies", "likes", "comments", "following_posts", "challenges"), json.keys.toList())
        assertEquals("""{"remixes":true,"take_replies":true,"likes":false,"comments":true,"following_posts":true,"challenges":true}""", json.toString())
    }

    @Test fun aRowIsDecodedAndUnknownColumnsAreIgnored() {
        val row = """{"remixes":false,"take_replies":true,"likes":false,"comments":true,"following_posts":false,"challenges":true,"updated_at":"2026-12-01T00:00:00Z"}"""
        assertEquals(
            NotificationPreferences(remixes = false, likes = false, followingPosts = false),
            RestJson.decodeFromString(NotificationPreferences.serializer(), row),
        )
    }

    // ---- the requests -------------------------------------------------------------------

    @Test fun loadSelectsTheSixColumnsOfTheSignedInAccount() = runTest {
        val (rest, seen) = fakeRest(token = "jwt") { 200 to """[{"remixes":true,"take_replies":false,"likes":true,"comments":true,"following_posts":true,"challenges":false}]""" }
        val loaded = NotificationPreferencesService(rest) { user }.load()
        assertEquals(NotificationPreferences(takeReplies = false, challenges = false), loaded)
        val request = seen.single()
        assertEquals("GET", request.method)
        assertEquals("/notification_preferences", request.path)
        assertEquals("remixes,take_replies,likes,comments,following_posts,challenges", request.query("select"))
        assertEquals("eq.$user", request.query("user_id"))
    }

    @Test fun noRowMeansEverythingOn() = runTest {
        val (rest, _) = fakeRest(token = "jwt") { 200 to "[]" }
        assertEquals(NotificationPreferences(), NotificationPreferencesService(rest) { user }.load())
    }

    @Test fun signedOutLoadsDefaultsWithoutARequest() = runTest {
        val (rest, seen) = fakeRest { 500 to "{}" }
        assertEquals(NotificationPreferences(), NotificationPreferencesService(rest) { null }.load())
        assertTrue(seen.isEmpty())
    }

    @Test fun saveUpsertsOnTheAccount() = runTest {
        val (rest, seen) = fakeRest(token = "jwt") { 201 to "" }
        NotificationPreferencesService(rest) { user }.save(NotificationPreferences(comments = false))
        val request = seen.single()
        assertEquals("POST", request.method)
        assertEquals("/notification_preferences", request.path)
        assertEquals("user_id", request.query("on_conflict"))
        assertTrue(request.raw.headers.getValue("Prefer").contains("resolution=merge-duplicates"))
        val body = Json.parseToJsonElement(request.body!!).jsonObject
        assertEquals(6, body.size)
        assertEquals(false, body.getValue("comments").jsonPrimitive.boolean)
        assertFalse("user_id" in body)
    }

    // ---- the sheet's state --------------------------------------------------------------

    private class Store(var saved: NotificationPreferences = NotificationPreferences()) : NotificationPreferencesStore {
        val saves = mutableListOf<NotificationPreferences>()
        var loadFails = false
        /** Completed by the test to let a save finish (true) or fail (false). */
        var gate: CompletableDeferred<Boolean>? = null
        override suspend fun load(): NotificationPreferences {
            if (loadFails) throw IOException("offline")
            return saved
        }
        override suspend fun save(preferences: NotificationPreferences) {
            saves += preferences
            if (gate?.await() == false) throw IOException("offline")
            saved = preferences
        }
    }

    private fun TestScope.model(store: Store) = NotificationSettingsModel(store, CoroutineScope(StandardTestDispatcher(testScheduler)))

    @Test fun switchesAreDisabledUntilTheSettingsArrive() = runTest {
        val store = Store(NotificationPreferences(likes = false))
        val model = model(store)
        assertFalse(model.loaded.value)
        assertEquals(NotificationPreferences(), model.preferences.value)
        model.load()
        assertTrue(model.loaded.value)
        assertEquals(NotificationPreferences(likes = false), model.preferences.value)
        assertFalse(model.failed.value)
    }

    @Test fun aFailedLoadShowsTheAlertAndLeavesTheSwitchesDisabled() = runTest {
        val model = model(Store().apply { loadFails = true })
        model.load()
        assertFalse(model.loaded.value)
        assertTrue(model.failed.value)
        model.dismissFailure()
        assertFalse(model.failed.value)
    }

    @Test fun aSwitchChangesAtOnceAndIsSaved() = runTest {
        val store = Store()
        val model = model(store)
        model.load()
        model.set(NotificationPreferences.Toggle.LIKES, false)
        assertFalse("before the save has even started", model.preferences.value.likes)
        advanceUntilIdle()
        assertEquals(listOf(NotificationPreferences(likes = false)), store.saves)
        assertEquals(NotificationPreferences(likes = false), store.saved)
        assertFalse(model.failed.value)
    }

    @Test fun aFailedSaveRevertsTheSwitchAndShowsTheAlert() = runTest {
        val store = Store().apply { gate = CompletableDeferred(false) }
        val model = model(store)
        model.load()
        model.set(NotificationPreferences.Toggle.COMMENTS, false)
        assertFalse(model.preferences.value.comments)
        advanceUntilIdle()
        assertTrue("back to what it was", model.preferences.value.comments)
        assertTrue(model.failed.value)
        assertEquals(NotificationPreferences(), store.saved)
    }

    @Test fun aNewerChangeReplacesASaveStillOnItsWay() = runTest {
        val store = Store()
        val model = model(store)
        model.load()
        val first = CompletableDeferred<Boolean>()
        store.gate = first
        model.set(NotificationPreferences.Toggle.LIKES, false)
        runCurrent() // the first save is waiting for the network
        store.gate = CompletableDeferred(true)
        model.set(NotificationPreferences.Toggle.COMMENTS, false)
        first.complete(false) // the superseded save fails late: it must not undo anything
        advanceUntilIdle()
        assertEquals(NotificationPreferences(likes = false, comments = false), model.preferences.value)
        assertEquals(NotificationPreferences(likes = false, comments = false), store.saved)
        assertFalse(model.failed.value)
        assertEquals(2, store.saves.size)
    }

    // ---- copy ---------------------------------------------------------------------------

    @Test fun sheetCopy() {
        assertEquals("Notifications", NotificationSettingsCopy.TITLE)
        assertEquals("Notifications are off for HandStrudel.", NotificationSettingsCopy.OFF)
        assertEquals("Open Settings", NotificationSettingsCopy.OPEN_SETTINGS)
        assertEquals("Turn on notifications", NotificationSettingsCopy.TURN_ON)
        assertEquals("Notifications are on", NotificationSettingsCopy.ON)
        assertEquals("Choose which activity sends a notification to this device.", NotificationSettingsCopy.FOOTER)
        assertEquals("Notify me about", NotificationSettingsCopy.SECTION)
        assertEquals("Sign in to get notified about activity on your posts.", NotificationSettingsCopy.SIGNED_OUT)
        assertEquals("Couldn't update notification settings", NotificationSettingsCopy.FAILED_TITLE)
        assertEquals("Check your connection and try again.", NotificationSettingsCopy.FAILED_MESSAGE)
    }

    @Test fun usageAnalyticsFooterIsTheIosTextWithAndroidWords() {
        val ios = "Help improve HandStrudel by sharing counts of app use, first notes, recordings and posts, store visits and " +
            "purchases, invites, replies, daily sounds and opened notifications, plus crash and hang reports. Crash reports " +
            "include the app and iOS version, the iPhone model and where in the app the problem happened. We don't send audio, " +
            "camera or gesture data, custom scale names, or account or device IDs. You can turn this off at any time."
        assertEquals(ios.replace("the app and iOS version, the iPhone model", "the app and Android version, the device model"), USAGE_ANALYTICS_FOOTER)
    }
}
