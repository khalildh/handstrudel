package com.handstrudel.social

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `AuthManager.awaitRestored`: when the account can be read after launch. Until the saved
 * session is back and its profile request has answered, a signed-in account reads as signed
 * out, then as needing setup; an invite link that starts the app waits for this (1.0.2 #113).
 * Owner: growth.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthRestoreTest {
    private val initialized = MutableStateFlow(false)
    private val loadingProfile = MutableStateFlow(false)

    @Test fun aSignedInAccountIsReadableOnceItsProfileRequestAnswered() = runTest {
        var restored = false
        val waiting = launch { AuthManager.awaitRestored(initialized, loadingProfile); restored = true }
        runCurrent()
        assertFalse("the saved session has not been looked at yet", restored)

        // The session is back: the account is known, its profile is on its way.
        loadingProfile.value = true
        initialized.value = true
        runCurrent()
        assertFalse("still reads as needing setup", restored)

        loadingProfile.value = false
        runCurrent()
        assertTrue(restored)
        assertTrue(waiting.isCompleted)
    }

    @Test fun noSavedSessionIsReadableAsSoonAsThatIsKnown() = runTest {
        var restored = false
        launch { AuthManager.awaitRestored(initialized, loadingProfile); restored = true }
        runCurrent()
        assertFalse(restored)

        initialized.value = true
        runCurrent()
        assertTrue(restored)
    }

    @Test fun nothingLoadingDoesNotWait() = runTest {
        initialized.value = true
        // No dispatch in between: the call returns without suspending.
        AuthManager.awaitRestored(initialized, loadingProfile)

        // A later profile reload (pull to refresh) is waited for, too.
        loadingProfile.value = true
        var restored = false
        launch { AuthManager.awaitRestored(initialized, loadingProfile); restored = true }
        runCurrent()
        assertFalse(restored)
        loadingProfile.value = false
        runCurrent()
        assertTrue(restored)
    }
}
