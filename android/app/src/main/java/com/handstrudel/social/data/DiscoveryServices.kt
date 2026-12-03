package com.handstrudel.social.data

import android.content.Context
import android.os.SystemClock
import com.handstrudel.app.Funnel
import com.handstrudel.social.SocialServices
import com.handstrudel.social.daily.DailySoundService
import com.handstrudel.social.daily.DailySoundStore
import com.handstrudel.social.sound.SoundService
import com.handstrudel.social.sound.SoundTakeCounts

/**
 * Discovery's process-wide services for 1.0.2: sound pages (#110) and the daily sound (#112).
 * Owner: discovery. iOS keeps these as `SoundTakeCounts.shared` and `DailySoundStore.shared`.
 *
 * Built on [SocialServices] the first time it is asked for, so it is null exactly when social
 * is unconfigured, and every discovery feature then shows nothing.
 */
class DiscoveryServices private constructor(social: SocialServices) {
    val sounds = SoundService(social.rest)
    val takeCounts = SoundTakeCounts(social.scope, sounds::takeCounts)
    val dailyService = DailySoundService(social.rest)
    val daily = DailySoundStore(
        load = dailyService::today,
        elapsedMs = SystemClock::elapsedRealtime,
        onTakePosted = { Funnel.dailyTakePosted() },
        onStreakExtended = { Funnel.streakExtended() },
    )

    companion object {
        @Volatile private var instance: DiscoveryServices? = null

        fun getOrNull(context: Context): DiscoveryServices? {
            val social = SocialServices.getOrNull(context) ?: return null
            return instance ?: synchronized(this) { instance ?: DiscoveryServices(social).also { instance = it } }
        }
    }
}
