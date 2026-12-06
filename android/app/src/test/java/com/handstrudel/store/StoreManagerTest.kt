package com.handstrudel.store

import android.app.Activity
import com.handstrudel.store.FakePurchasesBackend.Companion.customer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

/**
 * Configured-store behaviour: the 1.0.2 access rules (iOS `StoreManager.isUnlocked`,
 * `hasProAccess`, `hasPlusFeatures`, `hasSubscription`, `ownsPro`, `isUnlocked(theme:)`), the
 * initial fetch, the listener, purchase, refresh and account binding.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StoreManagerTest {

    private val music = listOf(
        "pro", ProductIds.PRO, "scale_pack", "studio", "party", "kit_808", "kit_electronic",
        ProductIds.STUDIO_PACK, ProductIds.PARTY_PACK, ProductIds.KIT_808, ProductIds.KIT_ELECTRONIC, "unknown_thing",
    )
    private val looks = listOf("filter_pack", "visual_pack", "theme_pack")

    private fun TestScope.store(backend: FakePurchasesBackend) =
        StoreManager(backend, scope = backgroundScope, debug = null)

    private fun TestScope.store(info: CustomerSnapshot) = store(FakePurchasesBackend(info))

    // The truth table

    @Test fun nothingOwned_everythingPaidIsLocked() = runTest(UnconfinedTestDispatcher()) {
        val store = store(CustomerSnapshot())
        assertTrue(store.isConfigured)
        assertTrue(store.isUnlocked(null))
        (music + looks).forEach { assertFalse(it, store.isUnlocked(it)) }
        assertFalse(store.hasProAccess)
        assertFalse(store.hasPlusFeatures)
        assertFalse(store.hasSubscription)
        assertFalse(store.ownsPro)
        assertFalse(store.isOfferUnlocked(StoreOffer.PRO))
        assertFalse(store.isOfferUnlocked(StoreOffer.PLUS))
    }

    @Test fun pro_unlocksAllTheMusicAndNoneOfTheLooks() = runTest(UnconfinedTestDispatcher()) {
        val store = store(customer(ProductIds.PRO, listOf(Entitlements.PRO)))
        music.forEach { assertTrue(it, store.isUnlocked(it)) }
        looks.forEach { assertFalse(it, store.isUnlocked(it)) }
        assertTrue(store.hasProAccess)
        assertFalse(store.hasPlusFeatures)
        assertFalse(store.hasSubscription)
        assertTrue(store.ownsPro)
        assertTrue(store.isOfferUnlocked(StoreOffer.PRO))
        assertFalse(store.isOfferUnlocked(StoreOffer.PLUS))
    }

    @Test fun plusFeaturesAlone_includesEverythingInPro() = runTest(UnconfinedTestDispatcher()) {
        // The dashboard might map the subscription to `plus_features` only: Plus still includes Pro.
        val store = store(CustomerSnapshot(activeEntitlements = setOf(Entitlements.PLUS_FEATURES)))
        (music + looks).forEach { assertTrue(it, store.isUnlocked(it)) }
        assertTrue(store.hasProAccess)
        assertTrue(store.hasPlusFeatures)
        assertFalse(store.hasSubscription)
        assertFalse(store.ownsPro)
    }

    @Test fun anActivePlusSubscription_unlocksEverythingWithoutAnyEntitlement() = runTest(UnconfinedTestDispatcher()) {
        val ids = listOf(
            ProductIds.PLUS_SUBSCRIPTION, ProductIds.PLUS_MONTHLY, ProductIds.PLUS_YEARLY,
            ProductIds.IOS_PLUS_MONTHLY, ProductIds.IOS_PLUS_YEARLY,
        )
        for (id in ids) {
            val store = store(CustomerSnapshot(activeSubscriptions = setOf(id), allPurchasedProductIds = setOf(id)))
            assertTrue(id, store.hasSubscription)
            assertTrue(id, store.hasPlusFeatures)
            assertTrue(id, store.hasProAccess)
            (music + looks).forEach { assertTrue("$id $it", store.isUnlocked(it)) }
            // A member who never bought Pro does not own it.
            assertFalse(id, store.ownsPro)
        }
    }

    @Test fun anotherAppsSubscriptionIsNotHandStrudelPlus() = runTest(UnconfinedTestDispatcher()) {
        val store = store(CustomerSnapshot(activeSubscriptions = setOf("com.handstrudel.plus.weekly", "com.other.sub")))
        assertFalse(store.hasSubscription)
        assertFalse(store.hasPlusFeatures)
        assertFalse(store.hasProAccess)
    }

    @Test fun aKitBoughtBefore_keepsThatKitAndOnlyThatKit() = runTest(UnconfinedTestDispatcher()) {
        val store = store(customer(ProductIds.KIT_808, listOf(Entitlements.KIT_808)))
        assertTrue(store.isUnlocked("kit_808"))
        assertTrue(store.isUnlocked(ProductIds.KIT_808))
        (music - setOf("kit_808", ProductIds.KIT_808)).forEach { assertFalse(it, store.isUnlocked(it)) }
        looks.forEach { assertFalse(it, store.isUnlocked(it)) }
        assertFalse(store.hasProAccess)
        assertFalse(store.hasPlusFeatures)
        assertFalse(store.ownsPro)
    }

    @Test fun everyOldPackKeepsItsOwnEntitlement() = runTest(UnconfinedTestDispatcher()) {
        val packs = mapOf(
            Entitlements.STUDIO to listOf("studio", ProductIds.STUDIO_PACK),
            Entitlements.PARTY to listOf("party", ProductIds.PARTY_PACK),
            Entitlements.KIT_ELECTRONIC to listOf("kit_electronic", ProductIds.KIT_ELECTRONIC),
        )
        for ((entitlement, ids) in packs) {
            val store = store(CustomerSnapshot(activeEntitlements = setOf(entitlement)))
            ids.forEach { assertTrue(it, store.isUnlocked(it)) }
            assertFalse(entitlement, store.isUnlocked("pro"))
            assertFalse(entitlement, store.isUnlocked("kit_808"))
        }
    }

    @Test fun anInviteReward_unlocksEverythingWithoutAPurchase() = runTest(UnconfinedTestDispatcher()) {
        // Promotional entitlements granted server-side: nothing bought, nothing subscribed.
        val store = store(CustomerSnapshot(activeEntitlements = setOf(Entitlements.PRO, Entitlements.PLUS_FEATURES)))
        (music + looks).forEach { assertTrue(it, store.isUnlocked(it)) }
        assertTrue(store.hasProAccess)
        assertTrue(store.hasPlusFeatures)
        assertFalse(store.hasSubscription)
        assertFalse(store.ownsPro)
        // Nothing to restore by product id, but the access is real.
        assertTrue(store.state.value.purchasedIds.contains(ProductIds.PRO))
    }

    @Test fun ownsPro_onlyWhenTheProProductItselfWasBought() = runTest(UnconfinedTestDispatcher()) {
        // Pro through the subscription's `pro` entitlement: access, not ownership.
        val member = store(customer(ProductIds.PLUS_YEARLY, listOf(Entitlements.PRO, Entitlements.PLUS_FEATURES), subscription = true))
        assertTrue(member.hasProAccess)
        assertFalse(member.ownsPro)

        // A member who also bought Pro owns it.
        val both = store(
            CustomerSnapshot(
                activeEntitlements = setOf(Entitlements.PRO, Entitlements.PLUS_FEATURES),
                activeSubscriptions = setOf(ProductIds.PLUS_MONTHLY),
                allPurchasedProductIds = setOf(ProductIds.PLUS_MONTHLY, ProductIds.PRO),
            ),
        )
        assertTrue(both.ownsPro)
        assertTrue(both.hasSubscription)
    }

    // Theme loan (the 7-day streak reward)

    @Test fun aThemeLoan_unlocksOnePremiumThemeUntilItEnds() = runTest(UnconfinedTestDispatcher()) {
        val store = StoreManager(
            FakePurchasesBackend(), scope = backgroundScope, debug = null,
            elapsedRealtimeMs = { testScheduler.currentTime },
        )
        assertTrue(store.isThemeUnlocked("classic", isPremium = false, packId = null))
        assertFalse(store.isThemeUnlocked("neon", isPremium = true, packId = "theme_pack"))

        val loan = StreakThemeLoan("neon", expiresAtElapsedMs = 10_000)
        store.setStreakThemeLoan(loan)
        assertEquals(loan, store.state.value.streakThemeLoan)
        assertTrue(store.isThemeUnlocked("neon", isPremium = true, packId = "theme_pack"))
        // Only the lent theme, and it does not unlock the pack.
        assertFalse(store.isThemeUnlocked("aurora", isPremium = true, packId = "theme_pack"))
        assertFalse(store.isUnlocked("theme_pack"))
        assertFalse(store.hasPlusFeatures)

        advanceTimeBy(9_999)
        assertTrue(store.isThemeUnlocked("neon", isPremium = true, packId = "theme_pack"))

        advanceTimeBy(2)
        assertFalse(store.isThemeUnlocked("neon", isPremium = true, packId = "theme_pack"))
        // The state changes when the loan runs out, so screens re-lock the theme by themselves.
        assertNull(store.state.value.streakThemeLoan)
    }

    @Test fun aThemeLoan_canBeTakenBackOrReplaced() = runTest(UnconfinedTestDispatcher()) {
        val store = StoreManager(
            FakePurchasesBackend(), scope = backgroundScope, debug = null,
            elapsedRealtimeMs = { testScheduler.currentTime },
        )
        store.setStreakThemeLoan(StreakThemeLoan("neon", expiresAtElapsedMs = 10_000))
        store.setStreakThemeLoan(null)
        assertFalse(store.isThemeUnlocked("neon", isPremium = true, packId = "theme_pack"))
        assertNull(store.state.value.streakThemeLoan)

        store.setStreakThemeLoan(StreakThemeLoan("neon", expiresAtElapsedMs = 1_000))
        val longer = StreakThemeLoan("aurora", expiresAtElapsedMs = 50_000)
        store.setStreakThemeLoan(longer)
        // The first loan's end must not take the second one away.
        advanceTimeBy(2_000)
        assertEquals(longer, store.state.value.streakThemeLoan)
        assertTrue(store.isThemeUnlocked("aurora", isPremium = true, packId = "theme_pack"))
        assertFalse(store.isThemeUnlocked("neon", isPremium = true, packId = "theme_pack"))
    }

    @Test fun aLoanAlreadyOver_unlocksNothing() = runTest(UnconfinedTestDispatcher()) {
        val store = StoreManager(
            FakePurchasesBackend(), scope = backgroundScope, debug = null,
            elapsedRealtimeMs = { 60_000 },
        )
        store.setStreakThemeLoan(StreakThemeLoan("neon", expiresAtElapsedMs = 10_000))
        assertFalse(store.isThemeUnlocked("neon", isPremium = true, packId = "theme_pack"))
        assertNull(store.state.value.streakThemeLoan)
    }

    @Test fun plusMembers_haveEveryPremiumThemeWithoutALoan() = runTest(UnconfinedTestDispatcher()) {
        val store = store(CustomerSnapshot(activeSubscriptions = setOf(ProductIds.PLUS_YEARLY)))
        assertTrue(store.isThemeUnlocked("neon", isPremium = true, packId = "theme_pack"))
        // A premium theme without a pack is not free content (iOS `isUnlocked(theme:)`).
        assertFalse(store.isThemeUnlocked("odd", isPremium = true, packId = null))
    }

    // Initial fetch and listener

    @Test fun initialFetch_appliesCustomerInfo() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend(customer(ProductIds.PRO, listOf(Entitlements.PRO)))
        val store = store(backend)
        assertTrue(store.hasProAccess)
        assertTrue(store.isUnlocked("pro"))
        // The launch fetch may use RevenueCat's cache.
        assertEquals(listOf(false), backend.customerInfoFetches)
        assertTrue(backend.productFetches.isEmpty())
    }

    @Test fun initialFetchFailure_staysLocked() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend().apply { customerInfoError = IOException("offline") }
        val store = store(backend)
        assertFalse(store.hasProAccess)
        assertFalse(store.isUnlocked("pro"))
    }

    // `entitlementsLoaded`: whether "locked" is the store's word or only a blank

    @Test fun entitlementsLoaded_onceTheCustomerInfoHasArrived() = runTest(UnconfinedTestDispatcher()) {
        // Nothing owned is an answer too.
        assertTrue(store(FakePurchasesBackend()).state.value.entitlementsLoaded)
        assertTrue(store(customer(ProductIds.PRO, listOf(Entitlements.PRO))).state.value.entitlementsLoaded)
    }

    @Test fun entitlementsLoaded_notWhileTheFirstFetchHasFailed() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend().apply { customerInfoError = IOException("offline") }
        val store = store(backend)
        assertFalse("Locked, but only because nobody could ask", store.state.value.entitlementsLoaded)
        // A theme loan is published in the same state and says nothing about purchases.
        store.setStreakThemeLoan(null)
        assertFalse(store.state.value.entitlementsLoaded)
        store.refresh()
        assertFalse(store.state.value.entitlementsLoaded)

        // Back online: the store screen reloads, or RevenueCat pushes the info by itself.
        backend.customerInfoError = null
        store.refresh()
        assertTrue(store.state.value.entitlementsLoaded)
    }

    @Test fun entitlementsLoaded_whenRevenueCatPushesTheInfo() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend().apply { customerInfoError = IOException("offline") }
        val store = store(backend)
        assertFalse(store.state.value.entitlementsLoaded)
        backend.push(customer(ProductIds.PLUS_YEARLY, listOf(Entitlements.PRO, Entitlements.PLUS_FEATURES), subscription = true))
        assertTrue(store.state.value.entitlementsLoaded)
        // It stays loaded when the subscription lapses: "locked" is now the store's word.
        backend.push(customer(ProductIds.PLUS_YEARLY, listOf(Entitlements.PRO, Entitlements.PLUS_FEATURES), expired = true, subscription = true))
        assertTrue(store.state.value.entitlementsLoaded)
        assertFalse(store.hasPlusFeatures)
    }

    @Test fun entitlementsLoaded_isNotSetByADebugGrant() = runTest(UnconfinedTestDispatcher()) {
        val debug = StoreDebugOverrides()
        val backend = FakePurchasesBackend().apply { customerInfoError = IOException("offline") }
        val store = StoreManager(backend, scope = backgroundScope, debug = debug)
        debug.grantedEntitlements.value = setOf(Entitlements.PRO)
        assertTrue(store.hasProAccess)
        assertFalse(store.state.value.entitlementsLoaded)
    }

    @Test fun listenerUpdates_unlockAndRelock() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val store = store(backend)
        assertFalse(store.hasPlusFeatures)

        backend.push(customer(ProductIds.PLUS_YEARLY, listOf(Entitlements.PRO, Entitlements.PLUS_FEATURES), subscription = true))
        assertTrue(store.hasPlusFeatures)
        assertTrue(store.hasSubscription)
        assertEquals(setOf(Entitlements.PRO, Entitlements.PLUS_FEATURES), store.state.value.activeEntitlements)
        assertEquals(setOf(ProductIds.PLUS_YEARLY), store.state.value.activeSubscriptions)

        // Subscription lapses.
        backend.push(customer(ProductIds.PLUS_YEARLY, listOf(Entitlements.PRO, Entitlements.PLUS_FEATURES), expired = true, subscription = true))
        assertFalse(store.hasPlusFeatures)
        assertFalse(store.hasProAccess)
        assertFalse(store.hasSubscription)
    }

    // Purchase

    @Test fun purchaseSuccess_appliesNewInfo() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { customer(it, listOf(Entitlements.PRO)) }
        val store = store(backend)

        assertEquals(PurchaseResult.Success, store.purchase(Activity(), ProductIds.PRO))
        assertEquals(listOf(ProductIds.PRO), backend.purchases)
        assertTrue(store.isUnlocked("pro"))
        assertTrue(store.ownsPro)
        assertNull(store.state.value.purchasingProductId)
    }

    @Test fun aProOwnerCanSubscribe() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend(customer(ProductIds.PRO, listOf(Entitlements.PRO)))
        backend.purchaseHandler = {
            CustomerSnapshot(
                activeEntitlements = setOf(Entitlements.PRO, Entitlements.PLUS_FEATURES),
                activeSubscriptions = setOf(it),
                allPurchasedProductIds = setOf(ProductIds.PRO, it),
            )
        }
        val store = store(backend)
        assertFalse(store.isUnlocked("filter_pack"))

        assertEquals(PurchaseResult.Success, store.purchase(Activity(), ProductIds.PLUS_YEARLY))
        assertEquals(listOf(ProductIds.PLUS_YEARLY), backend.purchases)
        assertTrue(store.hasSubscription)
        assertTrue(store.isUnlocked("filter_pack"))
        // Still an owner: cancelling the subscription later leaves the music unlocked.
        assertTrue(store.ownsPro)
    }

    @Test fun purchaseCancelledAndPending() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val store = store(backend)

        backend.purchaseHandler = { throw StoreCancelledException() }
        assertEquals(PurchaseResult.Cancelled, store.purchase(Activity(), ProductIds.PRO))
        assertNull(store.state.value.lastError)

        backend.purchaseHandler = { throw StorePendingException() }
        assertEquals(PurchaseResult.Pending, store.purchase(Activity(), ProductIds.PRO))
        assertFalse(store.hasProAccess)
        assertNull(store.state.value.purchasingProductId)
    }

    @Test fun purchaseFailure_reportsMessage() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { throw IllegalStateException("Payment declined") }
        val store = store(backend)

        val result = store.purchase(Activity(), ProductIds.PRO)
        assertEquals(PurchaseResult.Failed("Payment declined"), result)
        assertEquals("Payment declined", store.state.value.lastError)
        assertNull(store.state.value.purchasingProductId)
    }

    @Test fun aProductTheStoreDoesNotSell_isUnavailable() = runTest(UnconfinedTestDispatcher()) {
        // The kits are not on sale any more: nothing is fetched for them, so nothing can be bought.
        val backend = FakePurchasesBackend()
        val store = store(backend)

        val result = store.purchase(Activity(), ProductIds.KIT_808)
        assertEquals(PurchaseResult.Failed("Product unavailable: com.handstrudel.kit.808"), result)
        assertEquals("Product unavailable: com.handstrudel.kit.808", store.state.value.lastError)
        assertTrue(backend.purchases.isEmpty())
        assertNull(store.state.value.purchasingProductId)
    }

    @Test fun purchaseBeforeProductsLoaded_fetchesTheProductOnDemand() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { customer(it, listOf(Entitlements.PRO)) }
        val store = store(backend)
        assertTrue(store.state.value.products.isEmpty())

        assertEquals(PurchaseResult.Success, store.purchase(Activity(), ProductIds.PRO))
        assertEquals(listOf(listOf(ProductIds.PRO)), backend.productFetches)
        assertEquals(listOf(ProductIds.PRO), backend.purchases)
        // Kept for later lookups (iOS appends it to `products`).
        assertEquals(listOf(ProductIds.PRO), store.state.value.products.map { it.id })
        assertTrue(store.hasProAccess)

        // A second purchase of a loaded product does not fetch again.
        store.purchase(Activity(), ProductIds.PRO)
        assertEquals(1, backend.productFetches.size)
    }

    @Test fun aPlanIsFetchedOnDemandThroughItsSubscription() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val store = store(backend)

        assertEquals(PurchaseResult.Success, store.purchase(Activity(), ProductIds.PLUS_YEARLY))
        assertEquals(listOf(listOf(ProductIds.PLUS_SUBSCRIPTION)), backend.productFetches)
        assertEquals(listOf(ProductIds.PLUS_YEARLY), backend.purchases)
        assertEquals(setOf(ProductIds.PLUS_MONTHLY, ProductIds.PLUS_YEARLY), store.state.value.products.map { it.id }.toSet())
    }

    @Test fun onDemandFetchFailure_isProductUnavailable() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend().apply { productsError = IOException("offline") }
        val store = store(backend)
        assertEquals(PurchaseResult.Failed("Product unavailable: com.handstrudel.pro"), store.purchase(Activity(), ProductIds.PRO))
        assertTrue(backend.purchases.isEmpty())
    }

    @Test fun aPurchaseIsFollowedToItsEndWhenTheScreenThatAskedGoesAway() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val started = CompletableDeferred<Unit>()
        val playSheet = CompletableDeferred<CustomerSnapshot>()
        backend.purchaseHandler = {
            started.complete(Unit)
            playSheet.await()
        }
        val store = store(backend)

        val screen = launch { store.purchase(Activity(), ProductIds.PRO) }
        started.await()
        assertEquals(ProductIds.PRO, store.state.value.purchasingProductId)

        // The store screen leaves the composition while Google Play's sheet is up.
        screen.cancel()
        assertEquals(ProductIds.PRO, store.state.value.purchasingProductId)

        playSheet.complete(customer(ProductIds.PRO, listOf(Entitlements.PRO)))
        screen.join()
        assertTrue(store.hasProAccess)
        assertNull(store.state.value.purchasingProductId)
    }

    @Test fun aFailureStaysInTheStateWhenTheScreenThatAskedIsGone() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val started = CompletableDeferred<Unit>()
        val playSheet = CompletableDeferred<CustomerSnapshot>()
        backend.purchaseHandler = {
            started.complete(Unit)
            playSheet.await()
        }
        val store = store(backend)

        val screen = launch { store.purchase(Activity(), ProductIds.PRO) }
        started.await()
        screen.cancel()

        playSheet.completeExceptionally(IllegalStateException("Payment declined"))
        screen.join()
        // The screen that asked is gone and can show nothing; the next one reads it here.
        assertEquals("Payment declined", store.state.value.lastError)
        assertNull(store.state.value.purchasingProductId)
        assertFalse(store.hasProAccess)
    }

    @Test fun aPendingPurchaseIsInTheState() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { throw StorePendingException() }
        val store = store(backend)
        assertFalse(store.state.value.isPurchasePending)

        assertEquals(PurchaseResult.Pending, store.purchase(Activity(), ProductIds.PRO))
        assertTrue(store.state.value.isPurchasePending)
        assertNull(store.state.value.lastError)
        assertNull(store.state.value.purchasingProductId)
    }

    @Test fun aPendingPurchaseStaysInTheStateWhenTheScreenThatAskedIsGone() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val started = CompletableDeferred<Unit>()
        val playSheet = CompletableDeferred<CustomerSnapshot>()
        backend.purchaseHandler = {
            started.complete(Unit)
            playSheet.await()
        }
        val store = store(backend)

        val screen = launch { store.purchase(Activity(), ProductIds.PLUS_YEARLY) }
        started.await()
        screen.cancel()
        assertFalse(store.state.value.isPurchasePending)

        playSheet.completeExceptionally(StorePendingException())
        screen.join()
        assertTrue(store.state.value.isPurchasePending)
        assertNull(store.state.value.purchasingProductId)
    }

    @Test fun theNextPurchaseClearsHowTheLastOneEnded() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val store = store(backend)

        backend.purchaseHandler = { throw StorePendingException() }
        store.purchase(Activity(), ProductIds.PRO)
        assertTrue(store.state.value.isPurchasePending)

        // The next one is still in Google Play's sheet: nothing is pending or failed any more.
        val started = CompletableDeferred<Unit>()
        val playSheet = CompletableDeferred<CustomerSnapshot>()
        backend.purchaseHandler = {
            started.complete(Unit)
            playSheet.await()
        }
        val running = async { store.purchase(Activity(), ProductIds.PRO) }
        started.await()
        assertFalse(store.state.value.isPurchasePending)
        assertEquals(ProductIds.PRO, store.state.value.purchasingProductId)

        playSheet.completeExceptionally(IllegalStateException("Payment declined"))
        assertEquals(PurchaseResult.Failed("Payment declined"), running.await())
        assertEquals("Payment declined", store.state.value.lastError)
        assertFalse(store.state.value.isPurchasePending)

        // And a purchase that goes through leaves neither.
        backend.purchaseHandler = { customer(it, listOf(Entitlements.PRO)) }
        assertEquals(PurchaseResult.Success, store.purchase(Activity(), ProductIds.PRO))
        assertNull(store.state.value.lastError)
        assertFalse(store.state.value.isPurchasePending)
    }

    @Test fun aCancelledPurchaseLeavesNothingInTheState() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { throw StoreCancelledException() }
        val store = store(backend)

        assertEquals(PurchaseResult.Cancelled, store.purchase(Activity(), ProductIds.PRO))
        assertNull(store.state.value.lastError)
        assertFalse(store.state.value.isPurchasePending)
        assertNull(store.state.value.purchasingProductId)
    }

    // Refresh

    @Test fun refresh_loadsWhatIsOnSale() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val store = store(backend)

        store.refresh()
        val s = store.state.value
        assertEquals(listOf(listOf(ProductIds.PRO, ProductIds.PLUS_SUBSCRIPTION)), backend.productFetches)
        assertEquals(setOf(ProductIds.PRO, ProductIds.PLUS_MONTHLY, ProductIds.PLUS_YEARLY), s.products.map { it.id }.toSet())
        assertFalse(s.isLoading)
    }

    @Test fun refresh_asksTheServerNotTheCache() = runTest(UnconfinedTestDispatcher()) {
        // An invite reward is granted server-side; RevenueCat's cache would not know for minutes.
        val backend = FakePurchasesBackend()
        val store = store(backend)
        assertEquals(listOf(false), backend.customerInfoFetches)
        assertFalse(store.hasPlusFeatures)

        backend.info = CustomerSnapshot(activeEntitlements = setOf(Entitlements.PRO, Entitlements.PLUS_FEATURES))
        store.refresh()
        assertEquals(listOf(false, true), backend.customerInfoFetches)
        assertTrue(store.hasPlusFeatures)
        assertTrue(store.isUnlocked("theme_pack"))
    }

    @Test fun refreshOffline_keepsWhatWasKnown() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend(customer(ProductIds.PRO, listOf(Entitlements.PRO)))
        val store = store(backend)
        assertTrue(store.hasProAccess)

        backend.customerInfoError = IOException("offline")
        backend.productsError = IOException("offline")
        store.refresh()
        assertTrue(store.hasProAccess)
        assertTrue(store.state.value.products.isEmpty())
        assertFalse(store.state.value.isLoading)
    }

    @Test fun refresh_clearsStalePurchaseError() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { throw IllegalStateException("Payment declined") }
        val store = store(backend)
        store.purchase(Activity(), ProductIds.PRO)
        assertEquals("Payment declined", store.state.value.lastError)

        store.refresh()
        assertNull(store.state.value.lastError)
    }

    @Test fun refresh_clearsAStalePendingNotice() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { throw StorePendingException() }
        val store = store(backend)
        store.purchase(Activity(), ProductIds.PRO)
        assertTrue(store.state.value.isPurchasePending)

        store.refresh()
        assertFalse(store.state.value.isPurchasePending)
    }

    @Test fun refresh_showsThePricesWithoutWaitingForTheCustomerInfo() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val server = CompletableDeferred<Unit>()
        // RevenueCat's server takes its time; Google Play has the products at once.
        val slow = object : PurchasesBackend by backend {
            override suspend fun customerInfo(fresh: Boolean): CustomerSnapshot {
                if (fresh) server.await()
                return backend.customerInfo(fresh)
            }
        }
        val store = StoreManager(slow, scope = backgroundScope, debug = null)

        val running = async { store.refresh() }
        // The buy buttons have their products while the customer info is still on its way.
        assertEquals(
            listOf(ProductIds.PRO, ProductIds.PLUS_MONTHLY, ProductIds.PLUS_YEARLY),
            store.state.value.products.map { it.id },
        )
        assertEquals(listOf(listOf(ProductIds.PRO, ProductIds.PLUS_SUBSCRIPTION)), backend.productFetches)
        assertTrue(store.state.value.isLoading)
        assertFalse(running.isCompleted)
        assertFalse(store.hasPlusFeatures)

        // An invite reward was granted meanwhile: it is there when refresh() returns.
        backend.info = CustomerSnapshot(activeEntitlements = setOf(Entitlements.PRO, Entitlements.PLUS_FEATURES))
        server.complete(Unit)
        running.await()
        assertTrue(store.hasPlusFeatures)
        assertEquals(listOf(false, true), backend.customerInfoFetches)
        assertFalse(store.state.value.isLoading)
    }

    @Test fun refresh_appliesTheCustomerInfoWithoutWaitingForThePrices() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val play = CompletableDeferred<Unit>()
        val slow = object : PurchasesBackend by backend {
            override suspend fun products(ids: List<String>): List<StoreProduct> {
                play.await()
                return backend.products(ids)
            }
        }
        val store = StoreManager(slow, scope = backgroundScope, debug = null)
        backend.info = customer(ProductIds.PRO, listOf(Entitlements.PRO))

        val running = async { store.refresh() }
        assertTrue(store.hasProAccess)
        assertTrue(store.ownsPro)
        assertTrue(store.state.value.products.isEmpty())
        assertTrue(store.state.value.isLoading)

        play.complete(Unit)
        running.await()
        assertEquals(3, store.state.value.products.size)
        assertFalse(store.state.value.isLoading)
    }

    @Test fun refresh_withTheServerUnreachable_stillLoadsThePrices() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend(customer(ProductIds.PRO, listOf(Entitlements.PRO)))
        val store = store(backend)

        backend.customerInfoError = IOException("offline")
        store.refresh()
        assertEquals(3, store.state.value.products.size)
        assertTrue(store.hasProAccess)
        assertFalse(store.state.value.isLoading)
    }

    @Test fun refresh_showsLoadingWhileItRuns() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val gate = CompletableDeferred<Unit>()
        // Google Play takes its time with the products.
        val slow = object : PurchasesBackend by backend {
            override suspend fun products(ids: List<String>): List<StoreProduct> {
                gate.await()
                return backend.products(ids)
            }
        }
        val store = StoreManager(slow, scope = backgroundScope, debug = null)
        assertFalse(store.state.value.isLoading)

        val running = async { store.refresh() }
        assertTrue(store.state.value.isLoading)
        assertTrue(store.state.value.products.isEmpty())

        gate.complete(Unit)
        running.await()
        assertFalse(store.state.value.isLoading)
        assertEquals(3, store.state.value.products.size)
    }

    // Account binding

    @Test fun appUserId_isUppercaseUuidLikeIos() {
        val id = UUID.fromString("6f1c2b9e-1d2a-4c3b-9e8f-7a6b5c4d3e2f")
        assertEquals("6F1C2B9E-1D2A-4C3B-9E8F-7A6B5C4D3E2F", StoreManager.appUserId(id))
    }

    @Test fun bind_logsInOnSignIn_andOutOnSignOut() = runTest(UnconfinedTestDispatcher()) {
        val a = UUID.fromString("6f1c2b9e-1d2a-4c3b-9e8f-7a6b5c4d3e2f")
        val b = UUID.fromString("0b7e1a52-3f4d-4e9a-8c1b-2d3e4f5a6b7c")
        val backend = FakePurchasesBackend(customer(ProductIds.PRO, listOf(Entitlements.PRO)))
        val store = store(backend)
        val user = MutableStateFlow<UUID?>(null)

        store.bind(user)
        // Launching signed out stays anonymous: no logIn/logOut.
        assertTrue(backend.logIns.isEmpty())
        assertEquals(0, backend.logOuts)

        user.value = a
        assertEquals(listOf("6F1C2B9E-1D2A-4C3B-9E8F-7A6B5C4D3E2F"), backend.logIns)
        assertTrue(store.hasProAccess) // the account's purchases arrive with logIn

        user.value = b // account switch: straight to the next logIn
        assertEquals(listOf("6F1C2B9E-1D2A-4C3B-9E8F-7A6B5C4D3E2F", "0B7E1A52-3F4D-4E9A-8C1B-2D3E4F5A6B7C"), backend.logIns)
        assertEquals(0, backend.logOuts)

        user.value = null
        assertEquals(1, backend.logOuts)
        assertFalse(store.hasProAccess) // logOut returns the anonymous user's (empty) info

        user.value = null
        assertEquals(1, backend.logOuts)
    }

    @Test fun bind_signedInAtLaunch_logsIn() = runTest(UnconfinedTestDispatcher()) {
        val a = UUID.randomUUID()
        val backend = FakePurchasesBackend()
        store(backend).bind(MutableStateFlow(a))
        assertEquals(listOf(a.toString().uppercase()), backend.logIns)
    }
}
