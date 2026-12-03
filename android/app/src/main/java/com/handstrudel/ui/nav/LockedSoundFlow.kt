package com.handstrudel.ui.nav

import com.handstrudel.app.AppServices
import com.handstrudel.models.SoundSetup
import com.handstrudel.store.LockedSoundLog
import com.handstrudel.store.LockedSoundOffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The navigator's locked-sound half (1.0.2 #105, seam S4; iOS `ContentView.offerUnlock` /
 * `resumeUnlockedSound`). Owner: store. `DefaultAppNavigator` is frozen and only delegates here,
 * so store edits this file and nothing else in `ui/nav/`. The four members' signatures are fixed.
 *
 * A posted sound that needs Pro gets the Pro unlock screen instead of a dead-end error:
 * - [offer] records `locked_sound_tapped`, remembers the offer and, [SHOW_DELAY_MS] later (so the
 *   sheet that started this can finish closing), publishes it in [offer], unless it was replaced
 *   or a session is running by then.
 * - [onDismissed] forgets the offer. If the sound is still locked, the lesson or reply that was
 *   waiting for it is dropped and nothing else happens. If it is unlocked now, it records
 *   `locked_sound_unlocked` and goes straight into the sound (and into the waiting lesson or reply).
 * - [hasPendingUnlock] is true from [offer] until [onDismissed].
 *
 * Main thread only, like the navigator.
 */
class LockedSoundFlow(
    private val navigator: DefaultAppNavigator,
    private val services: AppServices,
    private val scope: CoroutineScope,
) {
    /** Where the two usage events go. Replaceable in tests. */
    internal var log: LockedSoundLog = LockedSoundLog.of(services.analytics)

    private val _offer = MutableStateFlow<LockedSoundOffer?>(null)

    /** The unlock screen to show (iOS `lockedSound`), or null. `StoreEntryPoints.LockedSoundPaywallHost` renders it. */
    val offer: StateFlow<LockedSoundOffer?> = _offer

    /** iOS `lastLockedSound`: the offer made last, shown or about to be shown. */
    private var lastOffer: LockedSoundOffer? = null

    /**
     * iOS `lastLockedSound != nil`: an offer is outstanding, so the navigator keeps a lesson or
     * reply waiting while the unlock screen is up.
     */
    val hasPendingUnlock: Boolean get() = lastOffer != null

    /** The navigator's `startSession` met a locked setup (never with `useCurrentSoundAsFallback`). */
    fun offer(setup: SoundSetup) {
        log.tapped()
        val offer = LockedSoundOffer(setup)
        lastOffer = offer
        // Let any sheet that started this (a creator's clip, the sound page) finish closing first.
        scope.launch {
            delay(SHOW_DELAY_MS)
            // Each offer is its own instance (iOS compares the offers' ids).
            if (lastOffer !== offer) return@launch
            if (services.engine.isRunning.value) {
                // A session started meanwhile, so the screen never shows and never closes:
                // nothing is outstanding any more. (iOS leaves `lastLockedSound` set here, which
                // would keep a later lesson or reply waiting for an unlock nobody was offered.)
                lastOffer = null
                return@launch
            }
            _offer.value = offer
        }
    }

    /** The unlock screen closed (iOS `resumeUnlockedSound`). Safe to call twice. */
    fun onDismissed() {
        _offer.value = null
        val offer = lastOffer ?: return
        lastOffer = null
        if (services.store.isLocked(offer.setup)) {
            // Still locked: the lesson or reply that waited for this sound is dropped.
            navigator.dropPendingAction()
            return
        }
        log.unlocked()
        // The plain form: it keeps a waiting lesson or reply, which runs once the session is up.
        navigator.trySharedSound(offer.setup)
    }

    companion object {
        /** iOS `Task.sleep(nanoseconds: 350_000_000)`. */
        const val SHOW_DELAY_MS = 350L
    }
}
