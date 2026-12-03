package com.handstrudel.ui.nav

import com.handstrudel.social.model.LearnToPlayRequest
import com.handstrudel.social.model.Video
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.social.feed.start
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * The navigator's "Learn to play" half ([LearnFlow], 1.0.2 #104). Owner: stage.
 *
 * As the seams commit leaves it, the lesson is a stub and "Learn to play" just opens the post's
 * sound. Stage extends this file with the lesson load (spec 2.2).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LearnFlowTest {
    private val engine = FakeSessionEngine()
    private val post = Video(
        id = UUID.fromString("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b"), userId = UUID(1, 1), videoKey = "v", thumbKey = "t",
        caption = "", likeCount = 0, createdAt = "2026-01-01T00:00:00Z", soundSetup = FREE_SETUP, username = "maker",
        hasNoteTrack = true,
    )

    @Test fun learnToPlayOpensThePostsSound() = runTest {
        val navigator = testNavigator(navigatorServices(engine))
        navigator.start(PerformanceStart.Learn(LearnToPlayRequest.from(post)!!))
        assertEquals(listOf(FREE_SETUP), engine.applied)
        assertTrue(engine.isRunning.value)
        assertEquals(Destination.Music, navigator.destination.value)
        assertNull(navigator.error.value)
    }

    @Test fun aLessonNeverStartsInASessionThatWasAlreadyRunning() = runTest {
        val navigator = testNavigator(navigatorServices(engine))
        navigator.startSession()
        navigator.learnToPlay(LearnToPlayRequest.from(post)!!)
        assertEquals(DefaultAppNavigator.CLOSE_SESSION_FIRST, navigator.error.value?.message)
        assertTrue(engine.applied.isEmpty())
    }
}
