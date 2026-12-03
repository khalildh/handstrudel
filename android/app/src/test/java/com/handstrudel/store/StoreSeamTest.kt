package com.handstrudel.store

import android.app.Activity
import com.handstrudel.models.MusicKey
import com.handstrudel.models.SOUNDFONT_INSTRUMENTS
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.SoundSetup
import com.handstrudel.models.SoundSetupMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * The 1.0.2 store seam (S4) as every fake and `UnconfiguredStoreGate` see it: the `StoreGate` defaults,
 * the unlock offer's texts, the theme loan's clock rule and the lock badge. `StoreManagerTest` and
 * `LockedSoundTest` cover the real store. Owner: store.
 */
class StoreSeamTest {
    private val free = SOUNDFONT_INSTRUMENTS.first { !it.isPremium }
    private val premium = SOUNDFONT_INSTRUMENTS.first { it.isPremium }

    private fun setup(instrument: String, useSoundFont: Boolean = true) = SoundSetup(
        instrument = instrument, waveform = "sawtooth", key = MusicKey.C, scale = ScaleSelection.PENTATONIC,
        progression = "free", mode = SoundSetupMode.SCALE_CHORD_MELODY, bpm = 120.0, useSoundFont = useSoundFont,
        autoStrum = false, padVolume = 0.6, gridOctave = 3, gridRange = 2,
    )

    /** A gate that owns exactly [packs]; the 1.0.2 members are the interface's defaults. */
    private class Owning(private val packs: Set<String>) : StoreGate {
        override val isConfigured = true
        override val state: StateFlow<StoreState> = MutableStateFlow(StoreState())
        override fun isUnlocked(packId: String?): Boolean = packId == null || packId in packs
        override val hasProAccess: Boolean get() = "pro" in packs
        override val hasPlusFeatures = false
        override val hasSubscription = false
        override suspend fun purchase(activity: Activity, productId: String): PurchaseResult = PurchaseResult.Failed("unused")
        override suspend fun restore(packId: String?): RestoreOutcome? = null
        override suspend fun logIn(appUserId: String) = Unit
        override suspend fun logOut() = Unit
        override fun bind(userId: StateFlow<UUID?>) = Unit
    }

    @Test fun aSoundIsLockedOnlyWhenItIsPlayableAndNeedsSomethingNotOwned() {
        val store: StoreGate = UnconfiguredStoreGate()
        assertFalse(store.isLocked(setup(free.id)))
        assertTrue(store.isLocked(setup(premium.id)))
        // The synth is what plays, so the unused premium SoundFont does not lock the sound.
        assertFalse(store.isLocked(setup(premium.id, useSoundFont = false)))
        // Invalid is "unavailable", never "locked" (iOS `isLocked`).
        assertFalse(store.isLocked(setup("no_such_instrument")))
        assertFalse(store.isLocked(setup(premium.id).copy(bpm = 5.0)))

        assertFalse(Owning(setOf("pro")).isLocked(setup(premium.id)))
        assertTrue(Owning(setOf("theme_pack")).isLocked(setup(premium.id)))
    }

    @Test fun defaultsOwnNothingAndLendNothing() {
        val store: StoreGate = UnconfiguredStoreGate()
        assertFalse(store.ownsPro)
        assertFalse(Owning(setOf("pro")).ownsPro)
        assertTrue(store.isThemeUnlocked("classic", isPremium = false, packId = null))
        assertFalse(store.isThemeUnlocked("neon", isPremium = true, packId = "theme_pack"))
        // A premium theme without a pack is not "free content" (iOS `isUnlocked(theme:)`).
        assertFalse(store.isThemeUnlocked("neon", isPremium = true, packId = null))
        assertTrue(Owning(setOf("theme_pack")).isThemeUnlocked("neon", isPremium = true, packId = "theme_pack"))
        // Ignored until store implements it; must not throw.
        store.setStreakThemeLoan(StreakThemeLoan("neon", expiresAtElapsedMs = 1_000))
        store.setStreakThemeLoan(null)
        assertFalse(store.isThemeUnlocked("neon", isPremium = true, packId = "theme_pack"))
    }

    @Test fun theUnlockOfferNamesTheInstrumentAndTheSetup() {
        val sound = setup(premium.id)
        val offer = LockedSoundOffer(sound)
        assertEquals("Unlock ${premium.name}", offer.title)
        assertTrue(sound.presetDetails.endsWith("120 BPM · Free layout"))
        assertEquals(
            "${sound.presetDetails}. This sound uses Pro: unlock every instrument, scale, and chord progression.",
            offer.detail,
        )
        assertEquals("Unlock Saw", LockedSoundOffer(setup(premium.id, useSoundFont = false)).title)
        assertEquals("Unlock this sound", LockedSoundOffer(setup("no_such_instrument")).title)
        // Every offer is its own instance, so the same sound can be offered again.
        assertNotEquals(offer, LockedSoundOffer(sound))
    }

    @Test fun aThemeLoanEndsOnTheMonotonicClock() {
        val loan = StreakThemeLoan("neon", expiresAtElapsedMs = 10_000)
        assertTrue(loan.isActive("neon", nowElapsedMs = 0))
        assertTrue(loan.isActive("neon", nowElapsedMs = 9_999))
        assertFalse(loan.isActive("neon", nowElapsedMs = 10_000))
        assertFalse(loan.isActive("neon", nowElapsedMs = 20_000))
        assertFalse(loan.isActive("aurora", nowElapsedMs = 0))
    }

    @Test fun theLockBadgeSaysPlusForLooksAndProForMusic() {
        assertEquals("PRO", lockBadgeText("pro"))
        assertEquals("PRO", lockBadgeText(null))
        assertEquals("PRO", lockBadgeText("scale_pack"))
        assertEquals("PLUS", lockBadgeText("filter_pack"))
        assertEquals("PLUS", lockBadgeText("theme_pack"))
    }

    @Test fun theUnconfiguredGateSaysWhyNothingCanBeBought() = kotlinx.coroutines.test.runTest {
        val store = UnconfiguredStoreGate()
        assertEquals(
            PurchaseResult.Failed("Purchases are unavailable in this test build."),
            store.purchase(Activity(), ProductIds.PRO),
        )
        assertFalse(store.isConfigured)
        assertTrue(store.state.value.products.isEmpty())
    }
}
