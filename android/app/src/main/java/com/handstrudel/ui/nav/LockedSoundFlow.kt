package com.handstrudel.ui.nav

import com.handstrudel.app.AppServices
import com.handstrudel.models.SoundSetup
import com.handstrudel.store.LockedSoundOffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The navigator's locked-sound half (1.0.2 #105, seam S4; iOS `ContentView.offerUnlock` /
 * `resumeUnlockedSound`). Owner: store. `DefaultAppNavigator` is frozen and only delegates here,
 * so store edits this file and nothing else in `ui/nav/`. Keep the four members' signatures.
 *
 * Stub: a locked sound shows the 1.0.1 error and nothing is ever offered.
 *
 * What store implements (spec 1.2):
 * - [offer]: record `LOCKED_SOUND_TAPPED`, remember the offer, and after 350 ms (so the sheet
 *   that started this can finish closing) publish it in [offer], unless it was replaced or a
 *   session is running by then.
 * - [onDismissed]: forget the offer; if the sound is still locked call
 *   `navigator.dropPendingAction()`, else record `LOCKED_SOUND_UNLOCKED` and call
 *   `navigator.trySharedSound(setup)` (which keeps a waiting lesson or reply).
 * - [hasPendingUnlock]: true from [offer] until [onDismissed].
 */
@Suppress("unused") // The constructor parameters are for store's implementation.
class LockedSoundFlow(
    private val navigator: DefaultAppNavigator,
    private val services: AppServices,
    private val scope: CoroutineScope,
) {
    private val _offer = MutableStateFlow<LockedSoundOffer?>(null)

    /** The unlock screen to show (iOS `lockedSound`), or null. `StoreEntryPoints.LockedSoundPaywallHost` renders it. */
    val offer: StateFlow<LockedSoundOffer?> = _offer

    /**
     * iOS `lastLockedSound != nil`: an offer is outstanding, so the navigator keeps a lesson or
     * reply waiting while the unlock screen is up.
     */
    val hasPendingUnlock: Boolean get() = false

    /** The navigator's `startSession` met a locked setup (never with `useCurrentSoundAsFallback`). */
    fun offer(setup: SoundSetup) {
        navigator.showError(DefaultAppNavigator.ALERT_TITLE, DefaultAppNavigator.SETUP_UNAVAILABLE)
    }

    /** The unlock screen closed (iOS `resumeUnlockedSound`). */
    fun onDismissed() = Unit
}
