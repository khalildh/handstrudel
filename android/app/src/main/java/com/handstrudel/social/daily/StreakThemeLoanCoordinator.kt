package com.handstrudel.social.daily

import com.handstrudel.models.handTheme
import com.handstrudel.store.StoreGate
import com.handstrudel.store.StreakThemeLoan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps the streak's hand theme loan in step with the store and with the selected hand theme
 * (iOS `ContentView`'s `.onReceive(DailySoundStore.shared.$themeLoan)`): the store is told about
 * the loan, and when a loan ends the player leaves the lent theme unless they own it.
 * Owner: discovery (1.0.2 #112). Runs on the daily store's thread for as long as the UI lives.
 *
 * iOS starts every launch on the first theme and checks the selection each time the loan is
 * published. Android keeps the selection across launches and learns only after launch what the
 * server lends and what the player owns, so here a loan ends in one of three ways:
 *  - the server says so: a load reports no loan, or a loan on another theme;
 *  - the uptime clock runs past its end while the app is open;
 *  - the server can't be asked (every load so far failed) and the end remembered with the loan
 *    has passed on the device's own date and time. The player can change that clock, so it is
 *    only ever trusted to end a loan, never to keep or unlock one.
 *
 * TODO(store): expose "the customer's purchases were loaded at least once" on `StoreGate` (for
 * example `StoreState.entitlementsLoaded`, true at once when the store has no key). This class
 * could then wait for it instead of reloading the store ([awaitStoreAnswer]). It is also what a
 * wider rule needs: iOS leaves any selected theme that is not unlocked, which on Android means
 * checking the selection the engine restores at launch (a HandStrudel+ hand theme or camera
 * filter kept from a subscription that has since ended), and that can only be done once the
 * store knows what is owned.
 *
 * @param selectedTheme the selected hand theme's id (`StudioEngine.selectedHandTheme`).
 * @param setTheme selects a hand theme (`StudioEngine.setHandTheme`).
 * @param elapsedMs the monotonic clock the loan runs on (`SystemClock.elapsedRealtime`).
 * @param wallClockMs the device's date and time (`System.currentTimeMillis`).
 */
class StreakThemeLoanCoordinator(
    private val daily: DailySoundStore,
    private val memory: StreakThemeLoanMemory,
    private val store: StoreGate,
    private val selectedTheme: () -> String,
    private val setTheme: (String) -> Unit,
    private val elapsedMs: () -> Long,
    private val wallClockMs: () -> Long,
) {
    /** Follows the daily store until the calling coroutine is cancelled. */
    suspend fun run() {
        combine(daily.themeLoan, daily.themeLoanResolved, daily.loadFailed, ::Triple).collectLatest { (published, resolved, failed) ->
            // A loan that ran out stays published until the next load; it lends nothing any more.
            val loan = published?.takeIf { elapsedMs() < it.expiresAtElapsedMs }
            store.setStreakThemeLoan(loan)
            when {
                // The server's word.
                resolved -> {
                    settle(loan)
                    if (loan != null) {
                        // The week runs out with the app open.
                        waitUntil(loan.expiresAtElapsedMs, elapsedMs)
                        settle(null)
                    }
                }
                // No load has succeeded since launch, so nobody knows what the server lends now.
                // A loan remembered from an earlier launch still ends when its time is up.
                failed -> if (memory.lentThemeId != null) {
                    waitUntil(memory.lentUntilMs ?: 0L, wallClockMs)
                    settle(null)
                }
                // Otherwise the first load is still on its way: a null loan only means that
                // nobody has asked the server yet.
            }
        }
    }

    /**
     * The loan is now [loan], or over when null. A remembered loan on another theme has ended,
     * and the player leaves that theme unless they own it.
     */
    private suspend fun settle(loan: StreakThemeLoan?) {
        val ended = memory.lentThemeId?.takeIf { it != loan?.themeId }
        if (ended != null) leave(ended)
        // Remembered only now: when this is cancelled while it waits for the store, the ended
        // loan is still on record and the next run, or the next launch, comes back to it.
        memory.update(loan?.themeId, loan?.let { wallClockMs() + (it.expiresAtElapsedMs - elapsedMs()) })
    }

    /** The loan on [themeId] is over: fall back to the first theme unless the player owns [themeId]. */
    private suspend fun leave(themeId: String) {
        if (fallback(themeId) == null) return
        // The theme is about to be taken away on the store's word that it is locked. Right after
        // launch the store may not have loaded what the player owns yet, and "locked" is then
        // only a blank: have it look first, then ask again.
        awaitStoreAnswer()
        fallback(themeId)?.let(setTheme)
    }

    private fun fallback(endedThemeId: String): String? =
        StreakThemeLoanRules.fallback(handTheme(selectedTheme()), endedThemeId) { theme ->
            store.isThemeUnlocked(theme.id, theme.isPremium, theme.packId)
        }

    /** Has the store load what the player owns. Without a key nothing paid ever unlocks, so there is nothing to wait for. */
    private suspend fun awaitStoreAnswer() {
        if (!store.isConfigured) return
        try {
            // Offline the store keeps what it knew; a store that does not answer is not waited for.
            withTimeoutOrNull(STORE_ANSWER_TIMEOUT_MS) { store.refresh() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** Returns once [clock] has reached [deadline]. */
    private suspend fun waitUntil(deadline: Long, clock: () -> Long) {
        while (true) {
            val left = deadline - clock()
            if (left <= 0) return
            // In steps: `delay` does not count the time the device sleeps, and the date and time
            // can be changed while this waits.
            delay(minOf(left, MAX_WAIT_STEP_MS))
        }
    }

    companion object {
        const val STORE_ANSWER_TIMEOUT_MS = 15_000L
        private const val MAX_WAIT_STEP_MS = 60_000L
    }
}
