package com.handstrudel.listen

import com.handstrudel.social.listen.ListenController
import com.handstrudel.social.listen.ListenCursor
import com.handstrudel.social.listen.ListenEngine
import com.handstrudel.social.listen.ListenMode
import com.handstrudel.social.listen.ListenPlayer
import com.handstrudel.social.listen.ListenPlayer.SyncPlan
import com.handstrudel.social.listen.ListenPostState
import com.handstrudel.social.listen.ListenQueue
import com.handstrudel.social.listen.ListenServicing
import com.handstrudel.social.listen.ListenSource
import com.handstrudel.social.listen.ListenTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/**
 * Paging through [ListenController] (keyset cursors kept from the page as received, the queue's
 * own paging) and the [ListenPlayer] playlist sync decisions.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ListenPagingTest {
    private val creator = UUID.fromString("00000000-0000-4000-8000-0000000000a1")

    private fun track(n: Int, likes: Int) = ListenTrack(
        id = UUID(0x11571L, n.toLong()), userId = creator, username = "lina", videoKey = "v/$n.mp4",
        likeCount = likes, createdAt = "2026-11-0${n}T10:00:00+00:00",
    )

    private val a = track(1, likes = 5)
    private val b = track(2, likes = 3)
    private val c = track(3, likes = 1)

    /** Answers with [pages] in order (the last one repeats) and records every cursor asked for. */
    private class ScriptedService(private val pages: List<List<ListenTrack>>) : ListenServicing {
        val cursors = mutableListOf<ListenCursor?>()
        override suspend fun tracks(source: ListenSource, cursor: ListenCursor?, limit: Int): List<ListenTrack> {
            cursors += cursor
            return pages[minOf(cursors.size - 1, pages.size - 1)]
        }
        override suspend fun includePosts(user: UUID) = true
        override suspend fun hasAnyPosts(user: UUID): Boolean? = false
        override suspend fun setIncludePosts(include: Boolean) = Unit
        override suspend fun postState(video: UUID): ListenPostState? = null
        override suspend fun setPostExcluded(video: UUID, excluded: Boolean) = Unit
        override suspend fun hasFollows(user: UUID) = false
    }

    private class SilentEngine : ListenEngine {
        override fun render(queue: ListenQueue) = Unit
        override fun position(): Pair<Double, Double?> = 0.0 to null
        override fun seekTo(seconds: Double) = Unit
        override fun release() = Unit
    }

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        ListenController.resetForTests()
        ListenController.pageSize = 2
        ListenController.engineFactory = { SilentEngine() }
    }

    @After fun tearDown() {
        ListenController.resetForTests()
        Dispatchers.resetMain()
    }

    @Test fun aLikeOnTheLastTopRowDoesNotMoveTheListCursor() = runBlocking {
        val service = ScriptedService(listOf(listOf(a, b), listOf(c)))
        ListenController.service = service
        ListenController.open("feed")
        val top = ListenController.list(ListenSource(ListenMode.TOP))
        top.refresh(viewer = null)
        // Liking the last row changes its like count locally (3 → 4).
        ListenController.applyLike(b.id, liked = true, count = 4)
        assertEquals(4, top.tracks.value.last().likeCount)
        top.loadMore()
        // The next page starts after b as the server listed it, not after the edited row.
        assertEquals(ListenCursor(3, b.createdAt, b.id), service.cursors[1])
        assertEquals(listOf(a, b.copy(likedByMe = true, likeCount = 4), c), top.tracks.value)
    }

    @Test fun removingTheLastRowDoesNotMoveTheListCursor() = runBlocking {
        val service = ScriptedService(listOf(listOf(a, b), listOf(c)))
        ListenController.service = service
        ListenController.open("feed")
        val top = ListenController.list(ListenSource(ListenMode.TOP))
        top.refresh(viewer = null)
        ListenController.removeTrack(b.id)
        top.loadMore()
        assertEquals(ListenCursor(3, b.createdAt, b.id), service.cursors[1])
        assertEquals(listOf(a, c), top.tracks.value)
    }

    @Test fun theQueuePagesFromTheListCursorAfterALike() = runBlocking {
        // Page 1 for the list; the queue's prefetch then gets c.
        val service = ScriptedService(listOf(listOf(a, b), listOf(c)))
        ListenController.service = service
        ListenController.open("feed")
        val top = ListenController.list(ListenSource(ListenMode.TOP))
        top.refresh(viewer = null)
        ListenController.applyLike(b.id, liked = false, count = 2)
        val list = top.tracks.value
        ListenController.dispatch { it.play(list, 1, top.source, top.hasMore.value, top.nextCursor) }
        assertEquals(ListenCursor(3, b.createdAt, b.id), service.cursors[1])
        assertEquals(listOf(a.id, b.id, c.id), ListenController.queue.value.tracks.map { it.id })
    }

    @Test fun aPageOfRepeatsDoesNotStallAutoAdvance() = runBlocking {
        // 1: the list's first page. 2: the queue's prefetch (repeats). 3: the page asked for at
        // the end of the queue (repeats again, a full page). 4: a new track.
        val service = ScriptedService(listOf(listOf(a, b), listOf(a, b), listOf(b, a), listOf(c)))
        ListenController.service = service
        ListenController.open("feed")
        val top = ListenController.list(ListenSource(ListenMode.TOP))
        top.refresh(viewer = null)
        ListenController.dispatch { it.play(top.tracks.value, 1, top.source, top.hasMore.value, top.nextCursor) }
        assertEquals(2, service.cursors.size)
        assertFalse(ListenController.queue.value.wantsMore)

        // The last track ends: the queue waits for the next page, which only repeats.
        ListenController.dispatch { it.ended() }
        val q = ListenController.queue.value
        assertEquals(4, service.cursors.size)
        // Each request starts after the last page as received, so repeats still make progress.
        assertEquals(ListenCursor(5, a.createdAt, a.id), service.cursors[3])
        assertEquals(c.id, q.current?.id)
        assertTrue(q.playing)
        assertFalse(q.waitingAtEnd)
    }

    @Test fun hostDisposalClosesListenOnlyForTheRenderingHost() {
        ListenController.open("account")
        ListenController.dispatch { it.play(listOf(a, b), 0, ListenSource(ListenMode.LATEST), hasMore = false) }
        // Another host leaving composition changes nothing.
        ListenController.hostDisposed("feed")
        assertTrue(ListenController.isOpen.value)
        // The rendering host leaving composition (Account → Music) closes Listen and stops playback.
        ListenController.hostDisposed("account")
        assertFalse(ListenController.isOpen.value)
        assertEquals(null, ListenController.queue.value.current)
    }

    @Test fun playlistSyncPlans() {
        assertEquals(SyncPlan.Unchanged, ListenPlayer.syncPlan(listOf("a", "b"), listOf("a", "b")))
        // A page arrived: append, the playing item is untouched.
        assertEquals(SyncPlan.Append(2), ListenPlayer.syncPlan(listOf("a", "b"), listOf("a", "b", "c")))
        // Report / Block / 404: remove in place, highest index first.
        assertEquals(SyncPlan.Remove(listOf(3, 1)), ListenPlayer.syncPlan(listOf("a", "b", "c", "d"), listOf("a", "c")))
        // A different list was tapped, or the playlist is empty: replace.
        assertEquals(SyncPlan.Replace, ListenPlayer.syncPlan(listOf("a", "b"), listOf("x", "y")))
        assertEquals(SyncPlan.Replace, ListenPlayer.syncPlan(emptyList(), listOf("a")))
        assertEquals(SyncPlan.Replace, ListenPlayer.syncPlan(listOf("a", "b"), listOf("b", "a")))
    }

    @Test fun subsequence() {
        assertTrue(ListenPlayer.isSubsequence(listOf("a", "c"), listOf("a", "b", "c")))
        assertTrue(ListenPlayer.isSubsequence(emptyList(), listOf("a")))
        assertFalse(ListenPlayer.isSubsequence(listOf("c", "a"), listOf("a", "b", "c")))
        assertFalse(ListenPlayer.isSubsequence(listOf("a", "x"), listOf("a", "b")))
    }
}
