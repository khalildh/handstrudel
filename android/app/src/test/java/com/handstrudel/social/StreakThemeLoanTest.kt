package com.handstrudel.social

import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.models.HAND_THEMES
import com.handstrudel.models.handTheme
import com.handstrudel.social.daily.DailySoundPayload
import com.handstrudel.social.daily.DailySoundStore
import com.handstrudel.social.daily.DailyStreak
import com.handstrudel.social.daily.StreakThemeLoanMemory
import com.handstrudel.social.daily.StreakThemeLoanRules
import com.handstrudel.store.StreakThemeLoan
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The hand theme a 7-day streak lends for a week (iOS `StreakThemeLoan`, `ContentView.onReceive($themeLoan)`). */
class StreakThemeLoanTest {
    private val grant = DailyStreak.ThemeGrant("fire_ice", Instant.parse("2026-11-28T18:00:00Z"))

    @Test fun aLoanRunsUntilItsExpiryOnTheMonotonicClock() {
        val loan = grant.loan(serverNow = Instant.parse("2026-11-28T17:00:00Z"), fetchedAtElapsedMs = 50_000)
        assertEquals(StreakThemeLoan("fire_ice", 50_000 + 3_600_000L), loan)
        assertTrue(loan.isActive("fire_ice", 50_000))
        assertTrue(loan.isActive("fire_ice", 50_000 + 3_599_999L))
        assertFalse(loan.isActive("fire_ice", 50_000 + 3_600_000L))
        assertFalse("Only the lent theme", loan.isActive("ocean", 50_000))
    }

    @Test fun aGrantThatAlreadyEndedLendsNothing() {
        val loan = grant.loan(serverNow = Instant.parse("2026-11-28T18:00:01Z"), fetchedAtElapsedMs = 50_000)
        assertFalse(loan.isActive("fire_ice", 50_000))
    }

    @Test fun theLoanIsMeasuredFromTheServersNowSoTheDeviceClockCannotExtendIt() = runTest {
        // The same answer from the server, read at two different uptimes (and whatever the
        // device's own date says): what is left of the loan is the same both times.
        val today = DailySoundPayload.decode(DailySoundDecodingTest.PAYLOAD)
        val left = java.time.Duration.between(today.serverNow, today.streak!!.themeGrant!!.expiresAt).toMillis()
        for (elapsed in listOf(0L, 86_400_000L, 400L * 86_400_000L)) {
            val store = DailySoundStore(load = { today }, elapsedMs = { elapsed })
            store.refresh()
            val loan = store.themeLoan.value!!
            assertEquals("purple_gold", loan.themeId)
            assertEquals(left, loan.expiresAtElapsedMs - elapsed)
            assertTrue(loan.isActive("purple_gold", elapsed + left - 1))
            assertFalse(loan.isActive("purple_gold", elapsed + left))
        }
    }

    @Test fun whenALoanEndsTheLentThemeFallsBackToTheFirstTheme() {
        val fire = handTheme("fire_ice")
        assertEquals("default", StreakThemeLoanRules.fallback(fire, "fire_ice") { false })
        assertEquals(HAND_THEMES[0].id, StreakThemeLoanRules.fallback(fire, "fire_ice") { false })
        assertNull("The player owns it", StreakThemeLoanRules.fallback(fire, "fire_ice") { true })
        assertNull("Another theme is selected", StreakThemeLoanRules.fallback(handTheme("ocean"), "fire_ice") { false })
        assertNull("No loan ended", StreakThemeLoanRules.fallback(fire, null) { false })
        assertNull(StreakThemeLoanRules.fallback(HAND_THEMES[0], "fire_ice") { true })
    }

    @Test fun theFallbackAsksAboutTheSelectedTheme() {
        val asked = mutableListOf<String>()
        StreakThemeLoanRules.fallback(handTheme("matrix"), "matrix") { asked += it.id; true }
        assertEquals(listOf("matrix"), asked)
    }

    @Test fun theLentThemeIsRememberedSoALoanThatEndsWhileTheAppIsClosedIsNoticed() {
        val prefs = InMemoryPrefsStore()
        val memory = StreakThemeLoanMemory(prefs)
        assertNull(memory.lentThemeId)
        assertNull("No loan and none before: nothing ended", memory.update(null))
        assertNull("A loan starts", memory.update("fire_ice"))
        assertNull("Still running", memory.update("fire_ice"))

        // The next launch reads the same preferences.
        val relaunched = StreakThemeLoanMemory(prefs)
        assertEquals("fire_ice", relaunched.lentThemeId)
        assertEquals("The server no longer lends it", "fire_ice", relaunched.update(null))
        assertNull(relaunched.lentThemeId)
        assertNull("Reported once", relaunched.update(null))

        relaunched.update("ocean")
        assertEquals("A new grant lends another theme", "ocean", relaunched.update("matrix"))
        assertEquals("matrix", StreakThemeLoanMemory(prefs).lentThemeId)
    }
}
