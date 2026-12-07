package com.handstrudel.listen

import com.handstrudel.social.data.RestJson
import com.handstrudel.social.listen.ListenCloseSignals
import com.handstrudel.social.listen.ListenController
import com.handstrudel.social.listen.ListenCursor
import com.handstrudel.social.listen.ListenEngine
import com.handstrudel.social.listen.ListenError
import com.handstrudel.social.listen.ListenMode
import com.handstrudel.social.listen.ListenPostState
import com.handstrudel.social.listen.ListenQueue
import com.handstrudel.social.listen.ListenRoute
import com.handstrudel.social.listen.ListenServicing
import com.handstrudel.social.listen.ListenSource
import com.handstrudel.social.listen.ListenTrack
import com.handstrudel.support.SharedFiles
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/** The single Listen instance (docs/listen.md 3.6, 7.4): hosting, pushes, close rules, cleanup. */
class ListenControllerTest {
    private val sample: List<ListenTrack> = RestJson.decodeFromString(
        Json.parseToJsonElement(SharedFiles.file("shared/listen/contract.json").readText()).jsonObject.getValue("sample_page").toString(),
    )
    private val creator = UUID.fromString("00000000-0000-4000-8000-0000000000a1")

    private class FakeEngine : ListenEngine {
        val rendered = mutableListOf<ListenQueue>()
        var released = false
        override fun render(queue: ListenQueue) { rendered += queue }
        override fun position(): Pair<Double, Double?> = 1.5 to 42.0
        override fun seekTo(seconds: Double) = Unit
        override fun release() { released = true }
    }

    private class FakeService(private val pages: Map<ListenMode, List<ListenTrack>>, private val off: Boolean = false) : ListenServicing {
        override suspend fun tracks(source: ListenSource, cursor: ListenCursor?, limit: Int): List<ListenTrack> {
            if (off) throw ListenError.Off
            return if (cursor == null) pages[source.mode].orEmpty() else emptyList()
        }
        override suspend fun includePosts(user: UUID) = true
        override suspend fun hasAnyPosts(user: UUID): Boolean? = false
        override suspend fun setIncludePosts(include: Boolean) = Unit
        override suspend fun postState(video: UUID): ListenPostState? = null
        override suspend fun setPostExcluded(video: UUID, excluded: Boolean) = Unit
        override suspend fun hasFollows(user: UUID) = false
    }

    @Before @After fun reset() = ListenController.resetForTests()

    @Test fun closedByDefault() {
        assertFalse(ListenController.isOpen.value)
        assertNull(ListenController.hostToken.value)
        assertTrue(ListenController.stack.value.isEmpty())
    }

    @Test fun onlyTheOpeningHostRenders() {
        assertTrue(ListenController.open("feed"))
        assertEquals("feed", ListenController.hostToken.value)
        assertEquals(listOf<ListenRoute>(ListenRoute.Home), ListenController.stack.value)
    }

    @Test fun aSecondOpenPushesInsteadOfOpeningAnotherHost() {
        ListenController.open("feed")
        val route = ListenRoute.Creator(creator, "lina")
        assertFalse(ListenController.open("creator-x", route))
        assertEquals("feed", ListenController.hostToken.value)
        assertEquals(listOf(ListenRoute.Home, route), ListenController.stack.value)
        // The same screen twice in a row is not pushed again.
        ListenController.push(route)
        assertEquals(2, ListenController.stack.value.size)
    }

    @Test fun backPopsThenCloses() {
        ListenController.open("feed")
        ListenController.push(ListenRoute.Creator(creator, "lina"))
        ListenController.back()
        assertTrue(ListenController.isOpen.value)
        assertEquals(listOf<ListenRoute>(ListenRoute.Home), ListenController.stack.value)
        ListenController.back()
        assertFalse(ListenController.isOpen.value)
        assertNull(ListenController.hostToken.value)
    }

    @Test fun closeRules() {
        val base = ListenCloseSignals(sheet = null, destination = "Feed", engineRunning = false)
        assertFalse(ListenController.shouldClose(base, base))
        // A root sheet appears (deep link, push tap, openPerformance).
        assertTrue(ListenController.shouldClose(base, base.copy(sheet = "post")))
        // A different root sheet replaces one that was already up.
        assertTrue(ListenController.shouldClose(base.copy(sheet = "post"), base.copy(sheet = "comments")))
        // A sheet going away is not a reason to close.
        assertFalse(ListenController.shouldClose(base.copy(sheet = "post"), base))
        // The destination changes (prepareBacking → Music).
        assertTrue(ListenController.shouldClose(base, base.copy(destination = "Music")))
        // The engine starts running; stopping is not a reason.
        assertTrue(ListenController.shouldClose(base, base.copy(engineRunning = true)))
        assertFalse(ListenController.shouldClose(base.copy(engineRunning = true), base))
        // A root error alert appears (a deep link that failed); one going away is not a reason.
        assertTrue(ListenController.shouldClose(base, base.copy(error = "link failed")))
        assertFalse(ListenController.shouldClose(base.copy(error = "link failed"), base))
    }

    @Test fun theEngineIsCreatedOnFirstPlayAndReleasedOnClose() {
        val engines = mutableListOf<FakeEngine>()
        ListenController.engineFactory = { FakeEngine().also { engines += it } }
        ListenController.open("feed")
        assertTrue(engines.isEmpty())
        ListenController.dispatch { it.play(sample, 1, ListenSource(ListenMode.LATEST), hasMore = false) }
        assertEquals(1, engines.size)
        assertEquals(1, engines[0].rendered.last().index)
        assertEquals(1.5 to 42.0, ListenController.position())
        ListenController.dispatch { it.next() }
        assertEquals(1, engines.size)
        ListenController.close()
        assertTrue(engines[0].released)
        assertNull(ListenController.queue.value.current)
        assertEquals(0.0 to null, ListenController.position())
    }

    @Test fun nothingPlaysWhileClosed() {
        val engines = mutableListOf<FakeEngine>()
        ListenController.engineFactory = { FakeEngine().also { engines += it } }
        ListenController.dispatch { it.play(sample, 0, ListenSource(ListenMode.LATEST), hasMore = false) }
        assertTrue(engines.isEmpty())
    }

    @Test fun likesAreKeptForTheHostAndReachLoadedLists() = runBlocking {
        ListenController.service = FakeService(mapOf(ListenMode.LATEST to sample))
        ListenController.open("feed")
        val list = ListenController.list(ListenSource(ListenMode.LATEST))
        list.refresh(viewer = null)
        assertEquals(3, list.tracks.value.size)
        ListenController.applyLike(sample[0].id, liked = true, count = 13)
        assertTrue(list.tracks.value[0].likedByMe)
        assertEquals(13, list.tracks.value[0].likeCount)
        ListenController.close()
        val changes = ListenController.takeCloseChanges().likes
        assertEquals(true, changes[sample[0].id]?.liked)
        assertEquals(13, changes[sample[0].id]?.count)
        assertTrue(ListenController.takeCloseChanges().isEmpty)
    }

    @Test fun blockAndReportLeaveListsAndQueue() = runBlocking {
        ListenController.engineFactory = { FakeEngine() }
        ListenController.service = FakeService(mapOf(ListenMode.LATEST to sample, ListenMode.TOP to sample))
        ListenController.open("feed")
        val latest = ListenController.list(ListenSource(ListenMode.LATEST))
        val top = ListenController.list(ListenSource(ListenMode.TOP))
        latest.refresh(null)
        top.refresh(null)
        ListenController.dispatch { it.play(latest.tracks.value, 0, latest.source, hasMore = false) }

        ListenController.removeTrack(sample[1].id)
        assertTrue(latest.tracks.value.none { it.id == sample[1].id })
        assertTrue(top.tracks.value.none { it.id == sample[1].id })
        assertTrue(ListenController.queue.value.tracks.none { it.id == sample[1].id })

        ListenController.removeCreator(creator)
        assertTrue(latest.tracks.value.isEmpty())
        assertTrue(ListenController.queue.value.tracks.isEmpty())
        assertFalse(ListenController.queue.value.playing)

        // The host's feed drops them too when Listen closes.
        ListenController.close()
        val changes = ListenController.takeCloseChanges()
        assertEquals(setOf(sample[1].id), changes.reported)
        assertEquals(setOf(creator), changes.blocked)
    }

    @Test fun listenOffStopsAndShowsUnavailable() = runBlocking {
        ListenController.service = FakeService(emptyMap(), off = true)
        ListenController.open("feed")
        val list = ListenController.list(ListenSource(ListenMode.TOP))
        list.refresh(null)
        assertTrue(ListenController.off.value)
        assertEquals(ListenError.Off, list.error.value)
        // Opening again later starts fresh.
        ListenController.close()
        ListenController.open("feed")
        assertFalse(ListenController.off.value)
    }

    @Test fun listsAreForgottenOnClose() {
        ListenController.open("feed")
        val first = ListenController.list(ListenSource(ListenMode.TOP))
        assertTrue(first === ListenController.list(ListenSource(ListenMode.TOP)))
        ListenController.close()
        ListenController.open("feed")
        assertFalse(first === ListenController.list(ListenSource(ListenMode.TOP)))
    }
}
