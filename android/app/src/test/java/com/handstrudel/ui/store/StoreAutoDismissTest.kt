package com.handstrudel.ui.store

import android.app.Activity
import com.handstrudel.models.MusicKey
import com.handstrudel.models.SOUNDFONT_INSTRUMENTS
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.SoundSetup
import com.handstrudel.models.SoundSetupMode
import com.handstrudel.store.CustomerSnapshot
import com.handstrudel.store.Entitlements
import com.handstrudel.store.FakePurchasesBackend
import com.handstrudel.store.FakePurchasesBackend.Companion.customer
import com.handstrudel.store.LockedSoundOffer
import com.handstrudel.store.ProductIds
import com.handstrudel.store.PurchaseResult
import com.handstrudel.store.RestoreOutcome
import com.handstrudel.store.StoreCancelledException
import com.handstrudel.store.StoreGate
import com.handstrudel.store.StoreManager
import com.handstrudel.store.StoreOffer
import com.handstrudel.store.UnconfiguredStoreGate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The store closing itself (iOS `StoreView`: `.onChange(of: isTargetUnlocked) { if $0 { dismiss() } }`):
 * opened for a locked item, it closes as soon as that item is unlocked, and only then. These run
 * the two pieces `StoreContent` is made of ([isTargetUnlocked], [UnlockWatch]) against the real
 * manager; the Compose wiring around them is not exercised here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StoreAutoDismissTest {

    /** What `StoreContent` does: note the answer when it opens, ask again whenever the store's state changed. */
    private class OpenStore(private val store: StoreGate, private val presentation: StorePresentation) {
        var dismissals = 0
            private set
        private val watch = UnlockWatch(presentation.isTargetUnlocked(store))

        fun stateChanged() {
            if (watch.turnedUnlocked(presentation.isTargetUnlocked(store))) dismissals++
        }
    }

    private val plusMember = CustomerSnapshot(
        activeEntitlements = setOf(Entitlements.PRO, Entitlements.PLUS_FEATURES),
        activeSubscriptions = setOf(ProductIds.PLUS_YEARLY),
        allPurchasedProductIds = setOf(ProductIds.PLUS_YEARLY),
    )

    private fun TestScope.store(backend: FakePurchasesBackend) = StoreManager(backend, scope = backgroundScope, debug = null)

    // The watch itself

    @Test fun theWatchFiresOnTheChangeFromLockedToUnlocked() {
        val watch = UnlockWatch(wasUnlocked = false)
        assertFalse(watch.turnedUnlocked(false))
        assertTrue(watch.turnedUnlocked(true))
        // Once: the same answer again is not a change.
        assertFalse(watch.turnedUnlocked(true))
        // Locked again (a refund, an account switch), then unlocked again: a new change, like iOS `onChange`.
        assertFalse(watch.turnedUnlocked(false))
        assertTrue(watch.turnedUnlocked(true))
    }

    @Test fun aStoreOpenedForSomethingAlreadyUnlockedStaysOpen() {
        val watch = UnlockWatch(wasUnlocked = true)
        assertFalse(watch.turnedUnlocked(true))
        assertFalse(watch.turnedUnlocked(true))
    }

    @Test fun thePlainStoreHasNoTarget() {
        val store = UnconfiguredStoreGate()
        assertFalse(StorePresentation().isTargetUnlocked(store))
        // Nothing paid unlocks without a store key.
        assertFalse(StorePresentation.proPaywall().isTargetUnlocked(store))
        assertFalse(StorePresentation.upgrade("theme_pack").isTargetUnlocked(store))
    }

    // With the manager

    @Test fun theProPaywallClosesWhenProIsBought() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { customer(it, listOf(Entitlements.PRO)) }
        val store = store(backend)
        val open = OpenStore(store, StorePresentation.proPaywall())

        store.refresh()
        open.stateChanged()
        assertEquals(0, open.dismissals)

        assertEquals(PurchaseResult.Success, store.purchase(Activity(), ProductIds.PRO))
        open.stateChanged()
        assertEquals(1, open.dismissals)

        // Later state changes do not close it again.
        store.refresh()
        open.stateChanged()
        assertEquals(1, open.dismissals)
    }

    @Test fun theProPaywallClosesWhenTheSubscriptionIsBought() = runTest(UnconfinedTestDispatcher()) {
        // HandStrudel+ includes everything in Pro.
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { plusMember }
        val store = store(backend)
        val open = OpenStore(store, StorePresentation.proPaywall())

        store.purchase(Activity(), ProductIds.PLUS_YEARLY)
        open.stateChanged()
        assertEquals(1, open.dismissals)
    }

    @Test fun aCancelledOrFailedPurchaseLeavesTheStoreOpen() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val store = store(backend)
        val open = OpenStore(store, StorePresentation.proPaywall())

        backend.purchaseHandler = { throw StoreCancelledException() }
        store.purchase(Activity(), ProductIds.PRO)
        open.stateChanged()
        backend.purchaseHandler = { throw IllegalStateException("Payment declined") }
        store.purchase(Activity(), ProductIds.PRO)
        open.stateChanged()
        assertEquals(0, open.dismissals)
    }

    @Test fun aLockedLookStaysOpenAfterBuyingPro_andClosesAfterSubscribing() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val store = store(backend)
        val presentation = StorePresentation.upgrade("theme_pack")
        assertEquals(StoreOffer.PLUS, presentation.highlight)
        val open = OpenStore(store, presentation)

        // Pro does not unlock camera filters or hand themes: the visit is not over.
        backend.purchaseHandler = { customer(it, listOf(Entitlements.PRO)) }
        store.purchase(Activity(), ProductIds.PRO)
        open.stateChanged()
        assertEquals(0, open.dismissals)

        backend.purchaseHandler = { plusMember.copy(allPurchasedProductIds = setOf(ProductIds.PRO, ProductIds.PLUS_YEARLY)) }
        store.purchase(Activity(), ProductIds.PLUS_YEARLY)
        open.stateChanged()
        assertEquals(1, open.dismissals)
    }

    @Test fun aLockedMusicItemClosesWhenARestoreFindsItsOldKit() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        backend.restoreHandler = { customer(ProductIds.KIT_808, listOf(Entitlements.KIT_808)) }
        val store = store(backend)
        val kit = OpenStore(store, StorePresentation.upgrade("kit_808"))
        // The Pro paywall waits for Pro itself: an old kit does not close it.
        val pro = OpenStore(store, StorePresentation.proPaywall())

        assertEquals(RestoreOutcome.ACCESS_AVAILABLE, store.restore("kit_808"))
        kit.stateChanged()
        pro.stateChanged()
        assertEquals(1, kit.dismissals)
        assertEquals(0, pro.dismissals)
    }

    @Test fun theStoreClosesWhenAnEntitlementArrivesFromElsewhere() = runTest(UnconfinedTestDispatcher()) {
        // An invite reward, or a purchase finishing on another device: RevenueCat pushes the new info.
        val backend = FakePurchasesBackend()
        val store = store(backend)
        val open = OpenStore(store, StorePresentation.upgrade("filter_pack"))

        backend.push(CustomerSnapshot(activeEntitlements = setOf(Entitlements.PRO, Entitlements.PLUS_FEATURES)))
        open.stateChanged()
        assertEquals(1, open.dismissals)
    }

    @Test fun aStoreOpenedByAnOwnerDoesNotCloseByItself() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend(customer(ProductIds.PRO, listOf(Entitlements.PRO)))
        backend.purchaseHandler = { plusMember.copy(allPurchasedProductIds = setOf(ProductIds.PRO, ProductIds.PLUS_YEARLY)) }
        val store = store(backend)
        val open = OpenStore(store, StorePresentation.proPaywall())

        store.refresh()
        open.stateChanged()
        store.purchase(Activity(), ProductIds.PLUS_YEARLY)
        open.stateChanged()
        assertEquals(0, open.dismissals)
    }

    @Test fun thePlainStoreNeverClosesByItself() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { plusMember }
        val store = store(backend)
        val open = OpenStore(store, StorePresentation())

        store.purchase(Activity(), ProductIds.PLUS_YEARLY)
        open.stateChanged()
        assertEquals(0, open.dismissals)
    }

    // The unlock screen of a posted sound

    @Test fun aLockedSoundOpensTheProPaywallWithItsOwnTexts() {
        val premium = SOUNDFONT_INSTRUMENTS.first { it.isPremium }
        val setup = SoundSetup(
            instrument = premium.id, waveform = "sawtooth", key = MusicKey.C, scale = ScaleSelection.PENTATONIC,
            progression = "free", mode = SoundSetupMode.SCALE_CHORD_MELODY, bpm = 120.0, useSoundFont = true,
            autoStrum = false, padVolume = 0.6, gridOctave = 3, gridRange = 2,
        )
        val offer = LockedSoundOffer(setup)
        val presentation = StorePresentation.lockedSound(offer)

        assertEquals(StorePresentation.proPaywall(offer.title, offer.detail), presentation)
        assertEquals("Unlock ${premium.name}", presentation.headline)
        assertEquals("${setup.presetDetails}. This sound uses Pro: unlock every instrument, scale, and chord progression.", presentation.detail)
        assertEquals(StoreOffer.PRO, presentation.highlight)
        // It closes itself once Pro is unlocked; the navigator then starts the sound.
        assertEquals("com.handstrudel.pro", presentation.unlocks)
    }

    @Test fun theUnlockScreenOfASoundClosesOnceTheSoundCanBePlayed() = runTest(UnconfinedTestDispatcher()) {
        val premium = SOUNDFONT_INSTRUMENTS.first { it.isPremium }
        val setup = SoundSetup(
            instrument = premium.id, waveform = "sawtooth", key = MusicKey.C, scale = ScaleSelection.PENTATONIC,
            progression = "free", mode = SoundSetupMode.SCALE_CHORD_MELODY, bpm = 120.0, useSoundFont = true,
            autoStrum = false, padVolume = 0.6, gridOctave = 3, gridRange = 2,
        )
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { customer(it, listOf(Entitlements.PRO)) }
        val store = store(backend)
        assertTrue(store.isLocked(setup))
        val open = OpenStore(store, StorePresentation.lockedSound(LockedSoundOffer(setup)))

        store.purchase(Activity(), ProductIds.PRO)
        open.stateChanged()
        assertEquals(1, open.dismissals)
        // What `LockedSoundFlow.onDismissed` then checks before it starts the sound.
        assertFalse(store.isLocked(setup))
    }
}
