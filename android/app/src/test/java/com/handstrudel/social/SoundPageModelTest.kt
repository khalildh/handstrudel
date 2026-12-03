package com.handstrudel.social

import com.handstrudel.social.model.Video
import com.handstrudel.social.sound.SoundPageModel
import com.handstrudel.social.sound.SoundSummary
import com.handstrudel.social.sound.SoundTakeOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

/** The loading rules of iOS `SoundPageView.load(reset:)`. */
@OptIn(ExperimentalCoroutinesApi::class)
class SoundPageModelTest {
    private val sound = UUID.fromString("67000000-0000-0000-0000-000000000001")
    private val opened = video(id = UUID.fromString("67000000-0000-0000-0000-0000000000ab"))
    private val original = video(id = sound)

    private class Requests {
        val summaries = mutableListOf<UUID>()
        val videos = mutableListOf<UUID>()
        val takes = mutableListOf<Triple<UUID, SoundTakeOrder, Video?>>()
        val recorded = mutableListOf<Pair<Int, UUID>>()
    }

    private fun model(
        seen: Requests = Requests(),
        post: Video = opened,
        summary: suspend () -> SoundSummary? = { SoundSummary(sound, 30, sound) },
        loadVideo: suspend (UUID) -> Video? = { original },
        pageSize: Int = 2,
        takes: suspend (SoundTakeOrder, Video?) -> List<Video>,
    ) = SoundPageModel(
        post,
        loadSummary = { id -> seen.summaries += id; summary() },
        loadVideo = { id -> seen.videos += id; loadVideo(id) },
        loadTakes = { id, order, after -> seen.takes += Triple(id, order, after); takes(order, after) },
        recordCount = { count, id -> seen.recorded += count to id },
        pageSize = pageSize,
    )

    @Test fun theFirstLoadReadsTheSummaryTheOriginalAndTheTopTakes() = runTest {
        val seen = Requests()
        val page = listOf(video(), video())
        val model = model(seen) { _, _ -> page }
        model.load(reset = true)
        val state = model.state.value
        assertEquals(listOf(opened.id), seen.summaries)
        assertEquals(listOf(sound), seen.videos)
        assertEquals(listOf(Triple(sound, SoundTakeOrder.TOP, null)), seen.takes)
        assertEquals(listOf(30 to opened.id), seen.recorded)
        assertEquals(SoundSummary(sound, 30, sound), state.summary)
        assertTrue(state.summaryLoaded)
        assertSame(original, state.original)
        assertEquals(page, state.takes)
        assertTrue("A full page means there may be more", state.more)
        assertFalse(state.loading)
        assertFalse(state.failed)
    }

    @Test fun aPageOpenedFromTheOriginalDoesNotFetchItAgain() = runTest {
        val seen = Requests()
        val model = model(seen, post = original) { _, _ -> listOf(original) }
        model.load(reset = true)
        assertTrue(seen.videos.isEmpty())
        assertSame(original, model.state.value.original)
        assertFalse("A short page is the last one", model.state.value.more)
    }

    @Test fun aHiddenOriginalLeavesThePageWithoutOne() = runTest {
        val seen = Requests()
        val model = model(seen, summary = { SoundSummary(sound, 4, null) }) { _, _ -> listOf(opened) }
        model.load(reset = true)
        assertTrue(seen.videos.isEmpty())
        assertNull(model.state.value.original)
        assertEquals(4, model.state.value.summary?.takeCount)
        // The original exists on the server but this viewer can't see it.
        val gone = model(summary = { SoundSummary(sound, 4, sound) }, loadVideo = { null }) { _, _ -> listOf(opened) }
        gone.load(reset = true)
        assertNull(gone.state.value.original)
        assertFalse(gone.state.value.failed)
    }

    @Test fun aPostTheViewerCannotSeeShowsAnEmptyPage() = runTest {
        val seen = Requests()
        val model = model(seen, summary = { null }) { _, _ -> error("no sound to page") }
        model.load(reset = true)
        val state = model.state.value
        assertTrue(state.summaryLoaded)
        assertNull(state.summary)
        assertTrue(seen.takes.isEmpty())
        assertTrue(seen.recorded.isEmpty())
        assertTrue(state.takes.isEmpty())
        assertFalse(state.failed)
        assertFalse(state.loading)
    }

    @Test fun theNextPageStartsAfterTheLastTakeAndSkipsOnesAlreadyShown() = runTest {
        val seen = Requests()
        val a = video(); val b = video(); val c = video()
        val model = model(seen) { _, after -> if (after == null) listOf(a, b) else listOf(b, c) }
        model.load(reset = true)
        model.load(reset = false)
        assertEquals(listOf(a, b, c), model.state.value.takes)
        assertEquals(listOf(null, b), seen.takes.map { it.third })
        assertEquals(1, seen.summaries.size)
        assertTrue(model.state.value.more)
    }

    @Test fun thereIsNoNextPageAfterAShortOne() = runTest {
        val seen = Requests()
        val model = model(seen) { _, _ -> listOf(video()) }
        model.load(reset = true)
        model.load(reset = false)
        assertEquals(1, seen.takes.size)
    }

    @Test fun aSecondRequestForTheNextPageWaitsForTheFirst() = runTest {
        val seen = Requests()
        val gate = CompletableDeferred<List<Video>>()
        val model = model(seen) { _, after -> if (after == null) listOf(video(), video()) else gate.await() }
        model.load(reset = true)
        val first = launch { model.load(reset = false) }
        runCurrent()
        assertTrue(model.state.value.loading)
        model.load(reset = false)
        assertEquals("Only one request for page two", 2, seen.takes.size)
        gate.complete(listOf(video()))
        first.join()
        assertEquals(3, model.state.value.takes.size)
        assertFalse(model.state.value.loading)
    }

    @Test fun changingTheOrderStartsOverAndDropsAPageStillInFlight() = runTest {
        val seen = Requests()
        val stale = CompletableDeferred<List<Video>>()
        val top = listOf(video(), video())
        val recent = listOf(video())
        val model = model(seen) { order, after ->
            when {
                order == SoundTakeOrder.RECENT -> recent
                after == null -> top
                else -> stale.await()
            }
        }
        model.load(reset = true)
        val pageTwo = launch { model.load(reset = false) }
        runCurrent()
        model.setOrder(SoundTakeOrder.RECENT)
        model.load(reset = true)
        assertEquals(recent, model.state.value.takes)
        assertFalse(model.state.value.loading)
        stale.complete(listOf(video(), video()))
        pageTwo.join()
        assertEquals("The Top page that arrived late is not appended to Recent", recent, model.state.value.takes)
        assertFalse(model.state.value.more)
        assertFalse(model.state.value.loading)
        assertEquals(SoundTakeOrder.RECENT, model.state.value.order)
        assertEquals(SoundTakeOrder.RECENT, seen.takes[2].second)
    }

    @Test fun aFailedPageOffersARetryThatKeepsTheSummary() = runTest {
        val seen = Requests()
        var offline = true
        val page = listOf(video())
        val model = model(seen) { _, _ -> if (offline) throw IOException("offline") else page }
        model.load(reset = true)
        assertTrue(model.state.value.failed)
        assertFalse(model.state.value.loading)
        assertTrue(model.state.value.takes.isEmpty())
        offline = false
        model.load(reset = true)
        assertFalse(model.state.value.failed)
        assertEquals(page, model.state.value.takes)
        assertEquals("The summary is read once", 1, seen.summaries.size)
    }

    @Test fun aFailedSummaryIsReadAgainOnRetry() = runTest {
        val seen = Requests()
        var offline = true
        val model = model(seen, summary = { if (offline) throw IOException("offline") else SoundSummary(sound, 1, null) }) { _, _ -> listOf(opened) }
        model.load(reset = true)
        assertTrue(model.state.value.failed)
        assertFalse(model.state.value.summaryLoaded)
        offline = false
        model.load(reset = true)
        assertEquals(2, seen.summaries.size)
        assertFalse(model.state.value.failed)
        assertEquals(listOf(opened), model.state.value.takes)
    }

    @Test fun whenTheOriginalCannotBeFetchedTheRetryShowsTheTakesWithoutIt() = runTest {
        val seen = Requests()
        val model = model(seen, loadVideo = { throw IOException("offline") }) { _, _ -> listOf(opened) }
        model.load(reset = true)
        assertTrue(model.state.value.failed)
        assertTrue(model.state.value.summaryLoaded)
        model.load(reset = true)
        assertFalse(model.state.value.failed)
        assertNull(model.state.value.original)
        assertEquals(listOf(opened), model.state.value.takes)
        assertEquals("As on iOS, the original is asked for once", 1, seen.videos.size)
    }

    @Test fun aFailedNextPageKeepsTheTakesAlreadyShown() = runTest {
        val first = listOf(video(), video())
        val model = model { _, after -> if (after == null) first else throw IOException("offline") }
        model.load(reset = true)
        model.load(reset = false)
        assertEquals(first, model.state.value.takes)
        assertTrue(model.state.value.failed)
        assertFalse(model.state.value.loading)
    }

    @Test fun aCancelledLoadIsNotAFailure() = runTest {
        val gate = CompletableDeferred<List<Video>>()
        val model = model { _, _ -> gate.await() }
        val load = launch { model.load(reset = true) }
        runCurrent()
        assertTrue(model.state.value.loading)
        load.cancelAndJoin()
        assertFalse(model.state.value.loading)
        assertFalse(model.state.value.failed)
    }
}
