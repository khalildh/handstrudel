package com.handstrudel.ui.nav

import android.app.Activity
import com.handstrudel.app.LinkHooks
import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentLibrary
import com.handstrudel.instruments.PlayInstrumentRequest
import com.handstrudel.social.model.Video
import com.handstrudel.store.PurchaseResult
import com.handstrudel.store.RestoreOutcome
import com.handstrudel.store.StoreGate
import com.handstrudel.store.StoreState
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.social.feed.start
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * The navigator's instrument half ([InstrumentFlow], 1.0.3 #121; iOS `ContentView.openInstrument`
 * and `playInstrument`), plus the two routes into it: `PerformanceStart.Instrument` and the
 * instrument-file hook of `openLink`.
 *
 * Created by the 1.0.3 seams commit; owner: sharing (the flow file itself is format's).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InstrumentFlowTest {
    private val engine = FakeSessionEngine()
    private val post = UUID.fromString("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b")
    private val document = InstrumentDocument.fromSpec(
        InstrumentLibrary.scaleWheel.copy(id = "community.deep-wheel", name = "Deep Wheel"),
    )
    private val request = PlayInstrumentRequest(document, post)

    /** Owns nothing until [unlocked] is flipped (a purchase on the unlock screen). */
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

    private val store = FlipStore()

    @After fun restore() {
        LinkHooks.instrumentFile = { false }
        LinkHooks.inviteCapture = { false }
    }

    private fun TestScope.navigator() = testNavigator(navigatorServices(engine, store))

    /** A navigator with a session already running, and the engine's call log emptied. */
    private fun TestScope.runningNavigator() = navigator().also {
        it.startSession()
        assertTrue(engine.isRunning.value)
        engine.calls.clear()
    }

    // ---- A session is running: play now ---------------------------------------------------

    @Test fun withASessionRunningTheInstrumentPlaysAtOnce() = runTest {
        val navigator = runningNavigator()
        navigator.playInstrument(request)

        assertEquals(listOf(document to post), engine.playedInstruments)
        // Only the layout changes: no restart, no sound applied, no routing.
        assertEquals(listOf("playInstrument"), engine.calls)
        assertTrue(engine.applied.isEmpty())
        assertNull(navigator.error.value)
    }

    @Test fun playThisExactlyAppliesThePostsSoundToTheRunningSession() = runTest {
        val navigator = runningNavigator()
        navigator.playInstrument(request.copy(sound = FREE_SETUP))

        assertEquals(listOf(FREE_SETUP), engine.applied)
        assertEquals(listOf(document to post), engine.playedInstruments)
        // The wheel is routed after the instrument is on stage: routing follows the mode it runs on.
        assertEquals(listOf("playInstrument", "routeWheelSound"), engine.calls)
        assertEquals(listOf(FREE_SETUP.useSoundFont), engine.routedWheelSound)
        assertNull(navigator.error.value)
    }

    @Test fun aSoundTheRunningSessionCannotOpenStillPlaysTheInstrument() = runTest {
        val navigator = runningNavigator()
        navigator.playInstrument(request.copy(sound = INVALID_SETUP))
        assertEquals(DefaultAppNavigator.SETUP_UNAVAILABLE, navigator.error.value?.message)
        assertEquals(listOf("playInstrument"), engine.calls)

        // A sound that needs Pro gets the same message here, not the unlock screen (iOS `playInstrument`).
        navigator.dismissError()
        navigator.playInstrument(request.copy(sound = PRO_SETUP))
        assertEquals(DefaultAppNavigator.SETUP_UNAVAILABLE, navigator.error.value?.message)
        assertFalse(navigator.lockedSounds.hasPendingUnlock)

        assertEquals(listOf(document to post, document to post), engine.playedInstruments)
        assertTrue(engine.applied.isEmpty())
        assertTrue(engine.routedWheelSound.isEmpty())
    }

    // ---- No session: open one, then play --------------------------------------------------

    @Test fun withoutASessionTheInstrumentPlaysOnceTheSessionIsRunning() = runTest {
        val navigator = navigator()
        engine.onStart = {}
        navigator.playInstrument(request)

        // The player's own sound: a normal start, nothing applied.
        assertTrue(navigator.isStartingSession.value)
        assertEquals(Destination.Music, navigator.destination.value)
        assertTrue("start" in engine.calls)
        assertTrue(engine.applied.isEmpty())
        assertTrue(engine.playedInstruments.isEmpty())

        engine.isRunning.value = true
        assertEquals(listOf(document to post), engine.playedInstruments)
        assertTrue(engine.routedWheelSound.isEmpty())
        // The start's own mode switch comes first, so it cannot clear the instrument.
        assertTrue(engine.calls.lastIndexOf("switchMode") < engine.calls.indexOf("playInstrument"))

        // A later session does not play it again.
        engine.stop()
        engine.onStart = { engine.isRunning.value = true }
        navigator.startSession()
        assertEquals(1, engine.playedInstruments.size)
    }

    @Test fun withoutASessionPlayThisExactlyOpensThePostsSound() = runTest {
        val navigator = navigator()
        navigator.playInstrument(request.copy(sound = FREE_SETUP))

        assertTrue(engine.isRunning.value)
        // Applied to open the session and again when the instrument plays, like iOS.
        assertEquals(listOf(FREE_SETUP, FREE_SETUP), engine.applied)
        assertEquals(listOf(document to post), engine.playedInstruments)
        assertEquals(listOf(true), engine.routedWheelSound)
        assertNull(navigator.error.value)
    }

    @Test fun aSoundThatNeedsProOffersTheUnlockAndKeepsTheInstrumentWaiting() = runTest {
        val navigator = navigator()
        navigator.playInstrument(request.copy(sound = PRO_SETUP))
        assertTrue(navigator.lockedSounds.hasPendingUnlock)
        assertFalse("start" in engine.calls)
        assertNull(navigator.error.value)
        advanceTimeBy(LockedSoundFlow.SHOW_DELAY_MS + 1)
        assertNotNull(navigator.lockedSound.value)

        // Bought on the unlock screen: straight into the sound, then the instrument.
        store.unlocked = true
        navigator.onLockedSoundDismissed()
        assertTrue(engine.isRunning.value)
        assertEquals(listOf(document to post), engine.playedInstruments)
        assertEquals(listOf(PRO_SETUP, PRO_SETUP), engine.applied)
    }

    @Test fun closingTheUnlockScreenStillLockedDropsTheInstrument() = runTest {
        val navigator = navigator()
        navigator.playInstrument(request.copy(sound = PRO_SETUP))
        advanceTimeBy(LockedSoundFlow.SHOW_DELAY_MS + 1)
        navigator.onLockedSoundDismissed()

        navigator.startSession()
        assertTrue(engine.isRunning.value)
        assertTrue(engine.playedInstruments.isEmpty())
    }

    // ---- The session does not start: the request waits (iOS `pendingInstrument`, docs 0.3) ---
    // iOS clears a waiting lesson or reply when its session does not start, but not a waiting
    // instrument: it plays in the next session the player opens. Ported as it is.

    @Test fun anInstrumentWhoseSoundCannotBeOpenedWaitsForTheNextSession() = runTest {
        val navigator = navigator()
        navigator.playInstrument(request.copy(sound = INVALID_SETUP))
        assertEquals(DefaultAppNavigator.SETUP_UNAVAILABLE, navigator.error.value?.message)
        assertFalse("start" in engine.calls)
        assertTrue(engine.playedInstruments.isEmpty())

        // The player's next session: the instrument plays, and its sound is refused once more.
        navigator.dismissError()
        navigator.startSession()
        assertTrue(engine.isRunning.value)
        assertEquals(listOf(document to post), engine.playedInstruments)
        assertEquals(DefaultAppNavigator.SETUP_UNAVAILABLE, navigator.error.value?.message)
        assertTrue(engine.applied.isEmpty())
        assertTrue(engine.routedWheelSound.isEmpty())

        // Once played it is gone.
        engine.stop()
        navigator.startSession()
        assertEquals(1, engine.playedInstruments.size)
    }

    @Test fun anInstrumentOutlivesAStartThatFails() = runTest {
        val navigator = navigator()
        engine.onStart = { engine.status.value = "error: audio" }
        navigator.playInstrument(request)
        assertFalse(navigator.isStartingSession.value)
        assertTrue(engine.playedInstruments.isEmpty())

        engine.isRunning.value = true
        assertEquals(listOf(document to post), engine.playedInstruments)
    }

    @Test fun anInstrumentOutlivesTheStartWatchdog() = runTest {
        val navigator = navigator()
        engine.onStart = {}
        navigator.playInstrument(request)
        assertTrue(navigator.isStartingSession.value)

        advanceTimeBy(20_001)
        assertFalse(navigator.isStartingSession.value)
        assertTrue(engine.playedInstruments.isEmpty())

        engine.isRunning.value = true
        assertEquals(listOf(document to post), engine.playedInstruments)
    }

    @Test fun aNewerRequestReplacesTheOneThatWaits() = runTest {
        val navigator = navigator()
        navigator.playInstrument(request.copy(sound = INVALID_SETUP))
        navigator.dismissError()

        val other = InstrumentDocument.fromSpec(InstrumentLibrary.splitWheel.copy(id = "community.other", name = "Other"))
        navigator.playInstrument(PlayInstrumentRequest(other))
        assertTrue(engine.isRunning.value)
        assertEquals(listOf<Pair<InstrumentDocument, UUID?>>(other to null), engine.playedInstruments)
        assertNull(navigator.error.value)
    }

    // ---- A session is starting ------------------------------------------------------------

    @Test fun anInstrumentWithoutASoundJoinsASessionThatIsStarting() = runTest {
        val navigator = navigator()
        engine.onStart = {}
        navigator.startSession()
        assertTrue(navigator.isStartingSession.value)

        navigator.playInstrument(request)
        assertNull(navigator.error.value)
        engine.isRunning.value = true
        assertEquals(listOf(document to post), engine.playedInstruments)
    }

    @Test fun playThisExactlyIsRefusedWhileASessionIsStarting() = runTest {
        val navigator = navigator()
        engine.onStart = {}
        navigator.startSession()

        navigator.playInstrument(request.copy(sound = FREE_SETUP))
        assertEquals(DefaultAppNavigator.CLOSE_SESSION_FIRST, navigator.error.value?.message)
        engine.isRunning.value = true
        assertTrue(engine.playedInstruments.isEmpty())
        assertTrue(engine.applied.isEmpty())
    }

    // ---- Routes into the flow -------------------------------------------------------------

    @Test fun aScreenHandsAnInstrumentToItsHostAsAStart() = runTest {
        val navigator = navigator()
        navigator.start(PerformanceStart.Instrument(request.copy(sound = FREE_SETUP)))
        assertTrue(engine.isRunning.value)
        assertEquals(listOf(document to post), engine.playedInstruments)
        assertEquals(listOf(true), engine.routedWheelSound)
    }

    @Test fun playingClosesThePostTheInstrumentCameFrom() = runTest {
        val video = Video(
            id = post, userId = UUID(1, 1), videoKey = "v", thumbKey = "t", caption = "", likeCount = 0,
            createdAt = "2026-01-01T00:00:00Z", soundSetup = FREE_SETUP, username = "maker",
        )
        val navigator = navigator().apply {
            socialConfigured = { true }
            fetchVideo = { video }
        }
        assertTrue(navigator.openLink("handstrudel://watch/$post"))
        assertEquals(DefaultAppNavigator.Sheet.Post(video), navigator.sheet.value)

        navigator.playInstrument(request)
        assertNull(navigator.sheet.value)
        assertEquals(listOf(document to post), engine.playedInstruments)
    }

    @Test fun anInstrumentFileIsAskedBeforeInvitesAndPosts() = runTest {
        val navigator = navigator()
        val files = mutableListOf<String>()
        val invites = mutableListOf<String>()
        LinkHooks.instrumentFile = { url -> files += url; url.endsWith(".handstrudel-instrument") }
        LinkHooks.inviteCapture = { url -> invites += url; true }

        val file = "content://com.android.providers.downloads.documents/document/Orbit.handstrudel-instrument"
        assertTrue(navigator.openLink(file))
        assertEquals(listOf(file), files)
        assertTrue(invites.isEmpty())

        // Anything else falls through to the 1.0.2 order: invites, then performance links.
        val invite = "https://handstrudel.com/invite?c=ABC123"
        assertTrue(navigator.openLink(invite))
        assertEquals(listOf(file, invite), files)
        assertEquals(listOf(invite), invites)
    }

    @Test fun untilSharingInstallsTheHookAFileIsNotALink() = runTest {
        assertFalse(navigator().openLink("content://downloads/Orbit.handstrudel-instrument"))
        assertTrue(engine.playedInstruments.isEmpty())
    }
}
