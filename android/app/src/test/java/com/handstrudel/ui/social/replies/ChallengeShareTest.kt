package com.handstrudel.ui.social.replies

import com.handstrudel.app.AppAnalyticsEvent
import com.handstrudel.app.Funnel
import com.handstrudel.app.FunnelRecorder
import com.handstrudel.social.SeenRequest
import com.handstrudel.social.data.FeedService
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.fakeRest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * "Challenge a friend" once the share sheet reports back (1.0.2 #116; iOS `ChallengeShareSheet`
 * and its `ShareSheet` completion handler): which share's callback runs, and what a completed
 * share records. The chooser itself needs a device. Owner: growth.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChallengeShareTest {
    private val funnel = mutableListOf<String>()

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

    // ---- Which callback runs ----------------------------------------------------------------

    @Test fun aPickedTargetRunsTheSharesCallbackOnce() {
        val shares = PendingShares()
        var shared = 0
        val token = shares.begin { shared++ }

        assertTrue(shares.complete(token))
        assertEquals(1, shared)
        assertFalse("the chooser reports a pick once; a repeat counts nothing", shares.complete(token))
        assertEquals(1, shared)
    }

    @Test fun anUnknownOrMissingTokenRunsNothing() {
        val shares = PendingShares()
        var shared = 0
        assertFalse("nothing was ever shared", shares.complete("stray"))
        val token = shares.begin { shared++ }

        assertFalse(shares.complete(null))
        assertFalse(shares.complete("not-$token"))
        assertEquals(0, shared)
        assertTrue("the real share is still waiting", shares.complete(token))
        assertEquals(1, shared)
    }

    @Test fun aNewShareDropsTheCallbackOfOneThatWasGivenUp() {
        val shares = PendingShares()
        val ran = mutableListOf<String>()

        // The share sheet is closed without a pick, which reports nothing; then another share starts.
        val first = shares.begin { ran += "first" }
        val second = shares.begin { ran += "second" }
        val third = shares.begin { ran += "third" }
        assertNotEquals(first, second)
        assertNotEquals(second, third)

        assertFalse("its callback is gone, not kept for the life of the app", shares.complete(first))
        assertFalse(shares.complete(second))
        assertTrue(ran.isEmpty())
        assertTrue(shares.complete(third))
        assertEquals(listOf("third"), ran)
    }

    @Test fun aShareThatCouldNotStartIsForgotten() {
        val shares = PendingShares()
        var shared = 0

        // No app can take the share: nothing was shared, so nothing may be recorded later.
        val failed = shares.begin { shared++ }
        shares.cancel(failed)
        assertFalse(shares.complete(failed))

        // Forgetting an older share leaves the current one alone.
        val current = shares.begin { shared++ }
        shares.cancel(failed)
        assertTrue(shares.complete(current))
        assertEquals(1, shared)
    }

    // ---- What a completed share records -----------------------------------------------------

    @Test fun aCompletedChallengeIsCountedInTheFunnelAndOnThePost() = runTest {
        val id = UUID.fromString("AB12CD34-0000-4000-8000-00000000BEEF")
        val (rest, seen) = fakeRest(token = "jwt") { 200 to "null" }
        val feed = FeedService(rest)

        challengeShared(id, this) { feed.recordShare(it) }
        assertEquals("counted when the share completes, not when the request answers", listOf("challenge_link_shared"), funnel)
        advanceUntilIdle()

        val request: SeenRequest = seen.single()
        assertEquals("/rpc/record_video_share", request.path)
        assertEquals("POST", request.method)
        assertEquals(
            RestJson.parseToJsonElement("""{"target_video":"ab12cd34-0000-4000-8000-00000000beef"}"""),
            RestJson.parseToJsonElement(request.body ?: "null"),
        )
        assertEquals(listOf("challenge_link_shared"), funnel)
    }

    @Test fun aShareCountThatFailsIsIgnored() = runTest {
        val id = UUID.randomUUID()
        val (rest, seen) = fakeRest(token = "jwt") { 500 to """{"message":"boom"}""" }
        val feed = FeedService(rest)

        // iOS `try? await FeedService.recordShare`: the share happened either way.
        challengeShared(id, this) { feed.recordShare(it) }
        advanceUntilIdle()
        assertEquals(1, seen.size)
        assertEquals(listOf("challenge_link_shared"), funnel)

        var asked = 0
        challengeShared(id, this) { asked++; throw IllegalStateException("offline") }
        advanceUntilIdle()
        assertEquals(1, asked)
        assertEquals(listOf("challenge_link_shared", "challenge_link_shared"), funnel)
    }
}
