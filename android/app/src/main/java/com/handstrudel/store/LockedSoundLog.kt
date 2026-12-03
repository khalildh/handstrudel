package com.handstrudel.store

import com.handstrudel.app.AppAnalytics
import com.handstrudel.app.AppAnalyticsEvent

/**
 * The two usage events of a locked posted sound (1.0.2 #105; iOS `ContentView.offerUnlock` and
 * `resumeUnlockedSound` call `AppAnalytics.shared.record` directly). Both are plain counters
 * sent through `record_app_usage_event`, without a detail, and only while Usage Analytics is on:
 * the opt-in lives in [AppAnalytics]. There is no table of its own for these.
 */
interface LockedSoundLog {
    /** `locked_sound_tapped`: a Pro sound was opened from a post by someone who has not unlocked it. */
    fun tapped()

    /** `locked_sound_unlocked`: that sound was unlocked (a purchase or a restore) from its unlock screen. */
    fun unlocked()

    companion object {
        fun of(analytics: AppAnalytics): LockedSoundLog = object : LockedSoundLog {
            override fun tapped() = analytics.record(AppAnalyticsEvent.LOCKED_SOUND_TAPPED)
            override fun unlocked() = analytics.record(AppAnalyticsEvent.LOCKED_SOUND_UNLOCKED)
        }
    }
}
