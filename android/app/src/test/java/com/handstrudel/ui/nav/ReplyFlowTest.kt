package com.handstrudel.ui.nav

import com.handstrudel.app.AppAnalyticsEvent
import com.handstrudel.app.Funnel
import com.handstrudel.app.FunnelRecorder
import com.handstrudel.social.model.ReplyTakeRequest
import com.handstrudel.social.model.ReplyTarget
import com.handstrudel.social.model.Video
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.social.feed.start
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * The navigator's "Reply with a take" half ([ReplyFlow], 1.0.2 #116; iOS `pendingReply` /
 * `replyTarget`). Owner: growth. The flow is complete from the seams commit; "kept through the
 * unlock screen" can only be tested once store's `LockedSoundFlow` offers the unlock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReplyFlowTest {
    private val engine = FakeSessionEngine()
    private val funnel = mutableListOf<String>()
    private val videoId = UUID.fromString("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b")
    private val post = Video(
        id = videoId, userId = UUID(1, 1), videoKey = "v", thumbKey = "t", caption = "", likeCount = 0,
        createdAt = "2026-01-01T00:00:00Z", soundSetup = FREE_SETUP, username = "maker",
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
    }

    @Test fun theReplyTargetIsSetOnlyOnceTheSessionRunsAndClearedWhenItStops() = runTest {
        val navigator = testNavigator(navigatorServices(engine))
        engine.onStart = {}
        navigator.replyWithTake(ReplyTakeRequest.from(post)!!)
        assertEquals(listOf("reply_started"), funnel)
        assertNull(navigator.replyTarget.value)

        engine.isRunning.value = true
        assertEquals(ReplyTarget(videoId, "maker"), navigator.replyTarget.value)

        engine.stop()
        assertNull(navigator.replyTarget.value)

        // An ordinary session afterwards answers nothing.
        engine.onStart = { engine.isRunning.value = true }
        navigator.startSession()
        assertNull(navigator.replyTarget.value)
    }

    @Test fun cancellingAReplyKeepsTheSession() = runTest {
        val navigator = testNavigator(navigatorServices(engine))
        navigator.start(PerformanceStart.Reply(ReplyTakeRequest.from(post)!!))
        assertEquals(videoId, navigator.replyTarget.value?.videoId)

        navigator.cancelReply()
        assertNull(navigator.replyTarget.value)
        assertTrue(engine.isRunning.value)
    }

    @Test fun aReplyIsDroppedWhenItsSessionCannotStart() = runTest {
        val navigator = testNavigator(navigatorServices(engine))
        navigator.startSession()
        navigator.replyWithTake(ReplyTakeRequest.from(post)!!)
        assertEquals(DefaultAppNavigator.CLOSE_SESSION_FIRST, navigator.error.value?.message)
        assertNull(navigator.replyTarget.value)

        engine.stop()
        navigator.startSession()
        assertNull(navigator.replyTarget.value)
    }

    @Test fun aReplyToASoundThatCannotBeOpenedIsDropped() = runTest {
        val navigator = testNavigator(navigatorServices(engine))
        navigator.replyWithTake(ReplyTakeRequest(ReplyTarget(videoId, "maker"), INVALID_SETUP))
        assertEquals(DefaultAppNavigator.SETUP_UNAVAILABLE, navigator.error.value?.message)

        navigator.startSession()
        assertTrue(engine.isRunning.value)
        assertNull(navigator.replyTarget.value)
    }
}
