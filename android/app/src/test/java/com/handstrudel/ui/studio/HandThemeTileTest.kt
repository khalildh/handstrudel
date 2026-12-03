package com.handstrudel.ui.studio

import com.handstrudel.store.StoreGate
import com.handstrudel.store.UnconfiguredStoreGate
import com.handstrudel.store.lockBadgeText
import com.handstrudel.ui.studio.common.PaywallHost
import com.handstrudel.ui.studio.sheet.handThemeLockState
import com.handstrudel.ui.studio.visual.CAMERA_FILTERS
import com.handstrudel.ui.studio.visual.HAND_THEMES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hand theme tiles in the control sheet (iOS 1.0.2 `handThemeSection`): lock, state text, badge. */
class HandThemeTileTest {

    @Test fun accessibilityStateMatchesIos() {
        assertEquals("Locked", handThemeLockState(true))
        assertEquals("Unlocked", handThemeLockState(false))
    }

    @Test fun freeThemesAreNeverLockedAndPremiumOnesNeedTheirPack() {
        val host = PaywallHost(UnconfiguredStoreGate())
        for (theme in HAND_THEMES) {
            assertEquals(theme.id, theme.isPremium, host.isThemeLocked(theme.id, theme.isPremium, theme.packId))
        }
        assertTrue(HAND_THEMES.any { it.isPremium })
        assertTrue(HAND_THEMES.any { !it.isPremium })
    }

    @Test fun aThemeOnLoanFromAStreakIsUnlockedWithoutItsPack() {
        // The store decides (iOS `isUnlocked(theme:)` also honours the 7-day streak loan).
        val loaned = HAND_THEMES.first { it.isPremium }
        val host = PaywallHost(object : StoreGate by UnconfiguredStoreGate() {
            override fun isThemeUnlocked(themeId: String, isPremium: Boolean, packId: String?) =
                !isPremium || themeId == loaned.id
        })
        assertFalse(host.isThemeLocked(loaned.id, loaned.isPremium, loaned.packId))
        // The pack itself stays locked, and so do the other premium themes.
        assertTrue(host.isLocked(loaned.packId))
        for (theme in HAND_THEMES.filter { it.isPremium && it.id != loaned.id }) {
            assertTrue(theme.id, host.isThemeLocked(theme.id, theme.isPremium, theme.packId))
        }
    }

    @Test fun lockCapsulesAskTheStoreForTheirText() {
        // Stage only calls the store's seam; whatever it answers is a short upper-case word.
        for (packId in (HAND_THEMES.map { it.packId } + CAMERA_FILTERS.map { it.packId }).distinct()) {
            val text = lockBadgeText(packId)
            assertTrue("$packId -> $text", text == "PRO" || text == "PLUS")
        }
    }
}
