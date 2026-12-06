package com.handstrudel.app

import android.content.Context
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import com.handstrudel.BuildConfig
import com.handstrudel.app.launch.AiLaunch
import com.handstrudel.app.launch.DiscoveryLaunch
import com.handstrudel.app.launch.GrowthLaunch
import com.handstrudel.app.launch.InstrumentsLaunch
import com.handstrudel.app.launch.PlatformLaunch
import com.handstrudel.app.launch.RemoteLaunch
import com.handstrudel.app.launch.SharingLaunch
import com.handstrudel.app.launch.StageLaunch
import com.handstrudel.app.launch.StoreLaunch
import com.handstrudel.capture.CaptureController
import com.handstrudel.capture.CaptureControllerImpl
import com.handstrudel.engine.HandStrudelEngine
import com.handstrudel.engine.StudioEngine
import com.handstrudel.social.AuthSession
import com.handstrudel.social.SignedOutAuthSession
import com.handstrudel.store.StoreGate
import com.handstrudel.store.StoreManager

/**
 * The composition root's service bag. Owner: shell. Created once in
 * `MainActivity` and provided through [LocalAppServices]. Each field has one
 * owning workstream that supplies the real implementation:
 *
 * prefs/analytics/reviewPrompt → shell, engine → engine, store → store,
 * auth → social, capture → capture.
 */
class AppServices(
    val prefs: AppPrefs,
    val analytics: AppAnalytics,
    val engine: StudioEngine,
    val store: StoreGate,
    val auth: AuthSession,
    val capture: CaptureController,
    val reviewPrompt: ReviewPrompt,
) {
    companion object {
        /**
         * Called once per process by `HandStrudelApplication` (services outlive the activity).
         * Shell's prefs/analytics/review prompt are real; at integration (3.8 step 2) each
         * other WS's constructor replaces its stub here; keep one line per service.
         *
         * 1.0.2 and 1.0.3: this file is frozen and [AppServices] gets no new fields. A workstream
         * that must start something at launch does it in its own file under `app/launch/`.
         */
        fun create(context: Context): AppServices {
            val app = context.applicationContext
            val prefsStore = SharedPrefsStore(app)
            val prefs = StoreBackedAppPrefs(prefsStore)
            val auth: AuthSession =                                        // social
                com.handstrudel.social.SocialServices.getOrNull(app)?.auth ?: SignedOutAuthSession()
            val store: StoreGate = StoreManager.create(app)                // store
            store.bind(auth.userId)
            val analytics = DefaultAppAnalytics.create(prefs, prefsStore)   // shell; 1.0.2: platform
            val engine: StudioEngine = HandStrudelEngine(app)            // engine
            engine.onFirstNote = { analytics.record(AppAnalyticsEvent.FIRST_NOTE) }
            val reviewPrompt = PlayReviewPrompt(prefs, BuildConfig.VERSION_NAME) // shell
            val capture: CaptureController =                                  // capture
                CaptureControllerImpl(app, prefs, engine, store, auth, analytics, reviewPrompt)
            return AppServices(
                prefs = prefs,
                analytics = analytics,
                engine = engine,
                store = store,
                auth = auth,
                capture = capture,
                reviewPrompt = reviewPrompt,
            ).also { services ->
                // 1.0.2 launch hooks, one file per workstream. Platform first: it installs the
                // funnel recorder the others may already use.
                PlatformLaunch.start(app, services)
                StoreLaunch.start(app, services)
                StageLaunch.start(app, services)
                DiscoveryLaunch.start(app, services)
                GrowthLaunch.start(app, services)
                // 1.0.3 launch hooks (docs/android-1.0.3-parity.md 3.9). Instruments first: the
                // bundled library is installed before the catalogue and My instruments publish.
                InstrumentsLaunch.start(app, services)
                RemoteLaunch.start(app, services)
                SharingLaunch.start(app, services)
                AiLaunch.start(app, services)
                com.handstrudel.app.launch.AISongLaunch.start(app, services) // 1.0.2 AI songs
            }
        }
    }
}

val LocalAppServices: ProvidableCompositionLocal<AppServices> =
    staticCompositionLocalOf { error("LocalAppServices not provided") }
