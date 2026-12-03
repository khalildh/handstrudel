package com.handstrudel.ui.nav

import android.app.Activity
import com.handstrudel.app.AppAnalytics
import com.handstrudel.app.AppAnalyticsEvent
import com.handstrudel.store.LockedSoundLog
import com.handstrudel.store.PurchaseResult
import com.handstrudel.store.RestoreOutcome
import com.handstrudel.store.StoreGate
import com.handstrudel.store.StoreState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * The navigator's locked-sound half ([LockedSoundFlow], 1.0.2 #105; iOS `ContentView.offerUnlock`
 * and `resumeUnlockedSound`). Owner: store.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LockedSoundFlowTest {
    private val engine = FakeSessionEngine()

    /** Owns nothing until [unlocked] is flipped (a purchase or a restore on the unlock screen). */
    private class FlipStore : StoreGate {
        var unlocked = false
        override val isConfigured = true
        override val state: StateFlow<StoreState> = MutableStateFlow(StoreState())
        override fun isUnlocked(packId: String?): Boolean = packId == null || unlocked
        override val hasProAccess: Boolean get() = unlocked
        override val hasPlusFeatures = false
        override val hasSubscription = false
        override suspend fun purchase(activity: Activity, productId: String): PurchaseResult = PurchaseResult.Failed("unused")
        override suspend fun restore(packId: String?): RestoreOutcome? = null
        override suspend fun logIn(appUserId: String) = Unit
        override suspend fun logOut() = Unit
        override fun bind(userId: StateFlow<UUID?>) = Unit
    }

    private class RecordingLog : LockedSoundLog {
        val events = mutableListOf<String>()
        override fun tapped() { events += "tapped" }
        override fun unlocked() { events += "unlocked" }
    }

    private class RecordingAnalytics : AppAnalytics {
        val events = mutableListOf<AppAnalyticsEvent>()
        override val isEnabled: StateFlow<Boolean> = MutableStateFlow(true)
        override fun setEnabled(enabled: Boolean) = Unit
        override fun record(event: AppAnalyticsEvent) { events += event }
    }

    private val store = FlipStore()
    private val log = RecordingLog()

    private fun TestScope.navigator(): DefaultAppNavigator =
        testNavigator(navigatorServices(engine, store)).also { it.lockedSounds.log = log }

    private fun RecordingAnalytics.lockedSoundEvents() = events.filter {
        it == AppAnalyticsEvent.LOCKED_SOUND_TAPPED || it == AppAnalyticsEvent.LOCKED_SOUND_UNLOCKED
    }

    // Offer

    @Test fun aLockedSoundIsOfferedInsteadOfADeadEndError() = runTest {
        val navigator = navigator()
        navigator.trySharedSound(PRO_SETUP)

        // No error, nothing started, and the tap is counted at once.
        assertNull(navigator.error.value)
        assertEquals(listOf("tapped"), log.events)
        assertTrue(engine.applied.isEmpty())
        assertFalse("start" in engine.calls)
        assertTrue(navigator.lockedSounds.hasPendingUnlock)

        // The sheet that started this gets 350 ms to close before the unlock screen comes up.
        assertNull(navigator.lockedSound.value)
        advanceTimeBy(LockedSoundFlow.SHOW_DELAY_MS - 1)
        assertNull(navigator.lockedSound.value)
        advanceTimeBy(2)
        val offer = navigator.lockedSound.value
        assertNotNull(offer)
        assertSame(PRO_SETUP, offer!!.setup)
        assertEquals(350L, LockedSoundFlow.SHOW_DELAY_MS)
    }

    @Test fun theOfferIsNotShownWhenASessionStartedMeanwhile() = runTest {
        val navigator = navigator()
        navigator.trySharedSound(PRO_SETUP)
        navigator.startSession()
        assertTrue(engine.isRunning.value)

        advanceTimeBy(1_000)
        assertNull(navigator.lockedSound.value)
        // Nothing is outstanding any more, so a later sound does not wait for an unlock nobody saw.
        assertFalse(navigator.lockedSounds.hasPendingUnlock)
        assertEquals(listOf("tapped"), log.events)
    }

    @Test fun aSecondLockedSoundReplacesTheFirstOffer() = runTest {
        val navigator = navigator()
        val other = PRO_SETUP.copy(bpm = 90.0)
        navigator.trySharedSound(PRO_SETUP)
        advanceTimeBy(200)
        navigator.trySharedSound(other)

        // The first offer's timer fires and finds itself replaced.
        advanceTimeBy(200)
        assertNull(navigator.lockedSound.value)
        advanceTimeBy(200)
        assertSame(other, navigator.lockedSound.value?.setup)
        assertEquals(listOf("tapped", "tapped"), log.events)
    }

    @Test fun theSameSoundCanBeOfferedAgain() = runTest {
        val navigator = navigator()
        navigator.trySharedSound(PRO_SETUP)
        advanceTimeBy(400)
        val first = navigator.lockedSound.value
        navigator.onLockedSoundDismissed()
        assertNull(navigator.lockedSound.value)

        navigator.trySharedSound(PRO_SETUP)
        advanceTimeBy(400)
        assertNotNull(navigator.lockedSound.value)
        assertNotSame(first, navigator.lockedSound.value)
    }

    // Close while still locked

    @Test fun closingWhileStillLockedDropsTheWaitingAction() = runTest {
        val navigator = navigator()
        var ran = 0
        navigator.trySharedSound(PRO_SETUP) { ran++ }
        advanceTimeBy(400)
        assertNotNull(navigator.lockedSound.value)

        navigator.onLockedSoundDismissed()
        assertNull(navigator.lockedSound.value)
        assertFalse(navigator.lockedSounds.hasPendingUnlock)
        assertFalse(engine.isRunning.value)
        assertNull(navigator.error.value)
        assertEquals(listOf("tapped"), log.events)

        // The lesson or reply that waited never runs: not even when another sound is opened the
        // plain way, which keeps whatever is still waiting.
        navigator.trySharedSound(FREE_SETUP)
        assertTrue(engine.isRunning.value)
        assertEquals(listOf(FREE_SETUP), engine.applied)
        assertEquals(0, ran)
    }

    @Test fun closingTwiceIsHarmless() = runTest {
        val navigator = navigator()
        navigator.trySharedSound(PRO_SETUP)
        advanceTimeBy(400)
        store.unlocked = true
        navigator.onLockedSoundDismissed()
        navigator.onLockedSoundDismissed()
        assertEquals(listOf("tapped", "unlocked"), log.events)
        assertEquals(listOf(PRO_SETUP), engine.applied)
        assertNull(navigator.error.value)
    }

    @Test fun closingWithNothingOfferedDoesNothing() = runTest {
        val navigator = navigator()
        navigator.onLockedSoundDismissed()
        assertTrue(log.events.isEmpty())
        assertFalse(engine.isRunning.value)
        assertNull(navigator.error.value)
    }

    // Close after an unlock

    @Test fun closingAfterAnUnlockGoesStraightIntoTheSound() = runTest {
        val navigator = navigator()
        var ran = 0
        navigator.trySharedSound(PRO_SETUP) { ran++ }
        advanceTimeBy(400)

        // The purchase (or a restore) on the unlock screen, then the screen closes itself.
        store.unlocked = true
        navigator.onLockedSoundDismissed()

        assertNull(navigator.lockedSound.value)
        assertEquals(listOf("tapped", "unlocked"), log.events)
        assertEquals(listOf(PRO_SETUP), engine.applied)
        assertTrue(engine.isRunning.value)
        assertEquals(Destination.Music, navigator.destination.value)
        // The lesson or reply that waited for the sound runs, once.
        assertEquals(1, ran)

        engine.stop()
        navigator.startSession()
        assertEquals(1, ran)
    }

    @Test fun anUnlockedSoundWithoutAWaitingActionJustStarts() = runTest {
        val navigator = navigator()
        navigator.trySharedSound(PRO_SETUP)
        advanceTimeBy(400)
        store.unlocked = true
        navigator.onLockedSoundDismissed()
        assertTrue(engine.isRunning.value)
        assertEquals(listOf(PRO_SETUP), engine.applied)
    }

    @Test fun anOrdinaryStartWhileAnOfferIsOutstandingDoesNotRunTheWaitingAction() = runTest {
        val navigator = navigator()
        var ran = 0
        navigator.trySharedSound(PRO_SETUP) { ran++ }
        assertTrue(navigator.lockedSounds.hasPendingUnlock)

        navigator.startSession()
        assertTrue(engine.isRunning.value)
        assertEquals(0, ran)
        assertTrue(engine.applied.isEmpty())

        advanceTimeBy(1_000)
        assertNull(navigator.lockedSound.value)
        assertEquals(0, ran)
    }

    // What is not an offer

    @Test fun anInvalidSetupIsUnavailableNotLocked() = runTest {
        val navigator = navigator()
        navigator.trySharedSound(INVALID_SETUP)
        assertEquals(DefaultAppNavigator.ALERT_TITLE, navigator.error.value?.title)
        assertEquals(DefaultAppNavigator.SETUP_UNAVAILABLE, navigator.error.value?.message)
        advanceTimeBy(1_000)
        assertNull(navigator.lockedSound.value)
        assertFalse(navigator.lockedSounds.hasPendingUnlock)
        assertTrue(log.events.isEmpty())
    }

    @Test fun anUnlockedSoundStartsWithoutAnOffer() = runTest {
        store.unlocked = true
        val navigator = navigator()
        navigator.trySharedSound(PRO_SETUP)
        assertTrue(engine.isRunning.value)
        assertEquals(listOf(PRO_SETUP), engine.applied)
        assertTrue(log.events.isEmpty())
    }

    @Test fun aFreeSoundStartsWithoutAnOffer() = runTest {
        val navigator = navigator()
        navigator.trySharedSound(FREE_SETUP)
        assertTrue(engine.isRunning.value)
        assertTrue(log.events.isEmpty())
        assertNull(navigator.lockedSound.value)
    }

    @Test fun aLockedSoundStartsWithTheCurrentSoundWhenTheCallerAllowsTheFallback() = runTest {
        val navigator = testNavigator(navigatorServices(engine))
        navigator.startSession(PRO_SETUP, useCurrentSoundAsFallback = true)
        assertNull(navigator.error.value)
        assertNull(navigator.lockedSound.value)
        assertTrue(engine.isRunning.value)
        assertTrue(engine.applied.isEmpty())
        advanceTimeBy(1_000)
        assertNull(navigator.lockedSound.value)
        assertFalse(navigator.lockedSounds.hasPendingUnlock)
    }

    // The two usage events

    @Test fun theTwoEventsGoThroughUsageAnalytics() = runTest {
        val analytics = RecordingAnalytics()
        val navigator = testNavigator(navigatorServices(engine, store, analytics))
        navigator.trySharedSound(PRO_SETUP)
        assertEquals(listOf(AppAnalyticsEvent.LOCKED_SOUND_TAPPED), analytics.lockedSoundEvents())
        advanceTimeBy(400)

        store.unlocked = true
        navigator.onLockedSoundDismissed()
        assertEquals(
            listOf(AppAnalyticsEvent.LOCKED_SOUND_TAPPED, AppAnalyticsEvent.LOCKED_SOUND_UNLOCKED),
            analytics.lockedSoundEvents(),
        )
        assertEquals("locked_sound_tapped", AppAnalyticsEvent.LOCKED_SOUND_TAPPED.raw)
        assertEquals("locked_sound_unlocked", AppAnalyticsEvent.LOCKED_SOUND_UNLOCKED.raw)
    }

    @Test fun aSoundThatStaysLockedIsNeverCountedAsUnlocked() = runTest {
        val analytics = RecordingAnalytics()
        val navigator = testNavigator(navigatorServices(engine, store, analytics))
        navigator.trySharedSound(PRO_SETUP)
        advanceTimeBy(400)
        navigator.onLockedSoundDismissed()
        assertEquals(listOf(AppAnalyticsEvent.LOCKED_SOUND_TAPPED), analytics.lockedSoundEvents())
    }
}
