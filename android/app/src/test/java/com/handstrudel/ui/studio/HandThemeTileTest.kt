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

    /**
     * iOS draws a fixed "PLUS" capsule on locked filter and hand theme tiles. Android asks the
     * store (`lockBadgeText(packId)`), which answers "PLUS" for the pack ids only HandStrudel+
     * unlocks (iOS `StoreManager.plusOnlyPackIds`) and "PRO" for everything else. Stage's half
     * of the visible text is therefore the pack id each locked tile asks with; the store's half
     * is pinned in its `EntitlementsTest`. The seam's stub, in place until the store workstream
     * is merged, answers "PRO" for every pack, which is why this pins the ids and not the text.
     */
    @Test fun lockedFilterAndThemeTilesAskWithAHandStrudelPlusPackId() {
        val plusOnlyPackIds = setOf("filter_pack", "visual_pack", "theme_pack")
        val themes = HAND_THEMES.filter { it.isPremium }
        val filters = CAMERA_FILTERS.filter { it.isPremium }
        assertEquals(5, themes.size)
        assertEquals(13, filters.size)
        for (theme in themes) assertEquals(theme.id, "visual_pack", theme.packId)
        for (filter in filters) assertEquals(filter.id, "filter_pack", filter.packId)
        assertTrue((themes.map { it.packId } + filters.map { it.packId }).all { it in plusOnlyPackIds })
        // Free tiles are never locked, so they have no pack to ask with.
        for (theme in HAND_THEMES.filter { !it.isPremium }) assertEquals(theme.id, null, theme.packId)
        for (filter in CAMERA_FILTERS.filter { !it.isPremium }) assertEquals(filter.id, null, filter.packId)
    }
}
