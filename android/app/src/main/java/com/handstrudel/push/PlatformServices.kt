package com.handstrudel.push

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.messaging.FirebaseMessaging
import com.handstrudel.app.AppServices
import com.handstrudel.app.HandStrudelApplication
import com.handstrudel.social.SocialServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Platform's long-lived objects (1.0.2: `AppServices` and `SocialServices` get no new fields).
 * Built once by `PlatformLaunch.start`, and only when both Firebase and the social backend are
 * configured; otherwise [current] stays null and push does nothing anywhere.
 */
class PlatformServices private constructor(
    val push: FcmPushRegistrar,
    val notificationPreferences: NotificationPreferencesService,
) {
    companion object {
        @Volatile var current: PlatformServices? = null
            private set

        /**
         * End of `AppServices.create`. Installs the real `Push.registrar` and tells it about a
         * session that was restored before this hook ran.
         */
        fun start(app: Context, services: AppServices) {
            if (current != null || !PushConfig.isConfigured) return
            val social = SocialServices.current ?: return
            // Now, not at the first push: the channel is then listed in the system's notification
            // settings (where the sheet's "Open Settings" leads) before anything has arrived.
            PushNotifications.ensureChannel(app)
            val registrar = FcmPushRegistrar(
                tokens = FirebaseTokenSource,
                backend = SupabasePushBackend(social.rest),
                // Per-install flags, kept out of the phone's backup (not the app's preferences file).
                flags = PushInstallState.of(app),
                system = AndroidPushSystem(app),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            )
            current = PlatformServices(registrar, NotificationPreferencesService(social.rest) { social.auth.userId.value })
            Push.registrar = registrar
            registrar.accountChanged(services.auth.userId.value)
        }
    }
}

/** The FCM registration token. Fetching it is what makes Firebase create one (auto-init is off). */
internal object FirebaseTokenSource : PushTokenSource {
    override suspend fun token(): String = suspendCancellableCoroutine { continuation ->
        // Throws when Firebase is not initialised; the registrar treats that as "no token".
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (!continuation.isActive) return@addOnCompleteListener
            val token = if (task.isSuccessful) task.result else null
            if (!token.isNullOrBlank()) continuation.resume(token)
            else continuation.resumeWithException(task.exception ?: IllegalStateException("No FCM token"))
        }
    }
}

internal class AndroidPushSystem(private val app: Context) : PushSystem {
    override val needsRuntimePermission: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /** Off when the app's notifications are off, or the one channel we post to is blocked. */
    override fun notificationsEnabled(): Boolean {
        val manager = NotificationManagerCompat.from(app)
        if (!manager.areNotificationsEnabled()) return false
        return manager.getNotificationChannel(PushNotifications.CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /**
     * Through the navigator, which owns the activity's permission launcher. Fetched at the
     * moment of asking: it does not exist yet while `AppServices.create` runs. The navigator
     * answers on the main thread, where this runs too.
     */
    override fun requestPermission(onResult: (PushPermissionAnswer) -> Unit) {
        val ask = Runnable {
            val navigator = (app.applicationContext as? HandStrudelApplication)?.navigator
            if (navigator == null) {
                onResult(PushPermissionAnswer.NOT_SHOWN)
            } else {
                PushPermissionAnswer.request({ navigator.requestPermission(Manifest.permission.POST_NOTIFICATIONS, it) }, onResult)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) ask.run() else Handler(Looper.getMainLooper()).post(ask)
    }

    /**
     * From the importance the system gives this process: "foreground" is an activity the user
     * is interacting with, "visible" one that shows behind something else (a share sheet,
     * another dialog). Everything else, a foreground service without a visible activity
     * included, is off screen.
     */
    override fun appOnScreen(): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
            state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }
}
