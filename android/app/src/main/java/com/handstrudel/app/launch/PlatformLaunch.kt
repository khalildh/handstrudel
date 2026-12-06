package com.handstrudel.app.launch

import android.app.Application
import android.content.Context
import android.content.Intent
import com.handstrudel.app.AppServices
import com.handstrudel.app.Funnel
import com.handstrudel.app.FunnelRecorder
import com.handstrudel.diagnostics.CrashDiagnostics
import com.handstrudel.push.FirebaseBootstrap
import com.handstrudel.push.PlatformServices
import com.handstrudel.push.Push
import com.handstrudel.push.PushConfig
import com.handstrudel.push.PushInstallState

/**
 * Platform's hooks into process start and intents (1.0.2, docs/android-1.0.2-parity.md 3.2 "Launch
 * hooks"). Owner: platform. The three call sites are fixed in files nobody edits after the seams
 * commit (`HandStrudelApplication`, `AppServices`, `MainActivity`).
 */
object PlatformLaunch {
    /**
     * `HandStrudelApplication.onCreate`, before anything else of ours: the crash handler first,
     * so a failure anywhere later in start-up is recorded, then Firebase (a no-op without its
     * four build values). Does not touch `app.services` or `app.navigator`: both are lazy and
     * creating them this early would move the app's whole start-up into `Application.onCreate`.
     */
    fun onApplicationCreate(app: Application) {
        CrashDiagnostics.start(app)
        FirebaseBootstrap.initIfConfigured(app)
        // Read push's small state file on its own thread now, so `start` finds it in memory
        // and does no disk work on the main thread.
        if (PushConfig.isConfigured) PushInstallState.of(app).preload()
    }

    /**
     * End of `AppServices.create`, first of the five launch hooks, so the funnel recorder is in
     * place before the other workstreams' hooks run. [services] is complete; the navigator does
     * not exist yet (push reaches it later, at the moment it asks for the permission).
     */
    fun start(app: Context, services: AppServices) {
        Funnel.recorder = services.analytics as? FunnelRecorder ?: FunnelRecorder.None
        CrashDiagnostics.observeOptIn(services.prefs.appUsageAnalyticsEnabled)
        PlatformServices.start(app, services)
    }

    /**
     * `MainActivity`, once for every intent it routes (launch and `onNewIntent`), before the
     * link in it is opened: a tapped notification is counted as `notification_opened` with its
     * kind. The normal deep-link path then opens the link.
     */
    fun onIntent(intent: Intent?) {
        val kind = notificationKind(intent?.getStringExtra(Push.EXTRA_KIND), intent?.flags ?: 0) ?: return
        Funnel.notificationOpened(kind)
    }

    /**
     * The push kind to count for an intent, or null when it is not a fresh notification tap:
     * no kind extra, or the task was reopened from Recents, which hands the activity the same
     * intent again.
     */
    internal fun notificationKind(kindExtra: String?, flags: Int): String? =
        kindExtra?.takeIf { flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 }
}
