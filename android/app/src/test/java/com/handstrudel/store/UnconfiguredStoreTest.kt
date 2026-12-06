package com.handstrudel.store

import android.app.Activity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * No RevenueCat key (debug and CI builds): nothing paid unlocks and nothing crashes. A purchase
 * fails the way an iOS test build fails ("Purchases are unavailable in this test build."), a
 * restore fails, no product loads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UnconfiguredStoreTest {

    private val paidPacks = listOf(
        "pro", ProductIds.PRO, "kit_808", "kit_electronic", "studio", "party",
        "filter_pack", "visual_pack", "theme_pack", "scale_pack", "unknown",
    )
    private val unavailable = "Purchases are unavailable in this test build."

    private fun assertLocked(store: StoreGate) {
        assertFalse(store.isConfigured)
        assertTrue(store.isUnlocked(null))
        paidPacks.forEach { assertFalse(it, store.isUnlocked(it)) }
        assertFalse(store.hasProAccess)
        assertFalse(store.hasPlusFeatures)
        assertFalse(store.hasSubscription)
        assertFalse(store.ownsPro)
        assertTrue(store.isThemeUnlocked("classic", isPremium = false, packId = null))
        assertFalse(store.isThemeUnlocked("neon", isPremium = true, packId = "theme_pack"))
    }

    @Test fun managerWithoutBackend_locksEverythingPaid() = runTest(UnconfinedTestDispatcher()) {
        val store = StoreManager(backend = null, scope = backgroundScope, debug = null)
        assertLocked(store)

        assertEquals(PurchaseResult.Failed(unavailable), store.purchase(Activity(), ProductIds.PRO))
        assertEquals(unavailable, store.state.value.lastError)
        assertEquals(RestoreOutcome.FAILED, store.restore())
        // Reloading the store (on appear) clears the old error, like a configured store.
        store.refresh()
        store.logIn("ABC")
        store.logOut()
        store.bind(MutableStateFlow(UUID.randomUUID()))
        assertLocked(store)
        // Nothing to load without a key, so its "locked" is final from the start.
        assertEquals(StoreState(entitlementsLoaded = true), store.state.value)
    }

    @Test fun noKey_whatIsOwnedCountsAsLoadedFromTheStart() = runTest(UnconfinedTestDispatcher()) {
        val debug = StoreDebugOverrides()
        val store = StoreManager(backend = null, scope = backgroundScope, debug = debug)
        assertTrue(store.state.value.entitlementsLoaded)
        debug.forceLocked.value = true
        assertTrue(store.state.value.entitlementsLoaded)
        store.setStreakThemeLoan(null)
        assertTrue(store.state.value.entitlementsLoaded)
    }

    @Test fun unconfiguredFake_matchesManager() = runTest {
        val store = UnconfiguredStoreGate()
        assertLocked(store)
        assertEquals(PurchaseResult.Failed(unavailable), store.purchase(Activity(), ProductIds.PRO))
        assertEquals(RestoreOutcome.FAILED, store.restore())
        store.refresh()
        assertEquals(StoreState(entitlementsLoaded = true), store.state.value)
    }

    @Test fun noKey_nothingCanBeBoughtAndNothingLoads() = runTest(UnconfinedTestDispatcher()) {
        val store = StoreManager(backend = null, scope = backgroundScope, debug = null)
        listOf(ProductIds.PRO, ProductIds.PLUS_MONTHLY, ProductIds.PLUS_YEARLY, ProductIds.KIT_808).forEach { id ->
            assertEquals(id, PurchaseResult.Failed(unavailable), store.purchase(Activity(), id))
            assertEquals(unavailable, store.state.value.lastError)
            // Nothing is left "purchasing", and nothing loaded (the store shows "—" for prices).
            assertNull(store.state.value.purchasingProductId)
            assertTrue(store.state.value.products.isEmpty())
        }
        store.refresh()
        assertTrue(store.state.value.products.isEmpty())
        assertFalse(store.state.value.isLoading)
        assertLocked(store)
    }

    @Test fun noKey_aThemeLoanStillWorks() = runTest(UnconfinedTestDispatcher()) {
        // The loan comes from our own server, not from RevenueCat.
        val store = StoreManager(backend = null, scope = backgroundScope, debug = null, elapsedRealtimeMs = { testScheduler.currentTime })
        store.setStreakThemeLoan(StreakThemeLoan("neon", expiresAtElapsedMs = 5_000))
        assertTrue(store.isThemeUnlocked("neon", isPremium = true, packId = "theme_pack"))
        assertFalse(store.isUnlocked("theme_pack"))
        store.setStreakThemeLoan(null)
        assertLocked(store)
    }

    @Test fun debugGrant_unlocksWithoutKey() = runTest(UnconfinedTestDispatcher()) {
        val debug = StoreDebugOverrides()
        val store = StoreManager(backend = null, scope = backgroundScope, debug = debug)
        assertFalse(store.hasProAccess)

        debug.grantedEntitlements.value = setOf(Entitlements.PRO)
        assertTrue(store.hasProAccess)
        assertTrue(store.isUnlocked("pro"))
        assertTrue(store.isUnlocked("scale_pack"))
        assertTrue(store.isUnlocked("kit_808"))
        assertFalse(store.isUnlocked("filter_pack"))
        assertEquals(setOf(Entitlements.PRO), store.state.value.activeEntitlements)
        assertTrue(ProductIds.PRO in store.state.value.purchasedIds)
        // Pro access, but the product was not bought until the override says so.
        assertFalse(store.ownsPro)
        debug.grantedPurchases.value = setOf(ProductIds.PRO)
        assertTrue(store.ownsPro)
        // Still no way to buy.
        assertFalse(store.isConfigured)

        debug.grantedEntitlements.value = setOf(Entitlements.PRO, Entitlements.PLUS_FEATURES)
        debug.grantedSubscriptions.value = setOf(ProductIds.PLUS_MONTHLY)
        assertTrue(store.hasPlusFeatures)
        assertTrue(store.hasSubscription)
        assertTrue(store.isUnlocked("theme_pack"))
        assertEquals(setOf(ProductIds.PLUS_MONTHLY), store.state.value.activeSubscriptions)

        debug.reset()
        assertLocked(store)
        assertTrue(store.state.value.activeEntitlements.isEmpty())
    }

    @Test fun debugSubscriptionAlone_isAMember() = runTest(UnconfinedTestDispatcher()) {
        val debug = StoreDebugOverrides()
        val store = StoreManager(backend = null, scope = backgroundScope, debug = debug)
        debug.grantedSubscriptions.value = setOf(ProductIds.PLUS_YEARLY)
        assertTrue(store.hasSubscription)
        assertTrue(store.hasPlusFeatures)
        assertTrue(store.hasProAccess)
        assertFalse(store.ownsPro)
    }

    @Test fun debugForceLocked_overridesRealEntitlements() = runTest(UnconfinedTestDispatcher()) {
        val debug = StoreDebugOverrides()
        val backend = FakePurchasesBackend(FakePurchasesBackend.customer(ProductIds.PRO, listOf(Entitlements.PRO)))
        val store = StoreManager(backend, scope = backgroundScope, debug = debug)
        assertTrue(store.hasProAccess)
        assertTrue(store.ownsPro)

        debug.forceLocked.value = true
        assertFalse(store.hasProAccess)
        assertFalse(store.ownsPro)
        assertFalse(store.isUnlocked("pro"))
        assertTrue(store.isUnlocked(null))

        debug.forceLocked.value = false
        assertTrue(store.hasProAccess)
    }
}
