package com.handstrudel.ui.slots

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.handstrudel.models.SoundSetup
import com.handstrudel.ui.social.daily.DailyRootEffects
import com.handstrudel.ui.social.daily.DailySoundCard as DailySoundCardView
import com.handstrudel.ui.social.daily.DailyStreakStrip as DailyStreakStripView
import com.handstrudel.ui.social.daily.DailyTakeHint as DailyTakeHintView

/**
 * Places in other owners' screens where discovery's 1.0.2 features appear (seam S2,
 * docs/android-1.0.2-parity.md 3.2). Owner: discovery, which fills the bodies by delegating to
 * its own files. The signatures are frozen: the callers are already in place and must not move.
 *
 * Every slot renders nothing when it has nothing to show, reads what it needs from
 * `LocalAppServices` / `LocalAppNavigator` / discovery's own holder, and never throws.
 * The bodies live in `ui/social/daily/`; with social unconfigured every one is empty.
 */
object DiscoverySlots {
    /**
     * Music home, directly under the title block (`ui/studio/home/MusicHome.kt`, after the
     * "Play music with a gesture or a touch." line; iOS `StartOverlayView`). Caller: stage's file.
     */
    @Composable
    fun DailySoundCard(modifier: Modifier = Modifier) {
        DailySoundCardView(modifier)
    }

    /**
     * Profile header, under the stats (`ui/social/account/CreatorProfileHeader.kt`, used by the
     * own and the public profile; iOS `stats.dailyStreakStrip(username:)`). Caller: growth's file.
     */
    @Composable
    fun DailyStreakStrip(username: String?, modifier: Modifier = Modifier) {
        DailyStreakStripView(username, modifier)
    }

    /**
     * Post composer, under the "Share playable preset" caption (iOS `DailyTakeHint`).
     * [sharesPreset] is the toggle's value. Caller: stage's `PostComposerSheet.kt`.
     */
    @Composable
    fun DailyTakeHint(setup: SoundSetup?, sharesPreset: Boolean, modifier: Modifier = Modifier) {
        DailyTakeHintView(setup, sharesPreset, modifier)
    }

    /**
     * Root of `HandStrudelApp`, composed for the whole life of the UI: the daily refresh on
     * account change, and the streak theme loan. (The refresh after a published post does not
     * wait for the UI: `DiscoveryLaunch.start` runs it for the life of the process.)
     */
    @Composable
    fun RootEffects() {
        DailyRootEffects()
    }
}
