package com.handstrudel.push

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.handstrudel.app.DeepLinkRouter
import com.handstrudel.app.DefaultAppAnalytics
import com.handstrudel.app.SharedPrefsStore
import com.handstrudel.app.StoreBackedAppPrefs
import com.handstrudel.app.launch.PlatformLaunch
import com.handstrudel.diagnostics.CrashDiagnostics
import com.handstrudel.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The parts of push and diagnostics that only exist on a device: the real `Intent` behind a
 * notification tap, the notification channel, what is posted to the system, and the preferences
 * file the crash handler reads the Usage Analytics switch from. The rules themselves are covered
 * by the JVM tests (`PushNotificationContentTest`, `FcmPushRegistrarTest`, `CrashDiagnosticsTest`).
 *
 * No Firebase project is needed: nothing here talks to FCM.
 *
 * Run: ./gradlew :app:connectedDebugAndroidTest
 *
 * TODO(store): add `androidTestImplementation("androidx.compose.ui:ui-test-junit4")` and
 * `debugImplementation("androidx.compose.ui:ui-test-manifest")` to `android/app/build.gradle.kts`,
 * so the Notifications sheet (`ui/settings/NotificationSettingsScreen.kt`) can get a UI test
 * here. Without a Compose test dependency it has none.
 */
@RunWith(AndroidJUnit4::class)
class PushNotificationsInstrumentedTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager: NotificationManager = context.getSystemService(NotificationManager::class.java)
    private val video = "0b6c1f3e-8a3d-4a51-9a39-0d6a3f6d2c11"

    private val like = PushNotificationContent.from(
        mapOf(
            "title" to "HandStrudel",
            "body" to "@ana liked your post.",
            "kind" to "like",
            "link" to "handstrudel://watch/$video",
            "collapse" to "like-$video",
        ),
    )!!

    @After fun removeWhatWasPosted() {
        manager.cancel(like.tag, 0)
        manager.cancel(like.group, SUMMARY_ID)
    }

    // ---- the tap ------------------------------------------------------------------------

    @Test fun aTapWithALinkIsAViewIntentForTheActivityThatRoutesLinks() {
        val intent = PushNotifications.intent(context, like.tap)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(Uri.parse("handstrudel://watch/$video"), intent.data)
        assertEquals(ComponentName(context, MainActivity::class.java), intent.component)
        assertEquals("like", intent.getStringExtra(Push.EXTRA_KIND))
        assertTrue("from a service: a new task", intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue("the running activity gets it", intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        // What `MainActivity.handleDeepLink` does with it: count the tap, then open the link.
        assertEquals("like", PlatformLaunch.notificationKind(intent.getStringExtra(Push.EXTRA_KIND), intent.flags))
        assertEquals("handstrudel://watch/$video", DeepLinkRouter.urlFrom(intent))
    }

    @Test fun aTapWithoutALinkIsTheLauncherIntentWithTheKind() {
        val intent = PushNotifications.intent(context, PushNotificationContent.Tap(viewUrl = null, kind = "challenge"))
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertNull(intent.data)
        assertEquals(ComponentName(context, MainActivity::class.java), intent.component)
        assertEquals("challenge", intent.getStringExtra(Push.EXTRA_KIND))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNull("nothing to route", DeepLinkRouter.urlFrom(intent))
        assertEquals("challenge", PlatformLaunch.notificationKind(intent.getStringExtra(Push.EXTRA_KIND), intent.flags))
    }

    // ---- the channel --------------------------------------------------------------------

    @Test fun theChannelExistsBeforeAnyPushArrives() {
        val existed = manager.getNotificationChannel(PushNotifications.CHANNEL_ID) != null
        PushNotifications.ensureChannel(context)
        val channel = manager.getNotificationChannel(PushNotifications.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(PushNotifications.CHANNEL_NAME, channel.name.toString())
        assertEquals(PushNotifications.CHANNEL_DESCRIPTION, channel.description)
        // On an install that had the channel already, the user's own setting stands.
        if (!existed) assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
        PushNotifications.ensureChannel(context) // a second call changes nothing
        assertEquals(channel.importance, manager.getNotificationChannel(PushNotifications.CHANNEL_ID).importance)
    }

    // ---- posting ------------------------------------------------------------------------

    @Test fun aPushIsPostedWithItsTagGroupAndSummaryAndALaterOneReplacesIt() {
        allowNotifications()
        PushNotifications.show(context, like, "message-1")
        val first = posted { it.size == 2 }
        val child = first.single { it.tag == like.tag }
        assertEquals("a tagged notification always uses id 0, so the next one replaces it", 0, child.id)
        assertEquals(PushNotifications.CHANNEL_ID, child.notification.channelId)
        assertEquals(like.group, child.notification.group)
        assertEquals("HandStrudel", child.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("@ana liked your post.", child.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertNotNull("a tap goes somewhere", child.notification.contentIntent)
        assertTrue(child.notification.flags and Notification.FLAG_AUTO_CANCEL != 0)
        assertFalse(child.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0)

        val summary = first.single { it.tag == like.group }
        assertEquals(SUMMARY_ID, summary.id)
        assertTrue(summary.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0)
        assertEquals(like.group, summary.notification.group)

        // A second like on the same post: still one notification for it, with the new text.
        PushNotifications.show(context, like.copy(body = "@ana and 1 other liked your post."), "message-2")
        val second = posted { all ->
            all.size == 2 && all.any { it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == "@ana and 1 other liked your post." }
        }
        assertEquals(1, second.count { it.tag == like.tag })
    }

    /** This app's notifications in [like]'s group, once [ready] accepts them (posting is asynchronous). */
    private fun posted(ready: (List<StatusBarNotification>) -> Boolean): List<StatusBarNotification> {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        var current: List<StatusBarNotification>
        do {
            current = manager.activeNotifications.filter { it.notification.group == like.group }
            if (ready(current)) return current
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("the notifications did not appear: ${current.map { "${it.tag}#${it.id}" }}")
    }

    /** Android 13+: grant the runtime permission the way a test may. Skips where notifications stay off. */
    private fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        assumeTrue("notifications are off for the app on this device", NotificationManagerCompat.from(context).areNotificationsEnabled())
    }

    // ---- the opt-in the crash handler reads -----------------------------------------------

    @Test fun diagnosticsReadTheUsageAnalyticsSwitchFromTheAppsOwnPreferencesFile() {
        // `AppServices` builds the app's preferences on `SharedPrefsStore(app)`; diagnostics
        // read the same file before `AppServices` exists.
        val file = context.getSharedPreferences("app", Context.MODE_PRIVATE)
        val before = file.getString(DefaultAppAnalytics.OPT_IN_KEY, null)
        try {
            val prefs = StoreBackedAppPrefs(SharedPrefsStore(context))
            prefs.setAppUsageAnalyticsEnabled(true)
            assertEquals("true", file.getString("appUsageAnalyticsEnabled", null))
            assertTrue(CrashDiagnostics.optedIn(SharedPrefsStore(context)))
            prefs.setAppUsageAnalyticsEnabled(false)
            assertFalse(CrashDiagnostics.optedIn(SharedPrefsStore(context)))
        } finally {
            file.edit().apply { if (before == null) remove(DefaultAppAnalytics.OPT_IN_KEY) else putString(DefaultAppAnalytics.OPT_IN_KEY, before) }.commit()
        }
    }

    private companion object {
        const val SUMMARY_ID = PushNotifications.SUMMARY_ID
    }
}
