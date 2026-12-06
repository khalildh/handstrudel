package com.handstrudel.push

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.handstrudel.R
import com.handstrudel.aisong.AISongLink
import com.handstrudel.social.model.PerformanceLink
import com.handstrudel.ui.MainActivity

/**
 * What a push shows and where a tap on it goes, from the FCM `data` payload that `send-push`
 * builds (`supabase/functions/_shared/fcm.ts`): `title`, `body`, `kind`, and optionally `link`
 * and `collapse`. Pure, so the rules are unit tested (iOS `PushSupport.link`).
 */
data class PushNotificationContent(
    val title: String,
    val body: String,
    /** The push type (`remix`, `like`, …) as sent; `other` when the payload has none. */
    val kind: String,
    /** The in-app link, only when it is one the app routes; otherwise a tap just opens the app. */
    val link: String?,
    /** Notifications with the same tag replace each other (likes on one post). */
    val tag: String?,
) {
    /** Notifications of one kind are shown together (iOS `thread-id`). */
    val group: String get() = GROUP_PREFIX + kind

    /** The tap: the link through the normal deep-link path when there is one, else the launcher intent. */
    val tap: Tap get() = Tap(viewUrl = link, kind = kind)

    /** [viewUrl] non-null: `ACTION_VIEW` with that data. Null: the plain launcher intent. [kind] rides along as an extra. */
    data class Tap(val viewUrl: String?, val kind: String)

    companion object {
        const val DEFAULT_TITLE = "HandStrudel"
        const val UNKNOWN_KIND = "other"
        const val GROUP_PREFIX = "com.handstrudel.push."

        /** Null when there is nothing to show (no title and no body). */
        fun from(data: Map<String, String>): PushNotificationContent? {
            val title = data["title"]?.trim().orEmpty()
            val body = data["body"]?.trim().orEmpty()
            if (title.isEmpty() && body.isEmpty()) return null
            return PushNotificationContent(
                title = title.ifEmpty { DEFAULT_TITLE },
                body = body,
                kind = data["kind"]?.trim().orEmpty().ifEmpty { UNKNOWN_KIND },
                link = data["link"]?.takeIf { PerformanceLink.parse(it) != null || AISongLink.isLink(it) },
                tag = data["collapse"]?.trim()?.ifEmpty { null },
            )
        }
    }
}

/** Posts a [PushNotificationContent] as a system notification. */
object PushNotifications {
    /** The one channel pushes use. Its name and description appear in Android's settings. */
    const val CHANNEL_ID = "activity"
    const val CHANNEL_NAME = "Activity"
    const val CHANNEL_DESCRIPTION = "Play-alongs, replies, likes, comments, new posts and challenges"

    /**
     * High: a sound and a heads-up banner, which is what iOS shows for every push, with the
     * app open too (`willPresent` answers banner, list and sound). Once the channel exists on a
     * device only the user can change this, so it must be right in the first release with push.
     */
    const val CHANNEL_IMPORTANCE = NotificationManager.IMPORTANCE_HIGH

    /**
     * Creates the channel if it is not there. Called when push starts (`PlatformServices.start`),
     * so the system's notification settings list it before the first push, and before each post.
     */
    fun ensureChannel(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, CHANNEL_NAME, CHANNEL_IMPORTANCE).apply {
                description = CHANNEL_DESCRIPTION
            },
        )
    }

    /**
     * Shows [content]. [uniqueId] tells apart notifications that do not replace each other
     * (the FCM message id). Does nothing when notifications are off for the app.
     */
    @SuppressLint("MissingPermission") // Checked through areNotificationsEnabled, and guarded below.
    fun show(context: Context, content: PushNotificationContent, uniqueId: String?) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        ensureChannel(context)
        val id = if (content.tag != null) 0 else (uniqueId ?: System.nanoTime().toString()).hashCode()
        val requestCode = (content.tag ?: uniqueId ?: System.nanoTime().toString()).hashCode()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_handstrudel)
            .setContentTitle(content.title)
            .setContentText(content.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.body))
            .setGroup(content.group)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            // The channel decides on every supported Android version; kept in step with it.
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent(context, content.tap, requestCode))
            .build()
        try {
            manager.notify(content.tag, id, notification)
            manager.notify(content.group, SUMMARY_ID, summary(context, content))
        } catch (_: SecurityException) {
            // The permission was revoked between the check and the post.
        }
    }

    /** The real intent for a [PushNotificationContent.Tap]. `MainActivity` is `singleTop` and routes it. */
    fun intent(context: Context, tap: PushNotificationContent.Tap): Intent {
        val intent = if (tap.viewUrl != null) {
            Intent(Intent.ACTION_VIEW, Uri.parse(tap.viewUrl), context, MainActivity::class.java)
        } else {
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(context, MainActivity::class.java)
        }
        return intent
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(Push.EXTRA_KIND, tap.kind)
    }

    private fun pendingIntent(context: Context, tap: PushNotificationContent.Tap, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context, requestCode, intent(context, tap),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /**
     * Android shows notifications of one group together only when the group has a summary.
     * It opens the app without a link and is not counted as an opened notification.
     */
    private fun summary(context: Context, content: PushNotificationContent): Notification {
        val open = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_handstrudel)
            .setContentTitle(content.title)
            .setContentText(content.body)
            .setGroup(content.group)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(context, content.group.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
            )
            .build()
    }

    /** The id of a group's summary; its tag is the group. */
    internal const val SUMMARY_ID = 1
}
