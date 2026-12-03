package com.handstrudel.ui.nav

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The navigator's locked-sound half ([LockedSoundFlow], 1.0.2 #105). Owner: store.
 *
 * As the seams commit leaves it, a locked sound still shows the 1.0.1 error. Store replaces the
 * first test with the real flow (offer after 350 ms, resume or drop on close; spec 2.1) and
 * keeps the second.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LockedSoundFlowTest {
    private val engine = FakeSessionEngine()

    @Test fun aLockedSoundStillShowsTheOldErrorUntilStoreOffersTheUnlock() = runTest {
        val navigator = testNavigator(navigatorServices(engine))
        var ran = 0
        navigator.trySharedSound(PRO_SETUP) { ran++ }
        assertEquals(DefaultAppNavigator.ALERT_TITLE, navigator.error.value?.title)
        assertEquals(DefaultAppNavigator.SETUP_UNAVAILABLE, navigator.error.value?.message)
        assertNull(navigator.lockedSound.value)
        assertTrue(engine.applied.isEmpty())
        assertFalse("start" in engine.calls)
        navigator.onLockedSoundDismissed()

        // Nothing is outstanding, so the action that waited for the sound is gone.
        navigator.startSession()
        assertTrue(engine.isRunning.value)
        assertEquals(0, ran)
    }

    @Test fun aLockedSoundStartsWithTheCurrentSoundWhenTheCallerAllowsTheFallback() = runTest {
        val navigator = testNavigator(navigatorServices(engine))
        navigator.startSession(PRO_SETUP, useCurrentSoundAsFallback = true)
        assertNull(navigator.error.value)
        assertNull(navigator.lockedSound.value)
        assertTrue(engine.isRunning.value)
        assertTrue(engine.applied.isEmpty())
    }
}
