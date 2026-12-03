package com.handstrudel.social.data

import android.content.Context
import android.os.SystemClock
import com.handstrudel.app.Funnel
import com.handstrudel.app.SharedPrefsStore
import com.handstrudel.capture.PostEvents
import com.handstrudel.social.SocialServices
import com.handstrudel.social.daily.DailySoundService
import com.handstrudel.social.daily.DailySoundStore
import com.handstrudel.social.daily.StreakThemeLoanMemory
import com.handstrudel.social.daily.refreshDailyAfterPosts
import com.handstrudel.social.sound.SoundService
import com.handstrudel.social.sound.SoundTakeCounts
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Discovery's process-wide services for 1.0.2: sound pages (#110) and the daily sound (#112).
 * Owner: discovery. iOS keeps these as `SoundTakeCounts.shared` and `DailySoundStore.shared`.
 *
 * Built on [SocialServices] the first time it is asked for, so it is null exactly when social
 * is unconfigured, and every discovery feature then shows nothing.
 */
class DiscoveryServices private constructor(private val social: SocialServices, context: Context) {
    val sounds = SoundService(social.rest)
    val takeCounts = SoundTakeCounts(social.scope, sounds::takeCounts)
    val dailyService = DailySoundService(social.rest)
    val daily = DailySoundStore(
        load = dailyService::today,
        elapsedMs = SystemClock::elapsedRealtime,
        onTakePosted = { Funnel.dailyTakePosted() },
        onStreakExtended = { Funnel.streakExtended() },
    )

    /**
     * Which hand theme the streak loan lends and until when, under discovery's own keys
     * (`dailyStreakLentTheme…`) in the app's preferences file.
     */
    val loanMemory = StreakThemeLoanMemory(SharedPrefsStore(context))

    /**
     * True once the saved session was restored (or found missing). Until then a null user id
     * does not mean "signed out", and the daily sound waits rather than load for nobody.
     */
    val authInitialized: StateFlow<Boolean> = social.auth.initialized

    private val started = AtomicBoolean(false)

    /**
     * What runs for the life of the process, started once from `DiscoveryLaunch.start`: reading
     * the streak again after each published post (seam S5). `PostEvents.published` has no
     * replay, and a post can finish publishing while no screen is up, so this cannot wait for
     * the UI. Nothing is loaded here until a post is published.
     */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        social.scope.refreshDailyAfterPosts(PostEvents.published, daily) { social.auth.userId.value }
    }

    companion object {
        @Volatile private var instance: DiscoveryServices? = null

        fun getOrNull(context: Context): DiscoveryServices? {
            val social = SocialServices.getOrNull(context) ?: return null
            return instance ?: synchronized(this) {
                instance ?: DiscoveryServices(social, context.applicationContext).also { instance = it }
            }
        }
    }
}
