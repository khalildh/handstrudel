package com.handstrudel.push

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.handstrudel.BuildConfig

/**
 * The Firebase project this build talks to (1.0.2 #111). There is no `google-services.json`
 * and no google-services Gradle plugin: the four values come from Gradle properties (see
 * docs/android-push-diagnostics.md) and are empty by default.
 *
 * A build without all four can never receive a push, so it does nothing about push at all:
 * Firebase is not initialised, no token is requested, the notification permission is never
 * asked for on behalf of push, and the account menu has no Notifications row.
 */
object PushConfig {
    val isConfigured: Boolean = isConfigured(
        BuildConfig.FIREBASE_PROJECT_ID,
        BuildConfig.FIREBASE_APP_ID,
        BuildConfig.FIREBASE_API_KEY,
        BuildConfig.FIREBASE_SENDER_ID,
    )

    /** All four or nothing: a partly filled configuration is treated as none. */
    fun isConfigured(projectId: String?, appId: String?, apiKey: String?, senderId: String?): Boolean =
        listOf(projectId, appId, apiKey, senderId).none { it.isNullOrBlank() }
}

/** Initialises the default `FirebaseApp` from [PushConfig], once per process. */
object FirebaseBootstrap {
    /**
     * Called from `PlatformLaunch.onApplicationCreate`. The manifest removes Firebase's own
     * init provider, so without this call no Firebase code runs. Returns whether Firebase is
     * ready; never throws.
     */
    fun initIfConfigured(context: Context): Boolean {
        if (!PushConfig.isConfigured) return false
        return try {
            if (FirebaseApp.getApps(context).isEmpty()) {
                FirebaseApp.initializeApp(
                    context,
                    FirebaseOptions.Builder()
                        .setProjectId(BuildConfig.FIREBASE_PROJECT_ID.trim())
                        .setApplicationId(BuildConfig.FIREBASE_APP_ID.trim())
                        .setApiKey(BuildConfig.FIREBASE_API_KEY.trim())
                        .setGcmSenderId(BuildConfig.FIREBASE_SENDER_ID.trim())
                        .build(),
                )
            }
            true
        } catch (_: RuntimeException) {
            // Malformed values (for example an app id of the wrong shape): behave as unconfigured.
            false
        }
    }
}
