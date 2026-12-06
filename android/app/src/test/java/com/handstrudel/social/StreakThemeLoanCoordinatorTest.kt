package com.handstrudel.social

import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.social.daily.DailySoundPayload
import com.handstrudel.social.daily.DailySoundStore
import com.handstrudel.social.daily.StreakThemeLoanCoordinator
import com.handstrudel.social.daily.StreakThemeLoanMemory
import com.handstrudel.store.StoreGate
import com.handstrudel.store.StreakThemeLoan
import com.handstrudel.store.UnconfiguredStoreGate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.util.UUID

/**
 * The streak's hand theme loan from end to end (iOS `ContentView`'s `.onReceive($themeLoan)`),
 * on virtual time: the loan reaches the store, and the player leaves the lent theme when the
 * loan ends, however the app learns that it ended.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StreakThemeLoanCoordinatorTest {
    /**
     * A configured store that knows [owned] packs now and learns [ownedOnceLoaded] when it is
     * asked to load, [loadTakesMs] later.
     */
    private class FakeStore(private val elapsedMs: () -> Long) : StoreGate by UnconfiguredStoreGate() {
        override var isConfigured = true
        var owned = emptySet<String>()
        var ownedOnceLoaded: Set<String>? = null
        var loadTakesMs = 0L
        var loadFails = false
        var loads = 0
        val loans = mutableListOf<StreakThemeLoan?>()

        override fun isUnlocked(packId: String?) = packId == null || packId in owned
        override fun isThemeUnlocked(themeId: String, isPremium: Boolean, packId: String?) =
            !isPremium || (packId != null && isUnlocked(packId)) || loans.lastOrNull()?.isActive(themeId, elapsedMs()) == true
        override fun setStreakThemeLoan(loan: StreakThemeLoan?) { loans += loan }
        override suspend fun refresh() {
            loads++
            if (loadTakesMs == NEVER) awaitCancellation()
            delay(loadTakesMs)
            if (loadFails) throw IOException("store unreachable")
            ownedOnceLoaded?.let { owned = it }
        }
    }

    /** One launch of the app. [prefs] outlives it, like the preferences file. */
    private class Launch(scope: TestScope, prefs: InMemoryPrefsStore = InMemoryPrefsStore(), var selected: String = "default") {
        /** How far the device's date and time are from the uptime clock; the player can move it. */
        var clockOffsetMs = WALL_AT_BOOT
        val elapsed = { scope.currentTime }
        val wallClock = { clockOffsetMs + scope.currentTime }
        var answer: () -> DailySoundPayload = { noLoan }
        val memory = StreakThemeLoanMemory(prefs)
        val daily = DailySoundStore(load = { answer() }, elapsedMs = elapsed)
        val store = FakeStore(elapsed)
        val coordinator = StreakThemeLoanCoordinator(daily, memory, store, { selected }, { selected = it }, elapsed, wallClock)
    }

    private fun TestScope.start(app: Launch): Job = backgroundScope.launch { app.coordinator.run() }.also { runCurrent() }

    /** Lets [ms] of virtual time pass, including what is due exactly at its end. */
    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    // ---- The server's word -----------------------------------------------------------------

    @Test fun aLoanReachesTheStoreAndIsRememberedWithItsEnd() = runTest {
        val app = Launch(this, selected = "fire_ice").apply { answer = { lending("fire_ice") } }
        start(app)
        assertEquals("Nobody has asked the server yet", listOf<StreakThemeLoan?>(null), app.store.loans)
        assertNull(app.memory.lentThemeId)

        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals(StreakThemeLoan("fire_ice", expiresAtElapsedMs = HOUR), app.store.loans.last())
        assertEquals("fire_ice", app.memory.lentThemeId)
        assertEquals("The end on the device's own clock", WALL_AT_BOOT + HOUR, app.memory.lentUntilMs)
        assertEquals("fire_ice", app.selected)
        assertEquals("The store is only asked to load when a theme is about to be taken away", 0, app.store.loads)
    }

    @Test fun whenTheLoanRunsOutWithTheAppOpenThePlayerLeavesTheLentTheme() = runTest {
        val app = Launch(this, selected = "fire_ice").apply { answer = { lending("fire_ice") } }
        start(app)
        app.daily.refresh(VIEWER)
        pass(HOUR - 1)
        assertEquals("fire_ice", app.selected)
        assertEquals("fire_ice", app.memory.lentThemeId)
        pass(1)
        assertEquals("default", app.selected)
        assertNull(app.memory.lentThemeId)
        assertNull(app.memory.lentUntilMs)
    }

    @Test fun theLoanRunsOnTheUptimeClockWhateverTheDeviceDateSays() = runTest {
        val app = Launch(this, selected = "fire_ice").apply { answer = { lending("fire_ice") } }
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        // The server answered, so its loan is the only clock that counts: neither a date set a
        // year ahead nor one set a year back moves the end.
        app.clockOffsetMs += 365 * DAY
        pass(HOUR / 2)
        assertEquals("fire_ice", app.selected)
        app.clockOffsetMs -= 2 * 365 * DAY
        pass(HOUR / 2 - 1)
        assertEquals("fire_ice", app.selected)
        pass(1)
        assertEquals("default", app.selected)
    }

    @Test fun aLoanThatEndedWhileTheAppWasClosedIsNoticedAtTheFirstLoad() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        val app = Launch(this, prefs, selected = "fire_ice")
        start(app)
        pass(10 * MINUTE)
        assertEquals("Until a load has ended, nothing is known", "fire_ice", app.selected)

        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("default", app.selected)
        assertNull(app.memory.lentThemeId)
        assertTrue("Nothing was lent on the memory's word", app.store.loans.all { it == null })
    }

    @Test fun aPlayerWhoOwnsTheLentThemeKeepsItWhenTheLoanEnds() = runTest {
        val app = Launch(this, selected = "fire_ice").apply {
            answer = { lending("fire_ice") }
            store.owned = setOf("visual_pack")
        }
        start(app)
        app.daily.refresh(VIEWER)
        pass(2 * HOUR)
        assertEquals("fire_ice", app.selected)
        assertNull("The loan is over all the same", app.memory.lentThemeId)
        assertEquals(0, app.store.loads)
    }

    @Test fun onlyTheLentThemeIsLeft() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        // Another HandStrudel+ theme is selected, and the store has not said yet that it is owned.
        val app = Launch(this, prefs, selected = "ocean")
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("ocean", app.selected)
        assertNull(app.memory.lentThemeId)
        assertEquals(0, app.store.loads)
    }

    @Test fun aLoanOnAnotherThemeEndsTheOneBefore() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("ocean", WALL_AT_BOOT + DAY)
        val app = Launch(this, prefs, selected = "ocean").apply { answer = { lending("purple_gold") } }
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("default", app.selected)
        assertEquals("purple_gold", app.memory.lentThemeId)
        assertEquals(WALL_AT_BOOT + HOUR, app.memory.lentUntilMs)
        assertEquals("purple_gold", app.store.loans.last()?.themeId)
    }

    @Test fun aLoanStillRunningAtTheNextLaunchChangesNothing() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT + HOUR)
        val app = Launch(this, prefs, selected = "fire_ice").apply { answer = { lending("fire_ice") } }
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("fire_ice", app.selected)
        assertEquals("fire_ice", app.memory.lentThemeId)
        assertEquals(0, app.store.loads)
    }

    @Test fun signingOutEndsTheLoan() = runTest {
        val app = Launch(this, selected = "fire_ice").apply { answer = { lending("fire_ice") } }
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("fire_ice", app.selected)

        // What the root effect runs when the account goes away: forget, then load for nobody.
        // The server is not waited for: the loan went with the account.
        app.answer = { throw IOException("offline") }
        app.daily.accountChanged(viewer = null, sessionRestored = true)
        runCurrent()
        assertNull(app.store.loans.last())
        assertEquals("default", app.selected)
        assertNull(app.memory.lentThemeId)

        app.answer = { signedOut }
        app.daily.accountChanged(viewer = null, sessionRestored = true)
        runCurrent()
        assertEquals("default", app.selected)
        assertNull(app.store.loans.last())
    }

    @Test fun anAccountNotRestoredYetDoesNotEndARememberedLoan() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT + HOUR)
        val app = Launch(this, prefs, selected = "fire_ice").apply { answer = { signedOut } }
        start(app)
        // Right after launch nobody is signed in yet, because the saved session is still being
        // restored. Asking the server now would be asking for nobody, and its "no loan" would
        // end the loan of a player who is signed in.
        app.daily.accountChanged(viewer = null, sessionRestored = false)
        pass(10 * MINUTE)
        assertEquals("fire_ice", app.selected)
        assertEquals("fire_ice", app.memory.lentThemeId)

        app.answer = { lending("fire_ice") }
        app.daily.accountChanged(VIEWER, sessionRestored = true)
        runCurrent()
        assertEquals("fire_ice", app.selected)
        assertEquals("fire_ice", app.store.loans.last()?.themeId)
    }

    @Test fun aLoanThatRanOutIsNotRememberedAgainWhileItIsStillPublished() = runTest {
        val app = Launch(this, selected = "fire_ice").apply { answer = { lending("fire_ice") } }
        start(app)
        app.daily.refresh(VIEWER)
        pass(HOUR)
        assertEquals("default", app.selected)
        // The daily store keeps the loan it was given until its next successful load, and this
        // one fails. The player meanwhile bought HandStrudel+ and picked the theme again.
        app.store.owned = setOf("visual_pack")
        app.selected = "fire_ice"
        app.answer = { throw IOException("offline") }
        app.daily.refresh(VIEWER)
        pass(MINUTE)
        assertEquals(HOUR, app.daily.themeLoan.value?.expiresAtElapsedMs)
        assertNull("An ended loan is no loan", app.store.loans.last())
        assertNull(app.memory.lentThemeId)
        assertEquals("fire_ice", app.selected)
    }

    // ---- The server can't be asked -----------------------------------------------------------

    @Test fun whenEveryLoadFailsARememberedLoanStillEndsOnTheDeviceClock() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT + HOUR)
        val app = Launch(this, prefs, selected = "fire_ice").apply { answer = { throw IOException("offline") } }
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("Its time is not up", "fire_ice", app.selected)
        assertEquals("fire_ice", app.memory.lentThemeId)

        pass(HOUR - 1)
        assertEquals("fire_ice", app.selected)
        pass(1)
        assertEquals("default", app.selected)
        assertNull(app.memory.lentThemeId)
        assertTrue("The memory never lends anything", app.store.loans.all { it == null })
    }

    @Test fun aRememberedLoanWhoseTimeIsUpEndsAsSoonAsTheFirstLoadFails() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - 1)
        val app = Launch(this, prefs, selected = "fire_ice").apply { answer = { throw IOException("offline") } }
        start(app)
        assertEquals("fire_ice", app.selected)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("default", app.selected)
        assertNull(app.memory.lentThemeId)
    }

    @Test fun aLoanRememberedWithoutItsEndCountsAsOverWhenTheServerCannotBeAsked() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice")
        val app = Launch(this, prefs, selected = "fire_ice").apply { answer = { throw IOException("offline") } }
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("default", app.selected)
    }

    @Test fun settingTheDateBackOnlyKeepsARememberedLoanUntilTheServerAnswers() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT + HOUR)
        val app = Launch(this, prefs, selected = "fire_ice").apply {
            answer = { throw IOException("offline") }
            clockOffsetMs -= 30 * DAY
        }
        start(app)
        app.daily.refresh(VIEWER)
        pass(2 * HOUR)
        assertEquals("Offline, the device's date is all there is", "fire_ice", app.selected)
        assertTrue("But nothing is unlocked meanwhile", app.store.loans.all { it == null })

        app.answer = { noLoan }
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("default", app.selected)
        assertNull(app.memory.lentThemeId)
    }

    @Test fun aDateSetForwardEndsARememberedLoanWithinAMinute() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT + DAY)
        val app = Launch(this, prefs, selected = "fire_ice").apply { answer = { throw IOException("offline") } }
        start(app)
        app.daily.refresh(VIEWER)
        pass(5 * MINUTE)
        assertEquals("fire_ice", app.selected)
        app.clockOffsetMs += 2 * DAY
        pass(MINUTE)
        assertEquals("default", app.selected)
    }

    @Test fun aLoadThatSucceedsAfterFailuresPutsTheServersWordFirst() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT + 10 * MINUTE)
        val app = Launch(this, prefs, selected = "fire_ice").apply { answer = { throw IOException("offline") } }
        start(app)
        app.daily.refresh(VIEWER)
        pass(5 * MINUTE)
        // Back online: the loan runs for another hour from the server's now, longer than the
        // device remembered.
        app.answer = { lending("fire_ice") }
        app.daily.refresh(VIEWER)
        pass(30 * MINUTE)
        assertEquals("The remembered end no longer counts", "fire_ice", app.selected)
        assertEquals(WALL_AT_BOOT + 5 * MINUTE + HOUR, app.memory.lentUntilMs)
        pass(30 * MINUTE)
        assertEquals("default", app.selected)
    }

    // ---- The store's word that the theme is locked ---------------------------------------

    @Test fun theStoreLoadsWhatThePlayerOwnsBeforeAThemeIsTakenAway() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        // Right after launch the store knows nothing yet; the player has HandStrudel+.
        val app = Launch(this, prefs, selected = "fire_ice").apply {
            store.ownedOnceLoaded = setOf("visual_pack")
            store.loadTakesMs = 800
        }
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals(1, app.store.loads)
        assertEquals("Not decided before the store answered", "fire_ice", app.selected)
        assertEquals("fire_ice", app.memory.lentThemeId)
        pass(800)
        assertEquals("They own it", "fire_ice", app.selected)
        assertNull(app.memory.lentThemeId)
        assertEquals(1, app.store.loads)
    }

    @Test fun aPlayerWhoDoesNotOwnTheThemeLeavesItOnceTheStoreHasLoaded() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        val app = Launch(this, prefs, selected = "fire_ice").apply {
            store.ownedOnceLoaded = setOf("pro")
            store.loadTakesMs = 800
        }
        start(app)
        app.daily.refresh(VIEWER)
        pass(799)
        assertEquals("fire_ice", app.selected)
        pass(1)
        assertEquals("default", app.selected)
        assertEquals(1, app.store.loads)
    }

    @Test fun withoutAStoreKeyThereIsNothingToWaitFor() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        val app = Launch(this, prefs, selected = "fire_ice").apply {
            store.isConfigured = false
            store.loadTakesMs = NEVER
        }
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("default", app.selected)
        assertEquals(0, app.store.loads)
    }

    @Test fun aStoreThatDoesNotAnswerIsNotWaitedForForever() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        val app = Launch(this, prefs, selected = "fire_ice").apply { store.loadTakesMs = NEVER }
        start(app)
        app.daily.refresh(VIEWER)
        pass(StreakThemeLoanCoordinator.STORE_ANSWER_TIMEOUT_MS - 1)
        assertEquals("fire_ice", app.selected)
        pass(1)
        assertEquals("default", app.selected)
        assertNull(app.memory.lentThemeId)
    }

    @Test fun aStoreThatFailsToLoadKeepsItsLastWord() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        val app = Launch(this, prefs, selected = "fire_ice").apply { store.loadFails = true }
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("default", app.selected)
        assertNull(app.memory.lentThemeId)
    }

    @Test fun aSelectionChangedWhileTheStoreLoadsIsLeftAlone() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        val app = Launch(this, prefs, selected = "fire_ice").apply { store.loadTakesMs = 800 }
        start(app)
        app.daily.refresh(VIEWER)
        pass(400)
        app.selected = "mono"
        pass(400)
        assertEquals("mono", app.selected)
        assertNull(app.memory.lentThemeId)
    }

    @Test fun anEndedLoanIsNotLostWhenTheWaitForTheStoreIsInterrupted() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        val app = Launch(this, prefs, selected = "fire_ice").apply { store.loadTakesMs = 10_000 }
        start(app)
        app.daily.refresh(VIEWER)
        pass(5_000)
        // Something new from the daily store (here a failed reload) restarts the coordinator's
        // work in the middle of the wait.
        app.answer = { throw IOException("offline") }
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("fire_ice", app.selected)
        assertEquals("Still on record", "fire_ice", app.memory.lentThemeId)
        assertEquals("It asks the store again", 2, app.store.loads)
        pass(10_000)
        assertEquals("default", app.selected)
        assertNull(app.memory.lentThemeId)
    }

    @Test fun anEndedLoanIsNotLostWhenTheAppClosesWhileTheStoreLoads() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        val first = Launch(this, prefs, selected = "fire_ice").apply { store.loadTakesMs = NEVER }
        val running = start(first)
        first.daily.refresh(VIEWER)
        pass(1_000)
        running.cancel()
        runCurrent()
        assertEquals("fire_ice", first.selected)
        assertEquals("fire_ice", StreakThemeLoanMemory(prefs).lentThemeId)

        val second = Launch(this, prefs, selected = "fire_ice")
        start(second)
        second.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("default", second.selected)
        assertNull(StreakThemeLoanMemory(prefs).lentThemeId)
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR
        const val NEVER = Long.MAX_VALUE

        /** The device's date and time when the test's uptime clock reads 0. */
        val WALL_AT_BOOT = Instant.parse("2026-11-21T01:00:07Z").toEpochMilli()
        val VIEWER: UUID = UUID.fromString("20000000-0000-0000-0000-000000000009")

        /** `DailySoundDecodingTest.payload` answers at this server time. */
        val SERVER_NOW: Instant = Instant.parse("2026-11-21T01:00:00Z")

        /** The signed-in viewer has a 7-day streak that lends [themeId] for another [minutes]. */
        fun lending(themeId: String, minutes: Long = 60): DailySoundPayload = DailySoundDecodingTest.payload(
            """, "streak": {"current": 7, "alive": true,
                "theme_grant": {"theme_id": "$themeId", "expires_at": "${SERVER_NOW.plusSeconds(minutes * 60)}"}}""",
        )

        val noLoan: DailySoundPayload = DailySoundDecodingTest.payload(""", "streak": {"current": 2, "alive": true}""")
        val signedOut: DailySoundPayload = DailySoundDecodingTest.payload("")
    }
}
