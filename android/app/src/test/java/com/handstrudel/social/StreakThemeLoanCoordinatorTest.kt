package com.handstrudel.social

import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.social.daily.DailySoundPayload
import com.handstrudel.social.daily.DailySoundStore
import com.handstrudel.social.daily.StreakThemeLoanCoordinator
import com.handstrudel.social.daily.StreakThemeLoanMemory
import com.handstrudel.store.StoreGate
import com.handstrudel.store.StoreState
import com.handstrudel.store.StreakThemeLoan
import com.handstrudel.store.UnconfiguredStoreGate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
 * on virtual time: the loan reaches the store, and the player leaves a hand theme that is not
 * unlocked, however the app learns that: the loan ended, or the store loaded what is owned.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StreakThemeLoanCoordinatorTest {
    /**
     * A configured store. It knows what the player owns ([owned]) once it has loaded
     * ([StoreState.entitlementsLoaded]); a test that starts with [loaded] = false has it answer
     * later with [answer].
     */
    private class FakeStore(private val elapsedMs: () -> Long, loaded: Boolean) : StoreGate by UnconfiguredStoreGate() {
        override var isConfigured = true
        private val _state = MutableStateFlow(StoreState(entitlementsLoaded = loaded))
        override val state: StateFlow<StoreState> = _state
        var owned = emptySet<String>()
        /** How often the store was told to reload: the coordinator never does. */
        var reloads = 0
        val loans = mutableListOf<StreakThemeLoan?>()

        /** The store has loaded what the player owns, or what they own has changed. */
        fun answer(owns: Set<String> = owned) {
            owned = owns
            _state.value = _state.value.copy(entitlementsLoaded = true, activeEntitlements = owns)
        }

        override fun isUnlocked(packId: String?) = packId == null || packId in owned
        override fun isThemeUnlocked(themeId: String, isPremium: Boolean, packId: String?) =
            !isPremium || (packId != null && isUnlocked(packId)) || loans.lastOrNull()?.isActive(themeId, elapsedMs()) == true
        override fun setStreakThemeLoan(loan: StreakThemeLoan?) { loans += loan }
        override suspend fun refresh() { reloads++ }
    }

    /**
     * One launch of the app. [prefs] outlives it, like the preferences file. With [storeLoaded]
     * false the store has not said yet what the player owns.
     */
    private class Launch(
        scope: TestScope,
        prefs: InMemoryPrefsStore = InMemoryPrefsStore(),
        var selected: String = "default",
        storeLoaded: Boolean = true,
    ) {
        /** How far the device's date and time are from the uptime clock; the player can move it. */
        var clockOffsetMs = WALL_AT_BOOT
        val elapsed = { scope.currentTime }
        val wallClock = { clockOffsetMs + scope.currentTime }
        var answer: () -> DailySoundPayload = { noLoan }
        val memory = StreakThemeLoanMemory(prefs)
        val daily = DailySoundStore(load = { answer() }, elapsedMs = elapsed)
        val store = FakeStore(elapsed, storeLoaded)
        val coordinator = StreakThemeLoanCoordinator(daily, memory, store, { selected }, { selected = it }, elapsed, wallClock)
    }

    private fun TestScope.start(app: Launch): Job = backgroundScope.launch { app.coordinator.run() }.also { runCurrent() }

    /** The store of [app] loads what the player owns, [ms] from now. */
    private fun TestScope.storeAnswersIn(ms: Long, app: Launch, owns: Set<String> = emptySet()): Job =
        backgroundScope.launch { delay(ms); app.store.answer(owns) }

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
        assertEquals("The store is never told to reload", 0, app.store.reloads)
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
        assertEquals(0, app.store.reloads)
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
        assertEquals(0, app.store.reloads)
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
        val app = Launch(this, prefs, selected = "fire_ice", storeLoaded = false)
        storeAnswersIn(800, app, owns = setOf("visual_pack"))
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("Not decided before the store answered", "fire_ice", app.selected)
        assertEquals("fire_ice", app.memory.lentThemeId)
        pass(800)
        assertEquals("They own it", "fire_ice", app.selected)
        assertNull(app.memory.lentThemeId)
        assertEquals("The store loads by itself; nobody asks it to reload", 0, app.store.reloads)
    }

    @Test fun aPlayerWhoDoesNotOwnTheThemeLeavesItOnceTheStoreHasLoaded() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        val app = Launch(this, prefs, selected = "fire_ice", storeLoaded = false)
        storeAnswersIn(800, app, owns = setOf("pro"))
        start(app)
        app.daily.refresh(VIEWER)
        pass(799)
        assertEquals("fire_ice", app.selected)
        pass(1)
        assertEquals("default", app.selected)
        assertNull(app.memory.lentThemeId)
        assertEquals(0, app.store.reloads)
    }

    @Test fun withoutAStoreKeyThereIsNothingToWaitFor() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        // No key: the store never loads anything, and never will.
        val app = Launch(this, prefs, selected = "fire_ice", storeLoaded = false).apply { store.isConfigured = false }
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("default", app.selected)
        assertEquals(0, app.store.reloads)
    }

    @Test fun aStoreThatDoesNotAnswerIsNotWaitedForForever() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        val app = Launch(this, prefs, selected = "fire_ice", storeLoaded = false)
        start(app)
        app.daily.refresh(VIEWER)
        pass(StreakThemeLoanCoordinator.STORE_ANSWER_TIMEOUT_MS - 1)
        assertEquals("fire_ice", app.selected)
        pass(1)
        assertEquals("default", app.selected)
        assertNull(app.memory.lentThemeId)
    }

    @Test fun aStoreThatAnswersAfterTheWaitStillHasTheLastWordOnTheSelection() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        val app = Launch(this, prefs, selected = "fire_ice", storeLoaded = false)
        start(app)
        app.daily.refresh(VIEWER)
        pass(StreakThemeLoanCoordinator.STORE_ANSWER_TIMEOUT_MS)
        assertEquals("The ended loan was not kept waiting", "default", app.selected)
        // The player picks a free theme; the store answers at last, and they own nothing.
        app.selected = "mono"
        app.store.answer(emptySet())
        runCurrent()
        assertEquals("A free theme is never taken away", "mono", app.selected)
        assertNull(app.memory.lentThemeId)
    }

    @Test fun aSelectionChangedWhileTheStoreLoadsIsLeftAlone() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        val app = Launch(this, prefs, selected = "fire_ice", storeLoaded = false)
        storeAnswersIn(800, app)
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
        val app = Launch(this, prefs, selected = "fire_ice", storeLoaded = false)
        storeAnswersIn(10_000, app)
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
        pass(5_000)
        assertEquals("The store answered: they do not own it", "default", app.selected)
        assertNull(app.memory.lentThemeId)
        assertEquals(0, app.store.reloads)
    }

    @Test fun anEndedLoanIsNotLostWhenTheAppClosesWhileTheStoreLoads() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        val first = Launch(this, prefs, selected = "fire_ice", storeLoaded = false)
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

    // ---- A selection restored at launch (iOS starts every launch on the first theme) ----------

    @Test fun anotherLockedThemeIsNotJudgedBeforeTheStoreHasLoaded() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT - DAY)
        // Another HandStrudel+ theme is selected, and the store has not said yet that it is owned.
        val app = Launch(this, prefs, selected = "ocean", storeLoaded = false)
        start(app)
        app.daily.refresh(VIEWER)
        pass(HOUR)
        assertEquals("A blank is not the store's word", "ocean", app.selected)
        assertNull("The ended loan is settled all the same", app.memory.lentThemeId)
        assertEquals(0, app.store.reloads)
    }

    @Test fun aSubscribersThemeIsKeptWhenTheStoreLoads() = runTest {
        val app = Launch(this, selected = "ocean", storeLoaded = false)
        storeAnswersIn(800, app, owns = setOf("visual_pack"))
        start(app)
        app.daily.refresh(VIEWER)
        pass(HOUR)
        assertEquals("ocean", app.selected)
    }

    @Test fun aThemeKeptFromASubscriptionThatEndedIsLeftOnceTheStoreHasLoaded() = runTest {
        // Selected while HandStrudel+ was active and restored at this launch; the subscription
        // has ended since.
        val app = Launch(this, selected = "ocean", storeLoaded = false)
        storeAnswersIn(800, app, owns = setOf("pro"))
        start(app)
        app.daily.refresh(VIEWER)
        pass(799)
        assertEquals("ocean", app.selected)
        pass(1)
        assertEquals("default", app.selected)
    }

    @Test fun aRestoredThemeIsNotJudgedBeforeTheServerSaidWhatItLends() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT + HOUR)
        // The store has loaded: the player owns nothing. The lent theme is selected, and the
        // loan that unlocks it has not arrived yet.
        val app = Launch(this, prefs, selected = "fire_ice").apply { answer = { lending("fire_ice") } }
        start(app)
        pass(10 * MINUTE)
        assertEquals("Nobody has asked the server yet", "fire_ice", app.selected)

        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("fire_ice", app.selected)
    }

    @Test fun aLockedThemeIsLeftWhenTheServerLendsAnotherOne() = runTest {
        val app = Launch(this, selected = "ocean").apply { answer = { lending("fire_ice") } }
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("The loan is on another theme", "default", app.selected)
        assertEquals("fire_ice", app.memory.lentThemeId)
    }

    @Test fun offlineALockedThemeThatWasNeverLentIsLeft() = runTest {
        val app = Launch(this, selected = "ocean").apply { answer = { throw IOException("offline") } }
        start(app)
        assertEquals("ocean", app.selected)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("default", app.selected)
    }

    @Test fun offlineARememberedLoanKeepsOnlyItsOwnTheme() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT + HOUR)
        val app = Launch(this, prefs, selected = "ocean").apply { answer = { throw IOException("offline") } }
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("default", app.selected)
        assertEquals("The loan itself still stands", "fire_ice", app.memory.lentThemeId)
        pass(HOUR)
        assertNull(app.memory.lentThemeId)
    }

    @Test fun offlineNothingIsTakenAwayBeforeTheStoreHasLoaded() = runTest {
        val app = Launch(this, selected = "ocean", storeLoaded = false).apply { answer = { throw IOException("offline") } }
        start(app)
        app.daily.refresh(VIEWER)
        pass(HOUR)
        assertEquals("ocean", app.selected)
        app.store.answer(setOf("visual_pack"))
        runCurrent()
        assertEquals("They own it", "ocean", app.selected)
    }

    @Test fun withoutAStoreKeyALockedSelectionIsLeftAsSoonAsTheServerAnswered() = runTest {
        val app = Launch(this, selected = "ocean", storeLoaded = false).apply { store.isConfigured = false }
        start(app)
        assertEquals("ocean", app.selected)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("default", app.selected)
    }

    @Test fun aFreeThemeIsNeverLeft() = runTest {
        val app = Launch(this, selected = "mono")
        start(app)
        app.daily.refresh(VIEWER)
        pass(HOUR)
        assertEquals("mono", app.selected)
    }

    // ---- What the player owns changes with the app open ---------------------------------------

    @Test fun aThemeIsLeftWhenTheSubscriptionEndsWithTheAppOpen() = runTest {
        val app = Launch(this, selected = "ocean").apply { store.answer(setOf("visual_pack")) }
        start(app)
        app.daily.refresh(VIEWER)
        pass(HOUR)
        assertEquals("ocean", app.selected)
        // The subscription ends, or the player signs out of the account that had it.
        app.store.answer(emptySet())
        runCurrent()
        assertEquals("default", app.selected)
    }

    @Test fun aPurchaseWithTheAppOpenChangesNothing() = runTest {
        val app = Launch(this, selected = "mono")
        start(app)
        app.daily.refresh(VIEWER)
        runCurrent()
        app.store.answer(setOf("visual_pack"))
        app.selected = "ocean"
        pass(HOUR)
        assertEquals("ocean", app.selected)
    }

    @Test fun theLentThemeIsKeptWhenWhatThePlayerOwnsChangesDuringTheLoan() = runTest {
        val app = Launch(this, selected = "fire_ice").apply { answer = { lending("fire_ice") } }
        start(app)
        app.daily.refresh(VIEWER)
        pass(HOUR / 2)
        // The player buys Pro in the middle of the loan: the lent theme is still only lent.
        app.store.answer(setOf("pro"))
        pass(HOUR / 2 - 1)
        assertEquals("fire_ice", app.selected)
        assertEquals("fire_ice", app.memory.lentThemeId)
        pass(1)
        assertEquals("The loan still ends on time", "default", app.selected)
        assertNull(app.memory.lentThemeId)
    }

    @Test fun whatThePlayerOwnsIsNotJudgedBeforeTheServerSaidWhatItLends() = runTest {
        val prefs = InMemoryPrefsStore()
        StreakThemeLoanMemory(prefs).update("fire_ice", WALL_AT_BOOT + HOUR)
        val app = Launch(this, prefs, selected = "fire_ice", storeLoaded = false).apply { answer = { lending("fire_ice") } }
        start(app)
        // The store loads first, and the player owns nothing; the loan has not arrived yet.
        app.store.answer(emptySet())
        pass(10 * MINUTE)
        assertEquals("fire_ice", app.selected)
        app.daily.refresh(VIEWER)
        runCurrent()
        assertEquals("fire_ice", app.selected)
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR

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
