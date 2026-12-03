package com.handstrudel.ui.nav

import com.handstrudel.app.AppAnalyticsEvent
import com.handstrudel.app.DeepLinkRouter
import com.handstrudel.app.Funnel
import com.handstrudel.app.FunnelRecorder
import com.handstrudel.app.LinkHooks
import com.handstrudel.engine.PlayInput
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.model.LearnToPlayRequest
import com.handstrudel.social.model.PerformanceLink
import com.handstrudel.social.model.ReplyTakeRequest
import com.handstrudel.social.model.Video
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * The frozen core of the 1.0.2 navigator (seams S3 and S7; iOS `ContentView`'s `pendingLearn` /
 * `pendingReply` and `openSocialLink`): an action that waits for the session opened with a
 * shared sound, link routing, and the interface defaults fakes inherit.
 *
 * Frozen like `DefaultAppNavigator.kt` itself. The per-workstream halves have their own test
 * files next to this one: `LockedSoundFlowTest` (store), `LearnFlowTest` (stage),
 * `ReplyFlowTest` (growth).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NavigatorSessionSeamTest {
    private val engine = FakeSessionEngine()
    private val funnel = mutableListOf<String>()
    private val videoId = UUID.fromString("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b")
    private val post = Video(
        id = videoId, userId = UUID(1, 1), videoKey = "v", thumbKey = "t", caption = "", likeCount = 0,
        createdAt = "2026-01-01T00:00:00Z", soundSetup = FREE_SETUP, username = "maker", hasNoteTrack = true,
    )

    init {
        Funnel.recorder = object : FunnelRecorder {
            override fun record(event: AppAnalyticsEvent, detail: String?) {
                funnel += event.raw
            }
        }
    }

    @After fun restore() {
        Funnel.recorder = FunnelRecorder.None
        LinkHooks.inviteCapture = { false }
    }

    private fun TestScope.navigator() = testNavigator(navigatorServices(engine))

    // ---- trySharedSound(setup, onRunning) -------------------------------------------------

    @Test fun theActionRunsOnceWhenThatSessionIsRunning() = runTest {
        val navigator = navigator()
        engine.onStart = {}
        var ran = 0
        navigator.trySharedSound(FREE_SETUP) { ran++ }
        assertTrue(navigator.isStartingSession.value)
        assertEquals(listOf(FREE_SETUP), engine.applied)
        assertEquals(0, ran)

        engine.isRunning.value = true
        assertEquals(1, ran)
        assertFalse(navigator.isStartingSession.value)

        // A later session does not run it again.
        engine.stop()
        engine.onStart = { engine.isRunning.value = true }
        navigator.startSession()
        assertEquals(1, ran)
    }

    @Test fun theActionIsDroppedWhenASessionIsAlreadyRunning() = runTest {
        val navigator = navigator()
        navigator.startSession()
        assertTrue(engine.isRunning.value)

        var ran = 0
        navigator.trySharedSound(FREE_SETUP) { ran++ }
        assertEquals(DefaultAppNavigator.CLOSE_SESSION_FIRST, navigator.error.value?.message)

        engine.stop()
        navigator.startSession()
        assertEquals(0, ran)
    }

    @Test fun theActionIsDroppedWhenTheSetupCannotBeOpened() = runTest {
        val navigator = navigator()
        var ran = 0
        navigator.trySharedSound(INVALID_SETUP) { ran++ }
        assertEquals(DefaultAppNavigator.SETUP_UNAVAILABLE, navigator.error.value?.message)
        assertFalse(navigator.isStartingSession.value)
        assertFalse("start" in engine.calls)

        navigator.startSession()
        assertTrue(engine.isRunning.value)
        assertEquals(0, ran)
    }

    @Test fun theActionIsDroppedWhenTheEngineFailsToStart() = runTest {
        val navigator = navigator()
        engine.onStart = { engine.status.value = "error: audio" }
        var ran = 0
        navigator.trySharedSound(FREE_SETUP) { ran++ }
        assertFalse(navigator.isStartingSession.value)

        engine.isRunning.value = true
        assertEquals(0, ran)
    }

    @Test fun theActionIsDroppedByTheStartWatchdog() = runTest {
        val navigator = navigator()
        engine.onStart = {}
        var ran = 0
        navigator.trySharedSound(FREE_SETUP) { ran++ }
        assertTrue(navigator.isStartingSession.value)

        advanceTimeBy(20_001)
        assertFalse(navigator.isStartingSession.value)
        engine.isRunning.value = true
        assertEquals(0, ran)
    }

    // ---- Links ----------------------------------------------------------------------------

    private fun TestScope.linkNavigator(video: Video? = post) = navigator().apply {
        socialConfigured = { true }
        fetchVideo = { video }
    }

    @Test fun aChallengeLinkOpensThePostAsAChallenge() = runTest {
        val navigator = linkNavigator()
        assertTrue(navigator.openLink("https://handstrudel.com/watch?v=$videoId&reply=1"))
        assertEquals(DefaultAppNavigator.Sheet.Challenge(post), navigator.sheet.value)
        assertEquals(listOf("challenge_link_opened"), funnel)

        navigator.dismissSheet()
        assertTrue(navigator.openLink("handstrudel://reply/$videoId"))
        assertEquals(DefaultAppNavigator.Sheet.Challenge(post), navigator.sheet.value)
    }

    @Test fun aWatchLinkStillOpensThePlainPost() = runTest {
        val navigator = linkNavigator()
        assertTrue(navigator.openLink("https://handstrudel.com/watch?v=$videoId&invite=ABCD2345"))
        assertEquals(DefaultAppNavigator.Sheet.Post(post), navigator.sheet.value)
        assertTrue(funnel.isEmpty())
    }

    @Test fun aChallengeLinkToAMissingPostSaysSo() = runTest {
        val navigator = linkNavigator(video = null)
        assertTrue(navigator.openLink("handstrudel://reply/$videoId"))
        assertNull(navigator.sheet.value)
        assertEquals(DeepLinkRouter.POST_UNAVAILABLE, navigator.error.value?.message)
        assertTrue(funnel.isEmpty())
    }

    @Test fun inviteLinksAreCapturedBeforeAnythingOpens() = runTest {
        val navigator = linkNavigator()
        val captured = mutableListOf<String>()
        LinkHooks.inviteCapture = { url -> captured += url; url.contains("/invite") }

        assertTrue(navigator.openLink("https://handstrudel.com/invite?c=ABCD2345"))
        assertNull(navigator.sheet.value)

        // Not invite-only: the code is captured and the post still opens.
        val watch = "https://handstrudel.com/watch?v=$videoId&invite=ABCD2345"
        assertTrue(navigator.openLink(watch))
        assertEquals(DefaultAppNavigator.Sheet.Post(post), navigator.sheet.value)
        assertEquals(listOf("https://handstrudel.com/invite?c=ABCD2345", watch), captured)
    }

    @Test fun otherLinksAreNotOurs() = runTest {
        val navigator = linkNavigator()
        // Without an installed `LinkHooks.inviteCapture`, an invite link opens the app and does nothing.
        assertFalse(navigator.openLink("https://handstrudel.com/invite?c=ABCD2345"))
        assertFalse(navigator.openLink("https://example.com/watch?v=$videoId"))
        assertFalse(navigator.openLink("not a url"))
        assertNull(navigator.sheet.value)
    }

    // ---- Interface defaults: a fake navigator keeps compiling and behaves like 1.0.1 -------

    private class MinimalNavigator : AppNavigator {
        val opened = mutableListOf<SoundSetup>()
        override val destination: StateFlow<Destination> = MutableStateFlow(Destination.Music)
        override fun select(d: Destination) = Unit
        override fun startSession(setup: SoundSetup?, useCurrentSoundAsFallback: Boolean) = Unit
        override fun trySharedSound(setup: SoundSetup) {
            opened += setup
        }
        override fun prepareBacking(video: Video) = Unit
        override fun openPerformance(link: PerformanceLink) = Unit
        override fun showNotice(text: String, millis: Long) = Unit
        override fun showError(title: String, message: String) = Unit
    }

    @Test fun aFakeNavigatorJustOpensTheSound() {
        val navigator = MinimalNavigator()
        var ran = false
        navigator.trySharedSound(FREE_SETUP) { ran = true }
        navigator.start(PerformanceStart.Learn(LearnToPlayRequest.from(post)!!))
        navigator.start(PerformanceStart.Reply(ReplyTakeRequest.from(post)!!))
        navigator.start(PerformanceStart.Preset(FREE_SETUP))
        assertEquals(List(4) { FREE_SETUP }, navigator.opened)
        assertFalse(ran)
        assertNull(navigator.replyTarget.value)
        navigator.cancelReply()
        assertFalse(navigator.openLink("https://handstrudel.com/watch?v=$videoId"))
        navigator.changePlayInput(PlayInput.TOUCH)
    }
}
