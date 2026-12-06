package com.handstrudel.social.moderation

import com.handstrudel.social.SeenRequest
import com.handstrudel.social.SocialConfig
import com.handstrudel.social.data.HttpTransport
import com.handstrudel.social.data.RestResponse
import com.handstrudel.social.data.SupabaseRest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * The loading rules of the moderation screens (1.0.2 #119; the `@State` logic of iOS
 * `ModerationView`, `ModerationDetailView` and `ModerationLogView`). Owner: growth.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModerationStateTest {
    private val queuePath = "/rpc/moderation_queue"
    private val mediaPath = "/functions/v1/moderation-media"
    private val reportsPath = "/rpc/moderation_item_reports"
    private val logPath = "/rpc/moderation_log"

    /** A fake server whose answers may suspend, to hold a request open. */
    private fun server(respond: suspend (SeenRequest) -> Pair<Int, String>): Pair<ModerationService, MutableList<SeenRequest>> {
        val seen = mutableListOf<SeenRequest>()
        val transport = HttpTransport { request ->
            val r = SeenRequest(request)
            seen += r
            val (status, body) = respond(r)
            RestResponse(status, body)
        }
        return ModerationService(SupabaseRest("https://example.test", "anon-key", transport) { null }) to seen
    }

    private fun SeenRequest.json(): JsonObject = Json.parseToJsonElement(body!!).jsonObject
    private fun SeenRequest.string(name: String): String? = json()[name]?.jsonPrimitive?.content
    private fun SeenRequest.int(name: String): Int = json()[name]!!.jsonPrimitive.int
    private fun SeenRequest.videoIds(): List<String> = json()["videoIds"]!!.jsonArray.map { it.jsonPrimitive.content }

    private fun mediaJson(vararg videos: UUID): String =
        videos.joinToString(",", """{"media":{""", "}}") { """"$it":{"video":"https://signed.test/$it.mp4","thumb":"https://signed.test/$it.jpg"}""" }

    // ---- Queue ----

    @Test fun theQueueOpensLoadingSoItNeverFlashesEmpty() {
        val state = ModerationQueueModel(server { 200 to "[]" }.first).state.value
        assertTrue(state.loading)
        assertFalse(state.showsEmpty)
        assertEquals(ModerationFilter.OPEN, state.filter)
        assertEquals(ModerationSort.NEWEST, state.sort)
    }

    @Test fun reloadShowsThePageAndItsSignedMedia() = runTest {
        val hidden = numbered(1)
        val visible = numbered(2)
        val (service, seen) = server { request ->
            when (request.path) {
                queuePath -> 200 to "[${queueRow(target = hidden, video = numbered(11), state = "auto_hidden")},${queueRow(target = visible, video = numbered(12))}]"
                mediaPath -> 200 to mediaJson(numbered(11))
                else -> 404 to "{}"
            }
        }
        val model = ModerationQueueModel(service)
        model.reload()

        val state = model.state.value
        assertEquals(listOf(hidden, visible), state.items.map { it.targetId })
        assertFalse(state.loading)
        assertNull(state.error)
        assertFalse("a short page is the last one", state.canLoadMore)
        assertFalse(state.showsEmpty)
        // The hidden post only shows through its signed URL; the visible one falls back to the public worker.
        assertEquals("https://signed.test/${numbered(11)}.jpg", state.thumbUrl(state.items[0]))
        assertEquals(SocialConfig.mediaUrl("thumbs/t.jpg"), state.thumbUrl(state.items[1]))

        assertEquals(listOf(queuePath, mediaPath), seen.map { it.path })
        assertEquals("open", seen[0].string("queue_filter"))
        assertEquals("newest", seen[0].string("sort_by"))
        assertEquals(0, seen[0].int("page_offset"))
        assertEquals(listOf(numbered(11).toString(), numbered(12).toString()), seen[1].videoIds())
    }

    @Test fun aHiddenPostWithoutASignedUrlHasNoThumbnail() = runTest {
        val (service, _) = server { request ->
            if (request.path == queuePath) 200 to "[${queueRow(state = "admin_hidden")}]" else 403 to """{"error":"Moderators only."}"""
        }
        val model = ModerationQueueModel(service)
        model.reload()
        val state = model.state.value
        // The media function failing is not an error of the queue.
        assertNull(state.error)
        assertEquals(1, state.items.size)
        assertTrue(state.media.isEmpty())
        assertNull(state.thumbUrl(state.items[0]))
    }

    @Test fun anEmptyQueueShowsTheEmptyPanel() = runTest {
        val model = ModerationQueueModel(server { 200 to "[]" }.first)
        model.reload()
        assertTrue(model.state.value.showsEmpty)
        assertFalse(model.state.value.canLoadMore)
    }

    @Test fun aFailedReloadClearsTheListAndSaysWhy() = runTest {
        var fail = false
        val (service, _) = server { request ->
            when {
                request.path == mediaPath -> 200 to """{"media":{}}"""
                fail -> 500 to """{"message":"boom"}"""
                else -> 200 to "[${queueRow()}]"
            }
        }
        val model = ModerationQueueModel(service)
        model.reload()
        assertEquals(1, model.state.value.items.size)

        fail = true
        model.reload()
        var state = model.state.value
        assertTrue(state.items.isEmpty())
        assertEquals("Couldn't load the queue. Check your connection and try again.", state.error)
        assertFalse("the failure panel replaces the empty one", state.showsEmpty)
        assertFalse(state.loading)

        // "Try again".
        fail = false
        model.reload()
        state = model.state.value
        assertNull(state.error)
        assertEquals(1, state.items.size)
    }

    @Test fun aFullPageLoadsTheNextOneAtItsLastRow() = runTest {
        val (service, seen) = server { request ->
            when (request.path) {
                // The second page overlaps the first by five rows (new reports moved the window).
                queuePath -> 200 to if (request.int("page_offset") == 0) queuePage(50) else queuePage(10, first = 45)
                else -> 200 to """{"media":{}}"""
            }
        }
        val model = ModerationQueueModel(service)
        model.reload()
        var state = model.state.value
        assertEquals(50, state.items.size)
        assertTrue(state.canLoadMore)
        assertTrue(state.loadsMoreAt(state.items.last()))
        assertFalse(state.loadsMoreAt(state.items.first()))

        model.loadMore()
        state = model.state.value
        assertEquals("rows already shown are not repeated", 55, state.items.size)
        assertEquals(state.items.size, state.items.map { it.id }.toSet().size)
        assertEquals((0 until 55).map { numbered(it) }, state.items.map { it.targetId })
        assertFalse(state.canLoadMore)
        assertFalse(state.loadsMoreAt(state.items.last()))
        assertFalse(state.loading)

        val pages = seen.filter { it.path == queuePath }
        assertEquals(listOf(0, 50), pages.map { it.int("page_offset") })
        assertEquals(listOf("open", "open"), pages.map { it.string("queue_filter") })
    }

    @Test fun aFailedNextPageKeepsTheList() = runTest {
        val (service, _) = server { request ->
            when {
                request.path != queuePath -> 200 to """{"media":{}}"""
                request.int("page_offset") == 0 -> 200 to queuePage(50)
                else -> 500 to """{"message":"boom"}"""
            }
        }
        val model = ModerationQueueModel(service)
        model.reload()
        model.loadMore()
        val state = model.state.value
        assertEquals(50, state.items.size)
        assertNull(state.error)
        assertTrue("the next visit to the last row tries again", state.canLoadMore)
        assertFalse(state.loading)
    }

    @Test fun signedMediaIsOnlyAskedForVideosWithoutIt() = runTest {
        val (service, seen) = server { request ->
            when {
                request.path == mediaPath -> 200 to mediaJson(*request.videoIds().map(UUID::fromString).toTypedArray())
                request.int("page_offset") == 0 -> 200 to queuePage(50)
                // A comment on a video of the first page, and a new post.
                else -> 200 to "[${queueRow(kind = "comment", target = numbered(900), video = numbered(100_000))},${queueRow(target = numbered(901), video = numbered(777))}]"
            }
        }
        val model = ModerationQueueModel(service)
        model.reload()
        model.loadMore()

        val asked = seen.filter { it.path == mediaPath }.map { it.videoIds() }
        assertEquals(2, asked.size)
        assertEquals(50, asked[0].size)
        assertEquals(listOf(numbered(777).toString()), asked[1])
        assertEquals(51, model.state.value.media.size)
    }

    @Test fun aNewFilterOrSortIsSentWithTheNextReload() = runTest {
        val (service, seen) = server { 200 to "[]" }
        val model = ModerationQueueModel(service)
        model.setFilter(ModerationFilter.HIDDEN)
        model.setSort(ModerationSort.MOST)
        assertEquals(ModerationFilter.HIDDEN, model.state.value.filter)
        assertEquals(ModerationSort.MOST, model.state.value.sort)
        model.reload()
        assertEquals("hidden", seen.single().string("queue_filter"))
        assertEquals("most", seen.single().string("sort_by"))
    }

    @Test fun anAnswerForAFilterThatIsNoLongerShownIsDropped() = runTest {
        val slow = CompletableDeferred<String>()
        val (service, _) = server { request ->
            when {
                request.path != queuePath -> 200 to """{"media":{}}"""
                request.string("queue_filter") == "open" -> 200 to slow.await()
                else -> 200 to "[${queueRow(target = numbered(2), state = "admin_hidden")}]"
            }
        }
        val model = ModerationQueueModel(service)
        val first = launch { model.reload() }
        runCurrent()
        assertTrue(model.state.value.loading)

        // The moderator switches to "All" before the "Open" page arrives.
        model.setFilter(ModerationFilter.ALL)
        model.reload()
        assertEquals(listOf(numbered(2)), model.state.value.items.map { it.targetId })
        assertFalse(model.state.value.loading)

        slow.complete("[${queueRow(target = numbered(1))}]")
        first.join()
        assertEquals("the late Open page must not replace the All page", listOf(numbered(2)), model.state.value.items.map { it.targetId })
        assertFalse(model.state.value.loading)
        assertNull(model.state.value.error)
    }

    @Test fun theNextPageWaitsForAReloadInFlight() = runTest {
        val slow = CompletableDeferred<String>()
        val (service, seen) = server { request -> if (request.path == queuePath) 200 to slow.await() else 200 to """{"media":{}}""" }
        val model = ModerationQueueModel(service)
        val reload = launch { model.reload() }
        runCurrent()

        model.loadMore()
        assertEquals("no second request while the first is loading", 1, seen.size)

        slow.complete("[]")
        reload.join()
        assertFalse(model.state.value.loading)
    }

    private fun pageOffsets(seen: List<SeenRequest>): List<Int> = seen.filter { it.path == queuePath }.map { it.int("page_offset") }

    @Test fun anAskDuringAReloadIsAnsweredWhenItIsDone() = runTest {
        val media = CompletableDeferred<Unit>()
        val (service, seen) = server { request ->
            when {
                request.path == mediaPath -> { media.await(); 200 to """{"media":{}}""" }
                request.int("page_offset") == 0 -> 200 to queuePage(50)
                else -> 200 to queuePage(10, first = 50)
            }
        }
        val model = ModerationQueueModel(service)
        val reload = launch { model.reload() }
        runCurrent()
        assertEquals(50, model.state.value.items.size)
        assertTrue("the rows show while their signed media is still loading", model.state.value.loading)

        // The last row is drawn now and asks once; it is not drawn again when the load ends.
        model.loadMore()
        assertEquals(listOf(0), pageOffsets(seen))

        media.complete(Unit)
        reload.join()
        assertEquals(listOf(0, 50), pageOffsets(seen))
        assertEquals((0 until 60).map { numbered(it) }, model.state.value.items.map { it.targetId })
        assertFalse(model.state.value.canLoadMore)
        assertFalse(model.state.value.loading)
    }

    @Test fun anAskDuringTheNextPageIsAnsweredAfterIt() = runTest {
        val media = CompletableDeferred<Unit>()
        var mediaCalls = 0
        val (service, seen) = server { request ->
            when {
                request.path == mediaPath -> { if (++mediaCalls == 2) media.await(); 200 to """{"media":{}}""" }
                request.int("page_offset") == 100 -> 200 to queuePage(3, first = 100)
                else -> 200 to queuePage(50, first = request.int("page_offset"))
            }
        }
        val model = ModerationQueueModel(service)
        model.reload()
        val second = launch { model.loadMore() }
        runCurrent()
        assertEquals(100, model.state.value.items.size)
        assertTrue(model.state.value.loading)

        // A fast scroll reaches the new last row before the second page is done.
        model.loadMore()
        assertEquals(listOf(0, 50), pageOffsets(seen))

        media.complete(Unit)
        second.join()
        assertEquals(listOf(0, 50, 100), pageOffsets(seen))
        assertEquals(103, model.state.value.items.size)
        assertFalse(model.state.value.canLoadMore)
        assertFalse(model.state.value.loading)
    }

    @Test fun aPageOvertakenByAReloadOfTheSameListIsAskedAgain() = runTest {
        val stale = CompletableDeferred<String>()
        var nextPages = 0
        val (service, seen) = server { request ->
            when {
                request.path == mediaPath -> 200 to """{"media":{}}"""
                request.int("page_offset") == 0 -> 200 to queuePage(50)
                ++nextPages == 1 -> 200 to stale.await()
                else -> 200 to queuePage(10, first = 50)
            }
        }
        val model = ModerationQueueModel(service)
        model.reload()
        val more = launch { model.loadMore() }
        runCurrent()
        assertTrue(model.state.value.loading)

        // The moderator comes back from an item: the queue reloads under the page in flight.
        model.reload()
        assertEquals(50, model.state.value.items.size)
        assertFalse(model.state.value.loading)

        stale.complete(queuePage(50, first = 200))
        more.join()
        assertEquals(listOf(0, 50, 0, 50), pageOffsets(seen))
        assertEquals("the stale page is dropped and asked again", (0 until 60).map { numbered(it) }, model.state.value.items.map { it.targetId })
        assertFalse(model.state.value.canLoadMore)
        assertFalse(model.state.value.loading)
    }

    @Test fun aPageOvertakenByAnotherListIsDropped() = runTest {
        val stale = CompletableDeferred<String>()
        val (service, seen) = server { request ->
            when {
                request.path == mediaPath -> 200 to """{"media":{}}"""
                request.string("queue_filter") == "all" -> 200 to queuePage(50, first = 300)
                request.int("page_offset") == 0 -> 200 to queuePage(50)
                else -> 200 to stale.await()
            }
        }
        val model = ModerationQueueModel(service)
        model.reload()
        val more = launch { model.loadMore() }
        runCurrent()

        model.setFilter(ModerationFilter.ALL)
        model.reload()
        stale.complete(queuePage(50, first = 50))
        more.join()

        assertEquals(listOf("open", "open", "all"), seen.filter { it.path == queuePath }.map { it.string("queue_filter") })
        assertEquals((300 until 350).map { numbered(it) }, model.state.value.items.map { it.targetId })
        assertTrue("the new list's own last row asks when it is drawn", model.state.value.canLoadMore)
        assertFalse(model.state.value.loading)
    }

    @Test fun anAskIsForgottenWhenTheListChanges() = runTest {
        val slow = CompletableDeferred<String>()
        val (service, seen) = server { request ->
            when {
                request.path == mediaPath -> 200 to """{"media":{}}"""
                request.string("sort_by") == "newest" -> 200 to slow.await()
                else -> 200 to queuePage(50, first = 300)
            }
        }
        val model = ModerationQueueModel(service)
        val first = launch { model.reload() }
        runCurrent()
        model.loadMore()

        model.setSort(ModerationSort.MOST)
        model.reload()
        slow.complete(queuePage(50))
        first.join()

        assertEquals("the ask was for the list that is gone", listOf(0, 0), pageOffsets(seen))
        assertEquals((300 until 350).map { numbered(it) }, model.state.value.items.map { it.targetId })
        assertFalse(model.state.value.loading)
    }

    @Test fun aFailedReloadAsksForNothingMore() = runTest {
        val slow = CompletableDeferred<Int>()
        val (service, seen) = server { request -> if (request.path == queuePath) slow.await() to """{"message":"boom"}""" else 200 to """{"media":{}}""" }
        val model = ModerationQueueModel(service)
        val reload = launch { model.reload() }
        runCurrent()
        model.loadMore()

        slow.complete(500)
        reload.join()
        assertEquals(listOf(0), pageOffsets(seen))
        assertEquals(ModerationText.QUEUE_FAILED, model.state.value.error)
        assertFalse(model.state.value.canLoadMore)
        assertFalse(model.state.value.loading)
    }

    @Test fun aReloadThatFailsAfterAFullPageStopsPaging() = runTest {
        var reloads = 0
        val (service, _) = server { request ->
            when {
                request.path == mediaPath -> 200 to """{"media":{}}"""
                ++reloads == 1 -> 200 to queuePage(50)
                else -> 500 to """{"message":"boom"}"""
            }
        }
        val model = ModerationQueueModel(service)
        model.reload()
        assertTrue(model.state.value.canLoadMore)
        model.reload()
        assertTrue(model.state.value.items.isEmpty())
        assertFalse("an empty list has no next page", model.state.value.canLoadMore)
    }

    // ---- Detail ----

    private fun detail(
        item: ModerationItem,
        media: ModerationMedia? = null,
        onChange: suspend () -> Unit = {},
        respond: suspend (SeenRequest) -> Pair<Int, String> = { 200 to "[]" },
    ): Pair<ModerationDetailModel, MutableList<SeenRequest>> {
        val (service, seen) = server(respond)
        return ModerationDetailModel(service, item, media, onChange) to seen
    }

    @Test fun aPostPlaysItsSignedUrlOrThePublicOneWhileVisible() {
        val signed = ModerationMedia("https://signed.test/v.mp4", "https://signed.test/t.jpg")
        val hidden = queueItem(state = "auto_hidden")
        assertEquals("https://signed.test/v.mp4", detail(hidden, signed).first.playerUrl)
        assertEquals("https://signed.test/v.mp4", detail(queueItem(), signed).first.playerUrl)
        assertEquals(SocialConfig.mediaUrl("videos/v.mp4"), detail(queueItem()).first.playerUrl)
        // Hidden and no signed URL: "Preview unavailable".
        val unavailable = detail(hidden).first
        assertTrue(unavailable.showsPlayer)
        assertNull(unavailable.playerUrl)
    }

    @Test fun aCommentHasNoPlayer() {
        val model = detail(queueItem(kind = "comment"), ModerationMedia("https://signed.test/v.mp4", "https://signed.test/t.jpg")).first
        assertFalse(model.showsPlayer)
        assertNull(model.playerUrl)
    }

    @Test fun openingAnItemLoadsItsReports() = runTest {
        val (model, seen) = detail(queueItem(kind = "comment")) { 200 to "[$REPORT_OPEN,$REPORT_REVIEWED]" }
        assertTrue(model.state.value.reports.isEmpty())
        model.load()
        assertEquals(listOf("spam", "hate speech"), model.state.value.reports.map { it.reason })
        assertEquals(reportsPath, seen.single().path)
        assertEquals("comment", seen.single().string("target_kind"))
    }

    @Test fun reportsThatFailToLoadShowAsNone() = runTest {
        val (model, _) = detail(queueItem()) { 500 to """{"message":"boom"}""" }
        model.load()
        assertTrue(model.state.value.reports.isEmpty())
        assertNull(model.state.value.error)
    }

    @Test fun anActionWaitsForItsConfirmation() {
        val (model, seen) = detail(queueItem())
        model.ask(ModerationAction.BAN)
        assertEquals(ModerationAction.BAN, model.state.value.pending)
        model.cancel()
        assertNull(model.state.value.pending)
        assertNull("nothing to run after Cancel", model.confirm())

        model.ask(ModerationAction.HIDE)
        assertEquals(ModerationAction.HIDE, model.confirm())
        assertNull("the dialog closes", model.state.value.pending)
        assertTrue("nothing is sent before the action runs", seen.isEmpty())
    }

    @Test fun aSuccessfulActionRefreshesEverything() = runTest {
        val events = mutableListOf<String>()
        val (service, seen) = server { request ->
            events += request.path
            when (request.path) {
                "/rpc/moderation_hide" -> 204 to ""
                queuePath -> 200 to "[${queueRow(target = numbered(5))},${queueRow(state = "admin_hidden", open = 0, total = 1)}]"
                reportsPath -> 200 to "[$REPORT_REVIEWED]"
                else -> 404 to "{}"
            }
        }
        val model = ModerationDetailModel(service, queueItem(), null) { events += "onChange" }
        model.setNote("  Spam link ")
        model.run(ModerationAction.HIDE)

        val state = model.state.value
        assertEquals("", state.note)
        assertEquals("Hidden", state.done)
        assertNull(state.error)
        assertFalse(state.working)
        // The fresh row comes from the first page of everything, newest first.
        assertEquals(ModerationItem.State.ADMIN_HIDDEN, state.item.state)
        assertEquals(0, state.item.openReports)
        assertEquals(listOf(ModerationAction.RESTORE, ModerationAction.BAN), state.item.actions)
        assertEquals(listOf("hate speech"), state.reports.map { it.reason })

        assertEquals(listOf("/rpc/moderation_hide", "onChange", queuePath, reportsPath), events)
        assertEquals("Spam link", seen[0].string("note"))
        assertEquals("all", seen[1].string("queue_filter"))
        assertEquals("newest", seen[1].string("sort_by"))
        assertEquals(0, seen[1].int("page_offset"))
    }

    @Test fun everyActionLeavesItsOwnConfirmation() = runTest {
        for (action in ModerationAction.entries) {
            val (model, _) = detail(queueItem()) { request -> if (request.path.startsWith("/rpc/moderation_") && request.path != queuePath && request.path != reportsPath) 204 to "" else 200 to "[]" }
            model.run(action)
            assertEquals(action.doneText, model.state.value.done)
        }
    }

    @Test fun aRefusedActionKeepsTheNoteAndSaysWhy() = runTest {
        var changed = false
        val (service, seen) = server { 400 to """{"code":"P0001","message":"AUTHOR_BANNED"}""" }
        val model = ModerationDetailModel(service, queueItem(state = "banned", banned = true), null) { changed = true }
        model.setNote("Looks fine")
        model.run(ModerationAction.RESTORE)

        val state = model.state.value
        assertEquals("The author is banned. Unban them to bring their posts back.", state.error)
        assertEquals("Looks fine", state.note)
        assertNull(state.done)
        assertFalse(state.working)
        assertFalse("the queue is not reloaded", changed)
        assertEquals("nothing is refreshed after a failure", 1, seen.size)

        model.dismissError()
        assertNull(model.state.value.error)
    }

    @Test fun anItemThatLeftTheFirstPageKeepsWhatItShowed() = runTest {
        val (model, _) = detail(queueItem(open = 2, total = 2)) { request ->
            when (request.path) {
                "/rpc/moderation_dismiss_reports" -> 204 to ""
                queuePath -> 200 to queuePage(3)
                else -> 500 to """{"message":"boom"}"""
            }
        }
        model.run(ModerationAction.DISMISS)
        val state = model.state.value
        assertEquals("Reports dismissed", state.done)
        assertEquals(2, state.item.openReports)
        assertTrue("the reports it had are kept when the reload fails", state.reports.isEmpty())
        assertNull(state.error)
    }

    // ---- Audit log ----

    @Test fun theLogLoadsNewestFirst() = runTest {
        val (service, seen) = server { 200 to logPage(3) }
        val model = ModerationLogModel(service)
        assertNull("nothing to say before the first load", model.state.value.message)
        model.load()
        val state = model.state.value
        assertEquals(listOf(1L, 2L, 3L), state.entries.map { it.id })
        assertTrue(state.loaded)
        assertFalse(state.failed)
        assertNull(state.message)
        assertEquals(logPath, seen.single().path)
        assertEquals(0, seen.single().int("page_offset"))
    }

    @Test fun anEmptyLogSaysSo() = runTest {
        val model = ModerationLogModel(server { 200 to "[]" }.first)
        model.load()
        assertEquals("No moderation actions yet.", model.state.value.message)
    }

    @Test fun aFailedLogSaysSoAndKeepsWhatItHad() = runTest {
        var fail = false
        val model = ModerationLogModel(server { if (fail) 500 to """{"message":"boom"}""" else 200 to logPage(2) }.first)
        model.load()
        fail = true
        model.load()
        var state = model.state.value
        assertEquals("Couldn't load the audit log.", state.message)
        assertTrue(state.loaded)
        assertEquals(2, state.entries.size)

        fail = false
        model.load()
        state = model.state.value
        assertNull(state.message)
        assertFalse(state.failed)
    }

    @Test fun theLogPagesWhileEveryPageIsFull() = runTest {
        val (service, seen) = server { request ->
            // The second page repeats the last entry of the first (a new action shifted the window).
            200 to if (request.int("page_offset") == 0) logPage(50) else logPage(8, first = 50)
        }
        val model = ModerationLogModel(service)
        model.load()
        var state = model.state.value
        assertEquals(50, state.entries.size)
        assertTrue(state.loadsMoreAt(state.entries.last()))
        assertFalse(state.loadsMoreAt(state.entries.first()))

        model.more()
        state = model.state.value
        assertEquals((1L..57L).toList(), state.entries.map { it.id })
        assertFalse("57 entries: the last page was short", state.loadsMoreAt(state.entries.last()))
        assertEquals(listOf(0, 50), seen.map { it.int("page_offset") })
    }

    @Test fun aShortLogNeverAsksForMore() = runTest {
        val model = ModerationLogModel(server { 200 to logPage(49) }.first)
        model.load()
        val state = model.state.value
        assertFalse(state.loadsMoreAt(state.entries.last()))
    }

    @Test fun aFailedLogPageKeepsTheEntries() = runTest {
        val (service, _) = server { request -> if (request.int("page_offset") == 0) 200 to logPage(50) else 500 to """{"message":"boom"}""" }
        val model = ModerationLogModel(service)
        model.load()
        model.more()
        val state = model.state.value
        assertEquals(50, state.entries.size)
        assertNull(state.message)
    }
}
