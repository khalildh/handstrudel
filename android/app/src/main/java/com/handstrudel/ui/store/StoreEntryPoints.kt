package com.handstrudel.ui.store

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import com.handstrudel.store.StoreOffer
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
     * iOS `proPaywall(title:detail:)`: the store opened from a locked music item. The
     * Instrument, Scale and Chord Progression pickers (`ui/studio/pickers/Pickers.kt`) open it
     * through `PaywallHost.openPro()`, as iOS `StartOverlayView` does with
     * `proPaywall(storeManager:)`.
     */
    @Composable
    fun ProPaywall(
        title: String = "Unlock every sound",
        detail: String = "Every instrument, scale, and chord progression is yours with Pro.",
        onDismiss: () -> Unit,
    ) {
        Show(StorePresentation.proPaywall(title, detail), onDismiss)
    }

    // iOS `upgradeSheet(packId:)`, the store opened from a locked filter, hand theme or other
    // pack, is `PaywallSheet` (ui/store/PaywallSheet.kt): studio's `PaywallHost.open` shows it.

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

    /**
     * 1.0.2 AI songs (docs/ai-songs.md 2.7): the store opened on HandStrudel+, from the AI songs
     * HandStrudel+ page. The caller watches `store.hasPlusFeatures` and closes it once true.
     */
    @Composable
    fun PlusStore(onDismiss: () -> Unit) {
        Show(StorePresentation(highlight = StoreOffer.PLUS), onDismiss)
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
