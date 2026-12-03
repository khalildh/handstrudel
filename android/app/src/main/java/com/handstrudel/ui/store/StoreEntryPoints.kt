package com.handstrudel.ui.store

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import com.handstrudel.ui.nav.DefaultAppNavigator

/**
 * The store screens other workstreams may show (1.0.2 seam S4, iOS `Views/PaywallOverlay.swift`).
 * Owner: store. The signatures are frozen. Each one is the store screen ([StoreScreen]) opened
 * with a different [StorePresentation]; it reads the store from `LocalAppServices`.
 *
 * Nobody outside store opens a paywall for a posted sound directly: a locked sound is always
 * started through the navigator, which makes the offer ([LockedSoundPaywallHost]).
 */
object StoreEntryPoints {
    /**
     * iOS `proPaywall(title:detail:)`: the store opened from a locked music item.
     *
     * TODO(stage): the Instrument, Scale and Chord Progression pickers on Music home
     * (`ui/studio/pickers/Pickers.kt`) should open this, as iOS `StartOverlayView` does with
     * `proPaywall(storeManager:)`. Today they go through `rememberPaywallHost()` to
     * `PaywallSheet(packId)`, which is the control sheet's `upgradeSheet(packId:)`: the same
     * screen with another detail line ("This is part of Pro: …").
     */
    @Composable
    fun ProPaywall(
        title: String = "Unlock every sound",
        detail: String = "Every instrument, scale, and chord progression is yours with Pro.",
        onDismiss: () -> Unit,
    ) {
        Show(StorePresentation.proPaywall(title, detail), onDismiss)
    }

    /**
     * iOS `upgradeSheet(packId:)`: the store opened from any locked item, featuring the plan that
     * unlocks it. Without a pack id (an item that is not locked) it is the plain store.
     */
    @Composable
    fun UpgradeSheet(packId: String?, onDismiss: () -> Unit) {
        Show(packId?.let(StorePresentation::upgrade) ?: StorePresentation(), onDismiss)
    }

    /**
     * Root of `HandStrudelApp`: shows the unlock screen for `navigator.lockedSound` (title and
     * detail from the offer) and calls `navigator.onLockedSoundDismissed()` when it closes,
     * however it closes: Done, a swipe, or by itself once Pro is unlocked.
     */
    @Composable
    fun LockedSoundPaywallHost(navigator: DefaultAppNavigator) {
        val offer by navigator.lockedSound.collectAsState()
        val current = offer ?: return
        // Each offer gets its own sheet (iOS `.sheet(item:)`).
        key(current) {
            Show(StorePresentation.lockedSound(current), onDismiss = navigator::onLockedSoundDismissed)
        }
    }

    @Composable
    private fun Show(presentation: StorePresentation, onDismiss: () -> Unit) {
        StoreScreen(
            onDismiss = onDismiss,
            highlight = presentation.highlight,
            headline = presentation.headline,
            detail = presentation.detail,
            unlocks = presentation.unlocks,
        )
    }
}
