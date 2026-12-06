package com.handstrudel.push

import com.handstrudel.app.launch.PlatformLaunch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The FCM data payload → what is shown and what a tap does (iOS `PushSupport.link`, `PushAppDelegate`). */
class PushNotificationContentTest {
    private val video = "0b6c1f3e-8a3d-4a51-9a39-0d6a3f6d2c11"

    @Test fun aLikeShowsItsTextAndReplacesTheEarlierOneForThatPost() {
        val content = PushNotificationContent.from(
            mapOf(
                "title" to "HandStrudel",
                "body" to "@ana and 2 others liked your post.",
                "kind" to "like",
                "link" to "handstrudel://watch/$video",
                "collapse" to "like-$video",
            ),
        )!!
        assertEquals("HandStrudel", content.title)
        assertEquals("@ana and 2 others liked your post.", content.body)
        assertEquals("like", content.kind)
        assertEquals("like-$video", content.tag)
        assertEquals("com.handstrudel.push.like", content.group)
        assertEquals("handstrudel://watch/$video", content.link)
        assertEquals(PushNotificationContent.Tap(viewUrl = "handstrudel://watch/$video", kind = "like"), content.tap)
    }

    @Test fun aCommentOpensTheComments() {
        val content = PushNotificationContent.from(
            mapOf("title" to "HandStrudel", "body" to "@bo commented: nice", "kind" to "comment", "link" to "handstrudel://comments/$video"),
        )!!
        assertEquals("handstrudel://comments/$video", content.tap.viewUrl)
        assertEquals("comment", content.tap.kind)
        assertNull("no collapse id: every comment is its own notification", content.tag)
        assertEquals("com.handstrudel.push.comment", content.group)
    }

    @Test fun notificationsOfOneKindShareAGroup() {
        val one = PushNotificationContent.from(mapOf("title" to "New play-along", "body" to "a", "kind" to "remix"))!!
        val two = PushNotificationContent.from(mapOf("title" to "New play-along", "body" to "b", "kind" to "remix"))!!
        val other = PushNotificationContent.from(mapOf("title" to "New take", "body" to "c", "kind" to "take_reply"))!!
        assertEquals(one.group, two.group)
        assertFalse(one.group == other.group)
    }

    @Test fun aLinkTheAppDoesNotRouteIsIgnoredAndTheTapOpensTheApp() {
        val links = listOf(
            "https://example.com/watch?v=$video",
            "handstrudel://watch/not-a-uuid",
            "handstrudel://invite/ABCDEF",
            "javascript:alert(1)",
            "",
        )
        for (link in links) {
            val content = PushNotificationContent.from(mapOf("title" to "t", "body" to "b", "kind" to "like", "link" to link))!!
            assertNull(link, content.link)
            assertNull("launcher intent", content.tap.viewUrl)
            assertEquals("the kind still rides along", "like", content.tap.kind)
        }
        val none = PushNotificationContent.from(mapOf("title" to "t", "body" to "b", "kind" to "challenge"))!!
        assertNull(none.tap.viewUrl)
        assertEquals("challenge", none.tap.kind)
    }

    @Test fun aiSongPushesShowTheServersTextAndOpenTheLibrary() {
        // docs/ai-songs.md section 0 and Appendix A (`push_ready`, `push_failed`).
        val ready = PushNotificationContent.from(
            mapOf(
                "kind" to "ai_song_ready",
                "title" to "Your AI song is ready",
                "body" to "Tap to listen to the versions made from your take.",
                "link" to "handstrudel://ai-songs",
            ),
        )!!
        assertEquals("Your AI song is ready", ready.title)
        assertEquals("Tap to listen to the versions made from your take.", ready.body)
        assertEquals("handstrudel://ai-songs", ready.link)
        assertEquals(PushNotificationContent.Tap(viewUrl = "handstrudel://ai-songs", kind = "ai_song_ready"), ready.tap)

        val failed = PushNotificationContent.from(
            mapOf(
                "kind" to "ai_song_failed",
                "title" to "Your AI song didn't work",
                "body" to "Tap to see what happened.",
                "link" to "handstrudel://ai-songs",
            ),
        )!!
        assertEquals("Your AI song didn't work", failed.title)
        assertEquals("Tap to see what happened.", failed.body)
        assertEquals("handstrudel://ai-songs", failed.tap.viewUrl)
        assertEquals("ai_song_failed", failed.tap.kind)

        for (near in listOf("handstrudel://ai-songs/x", "handstrudel://ai-songs?id=1", "handstrudel://AI-SONGS")) {
            val content = PushNotificationContent.from(mapOf("title" to "t", "body" to "b", "kind" to "ai_song_ready", "link" to near))!!
            assertNull(near, content.link)
            assertNull(near, content.tap.viewUrl)
        }
    }

    @Test fun theWebFormOfAPostLinkIsRoutedToo() {
        val content = PushNotificationContent.from(
            mapOf("title" to "t", "body" to "b", "kind" to "following_post", "link" to "https://handstrudel.com/watch?v=$video"),
        )!!
        assertEquals("https://handstrudel.com/watch?v=$video", content.tap.viewUrl)
    }

    @Test fun missingFieldsFallBack() {
        val content = PushNotificationContent.from(mapOf("body" to "Something happened"))!!
        assertEquals("HandStrudel", content.title)
        assertEquals("other", content.kind)
        assertEquals("other", content.tap.kind)
        assertNull(content.tag)
        val blankCollapse = PushNotificationContent.from(mapOf("title" to "t", "body" to "b", "kind" to "like", "collapse" to " "))!!
        assertNull(blankCollapse.tag)
    }

    @Test fun aMessageWithNothingToShowIsDropped() {
        assertNull(PushNotificationContent.from(emptyMap()))
        assertNull(PushNotificationContent.from(mapOf("kind" to "like", "link" to "handstrudel://watch/$video")))
        assertNull(PushNotificationContent.from(mapOf("title" to " ", "body" to "")))
    }

    @Test fun channelTextIsWhatAndroidSettingsShow() {
        assertEquals("activity", PushNotifications.CHANNEL_ID)
        assertEquals("Activity", PushNotifications.CHANNEL_NAME)
        assertEquals("Play-alongs, replies, likes, comments, new posts and challenges", PushNotifications.CHANNEL_DESCRIPTION)
        assertEquals("handstrudel.push.kind", Push.EXTRA_KIND)
    }

    @Test fun theChannelShowsABannerLikeIos() {
        // iOS presents banner, list and sound for every push, in the foreground too. On Android
        // only a high-importance channel shows a heads-up banner, and the app cannot raise the
        // importance of a channel that already exists on a device.
        assertEquals(android.app.NotificationManager.IMPORTANCE_HIGH, PushNotifications.CHANNEL_IMPORTANCE)
        assertEquals(4, PushNotifications.CHANNEL_IMPORTANCE)
    }

    @Test fun onlyAFreshNotificationTapIsCounted() {
        val launchedFromHistory = 0x00100000 // Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
        val newTask = 0x10000000
        assertEquals("like", PlatformLaunch.notificationKind("like", newTask))
        assertEquals("giveaway", PlatformLaunch.notificationKind("giveaway", 0))
        assertNull("an ordinary launch or link", PlatformLaunch.notificationKind(null, newTask))
        assertNull("the task reopened from Recents", PlatformLaunch.notificationKind("like", newTask or launchedFromHistory))
        assertTrue(PlatformLaunch.notificationKind("", 0) != null)
    }
}
