package com.handstrudel.ui.slots

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.handstrudel.models.SoundSetup

/**
 * Places in other owners' screens where discovery's 1.0.2 features appear (seam S2,
 * docs/android-1.0.2-parity.md 3.2). Owner: discovery, which fills the bodies by delegating to
 * its own files. The signatures are frozen: the callers are already in place and must not move.
 *
 * Every slot renders nothing when it has nothing to show, reads what it needs from
 * `LocalAppServices` / `LocalAppNavigator` / discovery's own holder, and never throws.
 * Stubs: all empty, so the app looks like 1.0.1.
 */
object DiscoverySlots {
    /**
     * Music home, directly under the title block (`ui/studio/home/MusicHome.kt`, after the
     * "Play music with a gesture or a touch." line; iOS `StartOverlayView`). Caller: stage's file.
     */
    @Composable
    fun DailySoundCard(modifier: Modifier = Modifier) {
    }

    /**
     * Profile header, under the stats (`ui/social/account/CreatorProfileHeader.kt`, used by the
     * own and the public profile; iOS `stats.dailyStreakStrip(username:)`). Caller: growth's file.
     */
    @Composable
    fun DailyStreakStrip(username: String?, modifier: Modifier = Modifier) {
    }

    /**
     * Post composer, under the "Share playable preset" caption (iOS `DailyTakeHint`).
     * [sharesPreset] is the toggle's value. Caller: stage's `PostComposerSheet.kt`.
     */
    @Composable
    fun DailyTakeHint(setup: SoundSetup?, sharesPreset: Boolean, modifier: Modifier = Modifier) {
    }

    /**
     * Root of `HandStrudelApp`, composed for the whole life of the UI: the daily refresh on
     * account change and after a post, and the streak theme loan.
     */
    @Composable
    fun RootEffects() {
    }
}
