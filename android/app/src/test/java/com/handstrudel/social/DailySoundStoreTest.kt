package com.handstrudel.social

import com.handstrudel.capture.PostEvents
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.daily.DailySoundPayload
import com.handstrudel.social.daily.DailySoundStore
import com.handstrudel.social.daily.refreshDailyAfterPosts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

/** iOS `DailySoundStore` (ports of `DailySoundTests`), plus the Android refresh and analytics rules. */
@OptIn(ExperimentalCoroutinesApi::class)
class DailySoundStoreTest {
    private val today = DailySoundPayload.decode(DailySoundDecodingTest.PAYLOAD)
    private val setup = SoundSetup.decode(DailySoundDecodingTest.SETUP)
    private fun streak(json: String) = DailySoundDecodingTest.payload(""", "streak": $json""")

    @Test fun countdownAndThemeLoanUseServerTimeAndTheElapsedClockNotTheDeviceClock() = runTest {
        var elapsed = 1_000_000L
        val store = DailySoundStore(load = { today }, elapsedMs = { elapsed })
        assertNull(store.timeLeft)
        assertFalse(store.isStale)
        store.refresh()
        assertEquals(5.5 * 3600, store.timeLeft!!, 1.0)
        assertTrue(store.isTodaysSound(setup.copy(bpm = 120.0)))
        assertFalse(store.isTodaysSound(setup.copy(instrument = "violin")))
        assertFalse(store.isTodaysSound(null))

        val loan = store.themeLoan.value!!
        assertTrue(loan.isActive("purple_gold", elapsed))
        assertFalse(loan.isActive("matrix", elapsed))
        // The grant ends ~7 days minus 30 minutes after the server's now.
        assertTrue(loan.isActive("purple_gold", elapsed + 6 * 86_400_000L))
        assertFalse(loan.isActive("purple_gold", elapsed + 7 * 86_400_000L))

        elapsed += 3_600_000L
        assertEquals(4.5 * 3600, store.timeLeft!!, 1.0)
        assertEquals(today.serverNow.plusSeconds(3600), store.serverNow)
        elapsed += 5 * 3_600_000L
        assertEquals(0.0, store.timeLeft!!, 0.0)
        assertTrue(store.isStale)
        assertFalse("Yesterday's sound no longer counts after the rollover", store.isTodaysSound(setup))
    }

    @Test fun refreshSkipsRecentLoadsButNotAfterTheRollover() = runTest {
        var loads = 0
        var elapsed = 50_000L
        val store = DailySoundStore(load = { loads++; today }, elapsedMs = { elapsed })
        store.refresh(maxAgeSeconds = 30.0)
        store.refresh(maxAgeSeconds = 30.0)
        assertEquals(1, loads)
        elapsed += 31_000
        store.refresh(maxAgeSeconds = 30.0)
        assertEquals(2, loads)
        store.refresh(viewer = UUID.randomUUID(), maxAgeSeconds = 30.0)
        assertEquals("Signing in reloads for the new account", 3, loads)
        store.refresh()
        assertEquals("Without a max age it always reloads", 4, loads)
        // Past the end of the day a recent load is no longer good enough.
        elapsed += 6 * 3_600_000L
        store.refresh(maxAgeSeconds = 1e9)
        assertEquals(5, loads)

        store.clear()
        assertNull(store.payload.value)
        assertNull(store.themeLoan.value)
        assertNull(store.timeLeft)
        store.refresh(maxAgeSeconds = 30.0)
        assertEquals("Nothing to reuse after signing out", 6, loads)
    }

    @Test fun aFailedLoadKeepsWhatWasShownAndTheNextOneClearsTheFailure() = runTest {
        var offline = false
        val store = DailySoundStore(load = { if (offline) throw IOException("offline") else today }, elapsedMs = { 0 })
        store.refresh()
        assertFalse(store.loadFailed.value)
        offline = true
        store.refresh()
        assertTrue(store.loadFailed.value)
        assertFalse(store.isLoading.value)
        assertNotNull(store.payload.value)
        offline = false
        store.refresh()
        assertFalse(store.loadFailed.value)
    }

    @Test fun aRefreshDuringALoadForTheSameAccountIsDropped() = runTest {
        val gate = CompletableDeferred<DailySoundPayload>()
        var loads = 0
        val store = DailySoundStore(load = { loads++; gate.await() }, elapsedMs = { 0 })
        val viewer = UUID.randomUUID()
        val first = launch { store.refresh(viewer) }
        runCurrent()
        assertTrue(store.isLoading.value)
        store.refresh(viewer)
        gate.complete(today)
        first.join()
        assertEquals(1, loads)
        assertFalse(store.isLoading.value)
        assertEquals(3, store.payload.value?.takeCount)
    }

    @Test fun aRefreshForAnotherAccountDuringALoadRunsNextAndTheFirstResultIsNotShown() = runTest {
        // The saved session is restored just after launch: the first load went out for nobody.
        val anonymous = DailySoundDecodingTest.payload(""", "take_count": 1""")
        val signedIn = DailySoundDecodingTest.payload(""", "take_count": 2, "streak": {"current": 4}""")
        val gate = CompletableDeferred<DailySoundPayload>()
        var loads = 0
        val store = DailySoundStore(load = { if (loads++ == 0) gate.await() else signedIn }, elapsedMs = { 0 })
        val first = launch { store.refresh(viewer = null, maxAgeSeconds = 30.0) }
        runCurrent()
        val viewer = UUID.randomUUID()
        store.refresh(viewer = viewer, maxAgeSeconds = 30.0)
        assertEquals("Queued behind the load in flight", 1, loads)
        gate.complete(anonymous)
        first.join()
        assertEquals(2, loads)
        assertEquals(2, store.payload.value?.takeCount)
        assertEquals(4, store.payload.value?.streak?.current)
        assertFalse(store.isLoading.value)
        store.refresh(viewer = viewer, maxAgeSeconds = 30.0)
        assertEquals("That load was for the signed-in account", 2, loads)
    }

    @Test fun aRefreshQueuedForAnAccountThatWentAwayAgainIsForgotten() = runTest {
        val gate = CompletableDeferred<DailySoundPayload>()
        var loads = 0
        val store = DailySoundStore(load = { loads++; gate.await() }, elapsedMs = { 0 })
        val viewer = UUID.randomUUID()
        val first = launch { store.refresh(viewer) }
        runCurrent()
        store.refresh(viewer = null)
        store.refresh(viewer)
        gate.complete(today)
        first.join()
        assertEquals(1, loads)
        assertEquals(7, store.payload.value?.streak?.current)
    }

    @Test fun aPostPublishedDuringALoadIsFollowedByOneMoreLoad() = runTest {
        // The load on its way may have been answered before the server counted the take.
        val before = streak("""{"current": 2, "posted_today": false, "alive": true}""")
        val after = streak("""{"current": 3, "posted_today": true, "alive": true}""")
        val gate = CompletableDeferred<DailySoundPayload>()
        var loads = 0
        var posted = 0
        var extended = 0
        val store = DailySoundStore(
            load = { when (++loads) { 1 -> before; 2 -> gate.await(); else -> after } },
            elapsedMs = { 0 }, onTakePosted = { posted++ }, onStreakExtended = { extended++ },
        )
        val viewer = UUID.randomUUID()
        store.refresh(viewer)
        val loading = launch { store.refresh(viewer) }
        runCurrent()
        assertTrue(store.isLoading.value)

        store.refreshAfterPost(viewer)
        store.refreshAfterPost(viewer)
        store.refresh(viewer)
        assertEquals("Queued behind the load in flight", 2, loads)
        gate.complete(before)
        loading.join()
        assertEquals("One follow-up, however many posts and refreshes arrived meanwhile", 3, loads)
        assertEquals(3, store.payload.value?.streak?.current)
        assertEquals("The take and the longer streak are reported", 1 to 1, posted to extended)
        assertFalse(store.isLoading.value)
        assertFalse(store.loadFailed.value)
    }

    @Test fun aPostPublishedWhileNothingLoadsReloadsAtOnceWhateverTheAge() = runTest {
        var loads = 0
        val store = DailySoundStore(load = { loads++; today }, elapsedMs = { 0 })
        val viewer = UUID.randomUUID()
        store.refresh(viewer, maxAgeSeconds = 30.0)
        store.refresh(viewer, maxAgeSeconds = 30.0)
        assertEquals(1, loads)
        store.refreshAfterPost(viewer)
        assertEquals(2, loads)
    }

    @Test fun aFollowUpForAnAccountThatSignedOutMeanwhileIsNotShown() = runTest {
        val signedIn = DailySoundDecodingTest.payload(""", "take_count": 2, "streak": {"current": 4}""")
        val anonymous = DailySoundDecodingTest.payload(""", "take_count": 1""")
        val gate = CompletableDeferred<DailySoundPayload>()
        var loads = 0
        val store = DailySoundStore(load = { if (loads++ == 0) gate.await() else anonymous }, elapsedMs = { 0 })
        val viewer = UUID.randomUUID()
        val loading = launch { store.refresh(viewer) }
        runCurrent()
        store.refreshAfterPost(viewer)
        store.refresh(viewer = null)
        gate.complete(signedIn)
        loading.join()
        assertEquals(2, loads)
        assertNull("The answer for the account that left is dropped", store.payload.value?.streak)
        assertEquals(1, store.payload.value?.takeCount)
    }

    @Test fun aFailedLoadWithAFollowUpWaitingIsStillAFailure() = runTest {
        val gate = CompletableDeferred<DailySoundPayload>()
        var loads = 0
        val store = DailySoundStore(load = { if (loads++ == 0) gate.await() else throw IOException("offline") }, elapsedMs = { 0 })
        val viewer = UUID.randomUUID()
        val loading = launch { store.refresh(viewer) }
        runCurrent()
        store.refreshAfterPost(viewer)
        gate.completeExceptionally(IOException("offline"))
        loading.join()
        assertEquals(2, loads)
        assertTrue(store.loadFailed.value)
        assertFalse(store.isLoading.value)
    }

    @Test fun everyPublishedPostReadsTheStreakAgainWithoutAScreen() = runTest {
        // What `DiscoveryServices.start` runs for the life of the process.
        val posts = MutableSharedFlow<PostEvents.Published>(extraBufferCapacity = 16)
        fun post() = posts.tryEmit(PostEvents.Published(UUID.randomUUID(), UUID.randomUUID(), wasReply = false))
        var next = streak("""{"current": 2, "posted_today": false, "alive": true}""")
        val viewers = mutableListOf<UUID?>()
        var account: UUID? = UUID.randomUUID()
        var loads = 0
        var posted = 0
        val store = DailySoundStore(load = { loads++; next }, elapsedMs = { 0 }, onTakePosted = { posted++ })
        store.refresh(account, maxAgeSeconds = 30.0)

        backgroundScope.refreshDailyAfterPosts(posts, store) { viewers += account; account }
        runCurrent()
        assertEquals("Nothing is loaded until a post is published", 1, loads)

        next = streak("""{"current": 3, "posted_today": true, "alive": true}""")
        post()
        runCurrent()
        assertEquals(2, loads)
        assertEquals(1, posted)
        assertEquals(3, store.payload.value?.streak?.current)

        // The account is read when the post is published, not when the collector started.
        val other = UUID.randomUUID()
        account = other
        post()
        runCurrent()
        assertEquals(3, loads)
        assertEquals(other, viewers.last())
        assertEquals("Another account's streak is not this one's take", 1, posted)
    }

    @Test fun postsPublishedWhileALoadIsOutDoNotWaitBehindIt() = runTest {
        val posts = MutableSharedFlow<PostEvents.Published>(extraBufferCapacity = 16)
        val gate = CompletableDeferred<DailySoundPayload>()
        var loads = 0
        val store = DailySoundStore(load = { if (loads++ == 0) gate.await() else today }, elapsedMs = { 0 })
        val viewer = UUID.randomUUID()
        backgroundScope.refreshDailyAfterPosts(posts, store) { viewer }
        val loading = launch { store.refresh(viewer) }
        runCurrent()
        repeat(3) { posts.tryEmit(PostEvents.Published(UUID.randomUUID(), UUID.randomUUID(), wasReply = false)) }
        runCurrent()
        assertEquals(1, loads)
        gate.complete(today)
        loading.join()
        runCurrent()
        assertEquals("Three posts during one load cost one more load", 2, loads)
    }

    @Test fun aLoadFinishesEvenWhenTheScreenThatAskedIsGone() = runTest {
        val gate = CompletableDeferred<DailySoundPayload>()
        val store = DailySoundStore(load = { gate.await() }, elapsedMs = { 0 })
        val asking = launch { store.refresh() }
        runCurrent()
        asking.cancel()
        runCurrent()
        assertTrue("The request is still out", store.isLoading.value)
        gate.complete(today)
        asking.join()
        assertFalse("The loading flag can't stick", store.isLoading.value)
        assertEquals("2026-11-21", store.payload.value?.day)
    }

    @Test fun theLoanIsTheServersWordOnlyAfterALoad() = runTest {
        var offline = true
        val store = DailySoundStore(load = { if (offline) throw IOException("offline") else today }, elapsedMs = { 0 })
        assertFalse(store.themeLoanResolved.value)
        store.refresh()
        assertFalse("A failed load says nothing about the loan", store.themeLoanResolved.value)
        store.clear()
        assertFalse(store.themeLoanResolved.value)
        offline = false
        store.refresh()
        assertTrue(store.themeLoanResolved.value)
        assertEquals("purple_gold", store.themeLoan.value?.themeId)
        store.clear()
        assertNull(store.themeLoan.value)
        assertTrue("After a load, signing out ends the loan", store.themeLoanResolved.value)
    }

    // ---- The account (what the root effect runs: iOS `.task(id: auth.userId)`) ---------------

    @Test fun untilTheSavedSessionIsRestoredNothingIsLoadedOrForgotten() = runTest {
        // Right after launch the account is null because nobody has looked yet, not because the
        // player signed out. A load for nobody would say "no streak, no loan" about them.
        var loads = 0
        val store = DailySoundStore(load = { loads++; today }, elapsedMs = { 0 })
        store.accountChanged(viewer = null, sessionRestored = false)
        assertEquals(0, loads)
        assertFalse(store.isLoading.value)
        assertFalse("Nobody asked the server about the loan", store.themeLoanResolved.value)

        val viewer = UUID.randomUUID()
        store.accountChanged(viewer, sessionRestored = true)
        assertEquals(1, loads)
        assertEquals("purple_gold", store.themeLoan.value?.themeId)

        // The rule is the flag, whatever was loaded before: a null that can't be trusted yet
        // forgets nothing.
        store.accountChanged(viewer = null, sessionRestored = false)
        assertEquals(1, loads)
        assertEquals(7, store.payload.value?.streak?.current)
        assertEquals("purple_gold", store.themeLoan.value?.themeId)
    }

    @Test fun signingOutForgetsTheStreakAtOnceThenLoadsForNobody() = runTest {
        val anonymous = DailySoundDecodingTest.payload(""", "take_count": 1""")
        val gate = CompletableDeferred<DailySoundPayload>()
        var loads = 0
        val store = DailySoundStore(load = { if (loads++ == 0) today else gate.await() }, elapsedMs = { 0 })
        store.accountChanged(UUID.randomUUID(), sessionRestored = true)
        assertEquals(7, store.payload.value?.streak?.current)
        assertNotNull(store.themeLoan.value)

        val leaving = launch { store.accountChanged(viewer = null, sessionRestored = true) }
        runCurrent()
        assertNull("Forgotten before the server has answered", store.payload.value)
        assertNull("The loan went with the account", store.themeLoan.value)
        assertTrue(store.isLoading.value)
        gate.complete(anonymous)
        leaving.join()
        assertEquals(2, loads)
        assertEquals(1, store.payload.value?.takeCount)
        assertNull(store.payload.value?.streak)
        assertNull(store.themeLoan.value)
    }

    @Test fun signingOutOfflineStillForgetsTheStreak() = runTest {
        var offline = false
        val store = DailySoundStore(load = { if (offline) throw IOException("offline") else today }, elapsedMs = { 0 })
        store.accountChanged(UUID.randomUUID(), sessionRestored = true)
        offline = true
        store.accountChanged(viewer = null, sessionRestored = true)
        assertNull(store.payload.value)
        assertNull(store.themeLoan.value)
        assertTrue(store.loadFailed.value)
    }

    @Test fun anAccountIsLoadedOnceInThirtySeconds() = runTest {
        var loads = 0
        var elapsed = 0L
        val store = DailySoundStore(load = { loads++; today }, elapsedMs = { elapsed })
        val viewer = UUID.randomUUID()
        store.accountChanged(viewer, sessionRestored = true)
        // The root effect runs again whenever the UI is rebuilt.
        elapsed += 29_999
        store.accountChanged(viewer, sessionRestored = true)
        assertEquals(1, loads)
        elapsed += 1
        store.accountChanged(viewer, sessionRestored = true)
        assertEquals(2, loads)
        store.accountChanged(UUID.randomUUID(), sessionRestored = true)
        assertEquals("Another account never reuses the load before", 3, loads)
    }

    @Test fun aStreakWithoutAGrantLendsNothing() = runTest {
        val store = DailySoundStore(load = { streak("""{"current": 3, "alive": true}""") }, elapsedMs = { 0 })
        store.refresh(UUID.randomUUID())
        assertNull(store.themeLoan.value)
        assertTrue(store.themeLoanResolved.value)
        assertFalse("A day without a sound has no take to hint at", store.isTodaysSound(setup))
    }

    @Test fun aTakeCountedBetweenTwoRefreshesReportsThePostAndTheLongerStreak() = runTest {
        var next = streak("""{"current": 2, "posted_today": false, "alive": true}""")
        var posted = 0
        var extended = 0
        val store = DailySoundStore(load = { next }, elapsedMs = { 0 }, onTakePosted = { posted++ }, onStreakExtended = { extended++ })
        val viewer = UUID.randomUUID()
        store.refresh(viewer)
        assertEquals("The first load has nothing to compare with", 0 to 0, posted to extended)
        store.refresh(viewer)
        assertEquals(0 to 0, posted to extended)
        next = streak("""{"current": 3, "posted_today": true, "alive": true}""")
        store.refresh(viewer)
        assertEquals(1 to 1, posted to extended)
        store.refresh(viewer)
        assertEquals("Reported once", 1 to 1, posted to extended)
        // The next day: nothing posted yet, the streak is as long as it was.
        next = streak("""{"current": 3, "posted_today": false, "alive": true}""")
        store.refresh(viewer)
        assertEquals(1 to 1, posted to extended)
        // A second take the same day (or a late one that fills a gap) only moves what changed.
        next = streak("""{"current": 3, "posted_today": true, "alive": true}""")
        store.refresh(viewer)
        assertEquals(2 to 1, posted to extended)
        next = streak("""{"current": 0, "posted_today": false, "alive": false}""")
        store.refresh(viewer)
        assertEquals("A lost streak is not an event", 2 to 1, posted to extended)
    }

    @Test fun anotherAccountsStreakIsNeverComparedWithThisOne() = runTest {
        var next = streak("""{"current": 2, "posted_today": false}""")
        var events = 0
        val store = DailySoundStore(load = { next }, elapsedMs = { 0 }, onTakePosted = { events++ }, onStreakExtended = { events++ })
        val first = UUID.randomUUID()
        store.refresh(first)
        next = streak("""{"current": 9, "posted_today": true}""")
        store.refresh(UUID.randomUUID())
        assertEquals("Switching accounts", 0, events)

        // Signing out and back in: the streak before is forgotten with the payload.
        store.clear()
        next = DailySoundDecodingTest.payload("")
        store.refresh(viewer = null)
        next = streak("""{"current": 12, "posted_today": true}""")
        store.refresh(first)
        assertEquals(0, events)

        // Nobody signed in: nothing to attribute, whatever the payloads say.
        val anonymous = DailySoundStore(load = { next }, elapsedMs = { 0 }, onTakePosted = { events++ }, onStreakExtended = { events++ })
        next = streak("""{"current": 1, "posted_today": false}""")
        anonymous.refresh()
        next = streak("""{"current": 2, "posted_today": true}""")
        anonymous.refresh()
        assertEquals(0, events)
    }
}
