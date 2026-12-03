package com.handstrudel.ui.store

import androidx.compose.runtime.Composable
import com.handstrudel.ui.nav.DefaultAppNavigator

/**
 * The store screens other workstreams may show (1.0.2 seam S4, iOS `Views/PaywallOverlay.swift`).
 * Owner: store. The signatures are frozen. Stubs: all empty.
 *
 * Nobody outside store opens a paywall for a posted sound directly: a locked sound is always
 * started through the navigator, which makes the offer ([LockedSoundPaywallHost]).
 */
object StoreEntryPoints {
    /** iOS `proPaywall(title:detail:)`: the store opened from a locked music item. */
    @Composable
    fun ProPaywall(
        title: String = "Unlock every sound",
        detail: String = "Every instrument, scale, and chord progression is yours with Pro.",
        onDismiss: () -> Unit,
    ) {
    }

    /** iOS `upgradeSheet(packId:)`: the store opened from any locked item, featuring the plan that unlocks it. */
    @Composable
    fun UpgradeSheet(packId: String?, onDismiss: () -> Unit) {
    }

    /**
     * Root of `HandStrudelApp`: shows the unlock screen for `navigator.lockedSound` (title and
     * detail from the offer) and calls `navigator.onLockedSoundDismissed()` when it closes.
     */
    @Composable
    fun LockedSoundPaywallHost(navigator: DefaultAppNavigator) {
    }
}
