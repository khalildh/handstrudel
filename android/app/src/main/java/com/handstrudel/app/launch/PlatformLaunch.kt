package com.handstrudel.app.launch

import android.app.Application
import android.content.Context
import android.content.Intent
import com.handstrudel.app.AppServices

/**
 * Platform's hooks into process start and intents (1.0.2, docs/android-1.0.2-parity.md 3.2 "Launch
 * hooks"). Owner: platform. The three call sites are fixed in files nobody edits after the seams
 * commit (`HandStrudelApplication`, `AppServices`, `MainActivity`); platform fills the bodies here.
 * Stubs: nothing happens.
 */
object PlatformLaunch {
    /**
     * `HandStrudelApplication.onCreate`, before anything else of ours. For the crash handler
     * (`CrashDiagnostics.start`) and `FirebaseBootstrap.initIfConfigured`. Do not touch
     * `app.services` or `app.navigator` here: both are lazy and creating them this early would
     * move the app's whole start-up into `Application.onCreate`.
     */
    fun onApplicationCreate(app: Application) = Unit

    /**
     * End of `AppServices.create`, first of the five launch hooks. For `Funnel.recorder` and,
     * when `PushConfig.isConfigured`, `Push.registrar`. [services] is complete; the navigator does
     * not exist yet (reach it later through `(app as HandStrudelApplication).navigator` from
     * inside a callback, never during this call).
     */
    fun start(app: Context, services: AppServices) = Unit

    /**
     * `MainActivity`, once for every intent it routes (launch and `onNewIntent`), before the
     * link in it is opened. For `Push.EXTRA_KIND` → `Funnel.notificationOpened(kind)`.
     */
    fun onIntent(intent: Intent?) = Unit
}
