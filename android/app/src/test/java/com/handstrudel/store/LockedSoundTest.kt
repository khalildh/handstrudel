package com.handstrudel.store

import com.handstrudel.models.CHORD_PROGRESSIONS
import com.handstrudel.models.MusicKey
import com.handstrudel.models.SOUNDFONT_INSTRUMENTS
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.SoundSetup
import com.handstrudel.models.SoundSetupMode
import com.handstrudel.store.FakePurchasesBackend.Companion.customer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A posted sound that needs Pro (1.0.2 #105): when the real store calls it locked (iOS
 * `SoundSetup.isLocked(unlocked:)` with `storeManager.isUnlocked`), and what its unlock screen
 * says (iOS `LockedSoundOffer`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LockedSoundTest {
    private val freeInstrument = SOUNDFONT_INSTRUMENTS.first { !it.isPremium }
    private val proInstrument = SOUNDFONT_INSTRUMENTS.first { it.isPremium }
    private val proScale = ScaleSelection.allBuiltIn.first { it.isPremium }
    private val proProgression = CHORD_PROGRESSIONS.first { it.isPremium }

    private val free = SoundSetup(
        instrument = freeInstrument.id, waveform = "sawtooth", key = MusicKey.C, scale = ScaleSelection.PENTATONIC,
        progression = "free", mode = SoundSetupMode.SCALE_CHORD_MELODY, bpm = 120.0, useSoundFont = true,
        autoStrum = false, padVolume = 0.6, gridOctave = 3, gridRange = 2,
    )
    private val withProInstrument = free.copy(instrument = proInstrument.id)
    private val withProScale = free.copy(scale = proScale)
    private val withProProgression = free.copy(progression = proProgression.id)
    private val invalid = free.copy(instrument = "no_such_instrument")

    private fun TestScope.store(info: CustomerSnapshot?) =
        StoreManager(info?.let(::FakePurchasesBackend), scope = backgroundScope, debug = null)

    @Test fun theFixturesAreWhatTheyClaim() {
        assertTrue(free.isValid)
        assertTrue(free.requiredPacks.isEmpty())
        assertEquals(listOf("pro"), withProInstrument.requiredPacks)
        assertEquals(listOf("pro"), withProScale.requiredPacks)
        assertEquals(listOf("pro"), withProProgression.requiredPacks)
        assertFalse(invalid.isValid)
    }

    @Test fun withoutPro_aSoundThatNeedsProIsLocked() = runTest(UnconfinedTestDispatcher()) {
        val store = store(CustomerSnapshot())
        assertFalse(store.isLocked(free))
        assertTrue(store.isLocked(withProInstrument))
        assertTrue(store.isLocked(withProScale))
        assertTrue(store.isLocked(withProProgression))
    }

    @Test fun anInvalidSetupIsNeverLocked() = runTest(UnconfinedTestDispatcher()) {
        // It is unavailable: there is nothing to unlock, so it must not get the unlock screen.
        val store = store(CustomerSnapshot())
        assertFalse(store.isLocked(invalid))
        assertFalse(store.isLocked(withProInstrument.copy(bpm = 5.0)))
        assertFalse(store.isLocked(withProScale.copy(version = 2)))
        assertFalse(store.isLocked(withProInstrument.copy(progression = "no_such_progression")))
    }

    @Test fun theInactiveSoundSourceDoesNotLockASound() = runTest(UnconfinedTestDispatcher()) {
        // The synth is what plays, so the premium SoundFont that is not used does not count.
        val store = store(CustomerSnapshot())
        assertFalse(store.isLocked(withProInstrument.copy(useSoundFont = false)))
        assertTrue(store.isLocked(withProScale.copy(useSoundFont = false)))
    }

    @Test fun proUnlocksEveryPostedSound() = runTest(UnconfinedTestDispatcher()) {
        val store = store(customer(ProductIds.PRO, listOf(Entitlements.PRO)))
        listOf(free, withProInstrument, withProScale, withProProgression).forEach { assertFalse(store.isLocked(it)) }
    }

    @Test fun plusUnlocksEveryPostedSound() = runTest(UnconfinedTestDispatcher()) {
        val store = store(CustomerSnapshot(activeSubscriptions = setOf(ProductIds.PLUS_YEARLY)))
        listOf(free, withProInstrument, withProScale, withProProgression).forEach { assertFalse(store.isLocked(it)) }
    }

    @Test fun aKitBoughtBeforeDoesNotUnlockAProSound() = runTest(UnconfinedTestDispatcher()) {
        val store = store(customer(ProductIds.KIT_808, listOf(Entitlements.KIT_808)))
        assertTrue(store.isLocked(withProInstrument))
        assertTrue(store.isLocked(withProScale))
    }

    @Test fun withoutAStoreKey_aProSoundIsLockedAndAFreeOneIsNot() = runTest(UnconfinedTestDispatcher()) {
        val store = store(null)
        assertFalse(store.isLocked(free))
        assertTrue(store.isLocked(withProInstrument))
        assertFalse(store.isLocked(invalid))
    }

    @Test fun aPurchaseUnlocksTheSoundThatWasOffered() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val store = StoreManager(backend, scope = backgroundScope, debug = null)
        assertTrue(store.isLocked(withProInstrument))
        backend.push(customer(ProductIds.PRO, listOf(Entitlements.PRO)))
        assertFalse(store.isLocked(withProInstrument))
    }

    // The unlock screen's texts

    @Test fun theOfferNamesTheSoundFontInstrument() {
        val offer = LockedSoundOffer(withProInstrument)
        assertEquals("Unlock ${proInstrument.name}", offer.title)
        assertEquals(
            "C Major Pentatonic · 120 BPM · Free layout. This sound uses Pro: unlock every instrument, scale, and chord progression.",
            offer.detail,
        )
    }

    @Test fun theOfferNamesTheSynthWhenTheSynthPlays() {
        val offer = LockedSoundOffer(withProScale.copy(useSoundFont = false))
        assertEquals("Unlock Saw", offer.title)
        assertTrue(offer.detail.startsWith("C ${proScale.displayName} · 120 BPM"))
        assertTrue(offer.detail.endsWith(". This sound uses Pro: unlock every instrument, scale, and chord progression."))
    }

    @Test fun anUnknownInstrumentGetsTheGenericTitle() {
        assertEquals("Unlock this sound", LockedSoundOffer(invalid).title)
        assertEquals("Unlock this sound", LockedSoundOffer(free.copy(useSoundFont = false, waveform = "no_such_wave")).title)
    }

    @Test fun theOfferDescribesAProgressionByName() {
        val offer = LockedSoundOffer(withProProgression)
        assertTrue(offer.detail, offer.detail.startsWith("C Major Pentatonic · 120 BPM · ${proProgression.name}. "))
    }

    @Test fun everyOfferIsItsOwn() {
        // The same sound can be offered again after its unlock screen was closed.
        assertNotEquals(LockedSoundOffer(withProInstrument), LockedSoundOffer(withProInstrument))
    }
}
