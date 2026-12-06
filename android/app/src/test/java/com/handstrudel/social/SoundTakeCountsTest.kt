package com.handstrudel.social

import com.handstrudel.social.sound.SoundTakeCount
import com.handstrudel.social.sound.SoundTakeCounts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

/** iOS `SoundTakeCounts`: rows ask as they appear; requests made together share one batch. */
@OptIn(ExperimentalCoroutinesApi::class)
class SoundTakeCountsTest {
    private fun ids(n: Int) = List(n) { UUID.randomUUID() }

    @Test fun requestsMadeTogetherShareOneCallAfterEightyMilliseconds() = runTest {
        val calls = mutableListOf<List<UUID>>()
        val counts = SoundTakeCounts(backgroundScope, load = { batch -> calls += batch; batch.map { SoundTakeCount(it, 3) } })
        val posts = ids(3)
        posts.forEach(counts::request)
        advanceTimeBy(79); runCurrent()
        assertTrue("Still collecting", calls.isEmpty())
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(posts), calls)
        assertEquals(posts.associateWith { 3 }, counts.counts.value)
        assertEquals(80L, SoundTakeCounts.DELAY_MS)
    }

    @Test fun aPostIsAskedAboutOncePerSession() = runTest {
        val calls = mutableListOf<List<UUID>>()
        val counts = SoundTakeCounts(backgroundScope, load = { batch -> calls += batch; batch.map { SoundTakeCount(it, 5) } })
        val post = UUID.randomUUID()
        counts.request(post)
        counts.request(post)
        advanceTimeBy(80); runCurrent()
        assertEquals(listOf(listOf(post)), calls)
        // The row scrolling back on screen asks again: answered from the cache.
        counts.request(post)
        advanceTimeBy(1_000); runCurrent()
        assertEquals(1, calls.size)
        assertEquals(5, counts.counts.value[post])
    }

    @Test fun aSoundPageSummaryRecordsItsCountDirectly() = runTest {
        val counts = SoundTakeCounts(backgroundScope, load = { emptyList() })
        val post = UUID.randomUUID()
        counts.record(142, post)
        assertEquals(mapOf(post to 142), counts.counts.value)
        counts.record(143, post)
        assertEquals(143, counts.counts.value[post])
    }

    @Test fun moreThanFiftyPostsGoOutFiftyAtATime() = runTest {
        val calls = mutableListOf<List<UUID>>()
        val counts = SoundTakeCounts(backgroundScope, load = { batch -> calls += batch; batch.map { SoundTakeCount(it, 2) } })
        val posts = ids(120)
        posts.forEach(counts::request)
        advanceTimeBy(80); runCurrent()
        assertEquals(listOf(50, 50, 20), calls.map { it.size })
        assertEquals(posts, calls.flatten())
        assertEquals(120, counts.counts.value.size)
    }

    @Test fun aFailedBatchDoesNotPoisonLaterOnes() = runTest {
        val calls = mutableListOf<List<UUID>>()
        var failing = true
        val counts = SoundTakeCounts(backgroundScope, load = { batch ->
            calls += batch
            if (failing) throw IOException("offline")
            batch.map { SoundTakeCount(it, 4) }
        })
        val first = UUID.randomUUID()
        counts.request(first)
        advanceTimeBy(80); runCurrent()
        assertTrue(counts.counts.value.isEmpty())

        failing = false
        val second = UUID.randomUUID()
        counts.request(second)
        // Like iOS, the post whose batch failed is not asked about again.
        counts.request(first)
        advanceTimeBy(80); runCurrent()
        assertEquals(listOf(listOf(first), listOf(second)), calls)
        assertEquals(mapOf(second to 4), counts.counts.value)
    }

    @Test fun oneFailedBatchOfSeveralLeavesTheOthersCounted() = runTest {
        var call = 0
        val counts = SoundTakeCounts(backgroundScope, load = { batch ->
            if (call++ == 0) throw IOException("offline")
            batch.map { SoundTakeCount(it, 9) }
        })
        val posts = ids(60)
        posts.forEach(counts::request)
        advanceTimeBy(80); runCurrent()
        assertEquals(posts.drop(50).toSet(), counts.counts.value.keys)
    }

    @Test fun postsThatAppearWhileABatchIsInFlightGoInTheNextOne() = runTest {
        val calls = mutableListOf<List<UUID>>()
        val gate = CompletableDeferred<Unit>()
        val counts = SoundTakeCounts(backgroundScope, load = { batch ->
            calls += batch
            if (calls.size == 1) gate.await()
            batch.map { SoundTakeCount(it, 1) }
        })
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        counts.request(first)
        advanceTimeBy(80); runCurrent()
        counts.request(second)
        advanceTimeBy(80); runCurrent()
        assertEquals(listOf(listOf(first), listOf(second)), calls)
        assertEquals(mapOf(second to 1), counts.counts.value)
        gate.complete(Unit); runCurrent()
        assertEquals(mapOf(first to 1, second to 1), counts.counts.value)
    }

    @Test fun postsTheServerDoesNotAnswerForGetNoCount() = runTest {
        val counts = SoundTakeCounts(backgroundScope, load = { batch -> listOf(SoundTakeCount(batch.first(), 6)) })
        val posts = ids(2)
        posts.forEach(counts::request)
        advanceTimeBy(80); runCurrent()
        assertEquals(mapOf(posts[0] to 6), counts.counts.value)
    }
}
