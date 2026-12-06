package com.handstrudel.ui.social.invite

import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * When the invite host looks for rewards because the app came back to the foreground (1.0.2
 * #113; iOS `scenePhase == .active` in `InviteRewardsModifier`). Owner: growth.
 */
class ForegroundReturnTest {
    private var returns = 0
    private val foreground = ForegroundReturn { returns++ }

    private fun events(vararg events: Lifecycle.Event) = events.forEach(foreground::onEvent)

    @Test fun theLaunchItselfIsNotAReturn() {
        // What a newly added observer is sent on a running screen.
        events(Lifecycle.Event.ON_CREATE, Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME)
        assertEquals("the account change at launch already looked", 0, returns)
    }

    @Test fun comingBackAfterLeavingIsAReturnEachTime() {
        events(Lifecycle.Event.ON_CREATE, Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME)

        // To another app and back.
        events(Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME)
        assertEquals(1, returns)

        // A dialog or the share sheet on top: paused, never stopped.
        events(Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_RESUME)
        assertEquals(2, returns)
    }

    @Test fun oneReturnIsCountedOnce() {
        events(Lifecycle.Event.ON_RESUME, Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_RESUME, Lifecycle.Event.ON_RESUME)
        assertEquals(1, returns)
    }

    @Test fun leavingWithoutComingBackIsNotAReturn() {
        events(Lifecycle.Event.ON_RESUME, Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY)
        assertEquals(0, returns)
    }
}
