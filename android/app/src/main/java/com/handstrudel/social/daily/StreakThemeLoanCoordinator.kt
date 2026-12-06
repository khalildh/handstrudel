package com.handstrudel.social.daily

import com.handstrudel.models.HandTheme
import com.handstrudel.models.handTheme
import com.handstrudel.store.StoreGate
import com.handstrudel.store.StreakThemeLoan
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Keeps the streak's hand theme loan in step with the store and with the selected hand theme
 * (iOS `ContentView`'s `.onReceive(DailySoundStore.shared.$themeLoan)`): the store is told about
 * the loan, and the player leaves a selected hand theme that is not unlocked.
 * Owner: discovery (1.0.2 #112). Runs on the daily store's thread for as long as the UI lives.
 *
 * iOS starts every launch on the first theme and checks the selection each time the loan is
 * published. Android keeps the selection across launches and learns only after launch what the
 * server lends and what the player owns, so here the selection is judged only once both are
 * known.
 *
 * What the server lends is known in one of three ways:
 *  - the server says so: a load reports a loan, no loan, or a loan on another theme;
 *  - the uptime clock runs past a loan's end while the app is open;
 *  - the server can't be asked (every load so far failed): a loan remembered from an earlier
 *    launch then stands until its remembered end has passed on the device's own date and time.
 *    The player can change that clock, so it is only ever trusted to end a loan, never to
 *    unlock one.
 *
 * What the player owns is known once the store has loaded it (`StoreState.entitlementsLoaded`;
 * a store without a key sells nothing, so its "locked" is final from the start). Until then
 * "locked" is only a blank, and nothing is taken away on it, with one exception: a loan that
 * has ended is not kept waiting for a store that does not answer ([STORE_ANSWER_TIMEOUT_MS]).
 *
 * Once both are known, a selected theme that is not unlocked falls back to the first theme
 * (iOS: `if !storeManager.isUnlocked(theme: engine.selectedHandTheme)`). That covers the lent
 * theme after its loan, and a HandStrudel+ theme restored at launch from a subscription that
 * has since ended. The selection is judged again whenever the loan or what the store says the
 * player owns changes (a subscription ends, the player signs out).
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
    /** What is known right now. Any change starts [run]'s work over. */
    private class Known(
        val published: StreakThemeLoan?,
        val resolved: Boolean,
        val failed: Boolean,
        val storeLoaded: Boolean,
    )

    /** What the store has loaded about the player's purchases. Only compared, to notice a change. */
    private data class Owned(val entitlements: Set<String>, val subscriptions: Set<String>)

    /** Follows the daily store and the store until the calling coroutine is cancelled. */
    suspend fun run() {
        combine(daily.themeLoan, daily.themeLoanResolved, daily.loadFailed, owned()) { published, resolved, failed, owned ->
            Known(published, resolved, failed, storeLoaded = owned != null)
        }.collectLatest { known ->
            // A loan that ran out stays published until the next load; it lends nothing any more.
            val loan = known.published?.takeIf { elapsedMs() < it.expiresAtElapsedMs }
            store.setStreakThemeLoan(loan)
            when {
                // The server's word.
                known.resolved -> {
                    settle(loan, known.storeLoaded)
                    if (loan != null) {
                        // The week runs out with the app open.
                        waitUntil(loan.expiresAtElapsedMs, elapsedMs)
                        settle(null, known.storeLoaded)
                    }
                }
                // No load has succeeded since launch, so nobody knows what the server lends now.
                known.failed -> {
                    val lent = memory.lentThemeId
                    if (lent != null) {
                        // A loan remembered from an earlier launch stands in for the server's
                        // word until its time is up: its theme stays, any other locked one goes.
                        if (known.storeLoaded) leaveLockedSelection(except = lent)
                        waitUntil(memory.lentUntilMs ?: 0L, wallClockMs)
                    }
                    settle(null, known.storeLoaded)
                }
                // Otherwise the first load is still on its way: a null loan only means that
                // nobody has asked the server yet.
            }
        }
    }

    /**
     * What the store says the player owns, or null while it has not loaded it and its "locked"
     * can't be believed. Without a key nothing paid ever unlocks, so there is nothing to load.
     */
    private fun owned(): Flow<Owned?> = store.state
        .map { state ->
            if (!store.isConfigured || state.entitlementsLoaded) Owned(state.activeEntitlements, state.activeSubscriptions) else null
        }
        .distinctUntilChanged()

    /**
     * The loan is now [loan], or over when null. A remembered loan on another theme has ended,
     * and the player leaves that theme unless they own it; then, on the store's loaded word,
     * any selected theme that is not unlocked.
     */
    private suspend fun settle(loan: StreakThemeLoan?, storeLoaded: Boolean) {
        val ended = memory.lentThemeId?.takeIf { it != loan?.themeId }
        if (ended != null) leave(ended, storeLoaded)
        // Remembered only now: when this is cancelled while it waits for the store, the ended
        // loan is still on record and the next run, or the next launch, comes back to it.
        memory.update(loan?.themeId, loan?.let { wallClockMs() + (it.expiresAtElapsedMs - elapsedMs()) })
        if (storeLoaded) leaveLockedSelection()
    }

    /** The loan on [themeId] is over: fall back to the first theme unless the player owns [themeId]. */
    private suspend fun leave(themeId: String, storeLoaded: Boolean) {
        if (fallback(themeId) == null) return
        // The theme is about to be taken away on the store's word that it is locked. Right after
        // launch the store may not have loaded what the player owns yet, and "locked" is then
        // only a blank. When it has loaded, [run] starts over with its answer (the ended loan is
        // still on record); a store that does not answer is not waited for.
        if (!storeLoaded) delay(STORE_ANSWER_TIMEOUT_MS)
        fallback(themeId)?.let(setTheme)
    }

    private fun fallback(endedThemeId: String): String? =
        StreakThemeLoanRules.fallback(handTheme(selectedTheme()), endedThemeId, ::isUnlocked)

    /**
     * iOS `if !storeManager.isUnlocked(theme: engine.selectedHandTheme) { … = HAND_THEMES[0] }`.
     * Only called once the store has loaded what the player owns. The theme [except] is left
     * alone (a remembered loan that still stands while the server can't be asked).
     */
    private fun leaveLockedSelection(except: String? = null) {
        val selected = handTheme(selectedTheme())
        if (selected.id == except) return
        StreakThemeLoanRules.lockedFallback(selected, ::isUnlocked)?.let(setTheme)
    }

    private fun isUnlocked(theme: HandTheme): Boolean = store.isThemeUnlocked(theme.id, theme.isPremium, theme.packId)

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
        /** How long an ended loan waits for a store that has not loaded what the player owns. */
        const val STORE_ANSWER_TIMEOUT_MS = 15_000L
        private const val MAX_WAIT_STEP_MS = 60_000L
    }
}
