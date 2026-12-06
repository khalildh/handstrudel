package com.handstrudel.ui.store

import android.app.Activity
import com.handstrudel.store.CustomerSnapshot
import com.handstrudel.store.Entitlements
import com.handstrudel.store.FakePurchasesBackend
import com.handstrudel.store.FakePurchasesBackend.Companion.customer
import com.handstrudel.store.ProductIds
import com.handstrudel.store.PurchaseResult
import com.handstrudel.store.StoreManager
import com.handstrudel.store.StorePendingException
import com.handstrudel.store.StoreState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the store screen takes from the manager's state about a purchase: which button is busy
 * and how the purchase ended. A purchase outlives the screen that started it, so the screen that
 * is showing when it ends may be another one (the store was closed and reopened, or the activity
 * was recreated under Google Play's sheet).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StorePurchaseStateTest {

    // The busy button

    @Test fun theBusyProductIsTheManagersElseTheOneJustTapped() {
        assertNull(purchaseInFlight(published = null, tappedHere = null))
        // Tapped, and the manager has not said so yet.
        assertEquals(ProductIds.PRO, purchaseInFlight(published = null, tappedHere = ProductIds.PRO))
        // Started by a screen that is gone: this one never saw the tap.
        assertEquals(ProductIds.PLUS_YEARLY, purchaseInFlight(published = ProductIds.PLUS_YEARLY, tappedHere = null))
        assertEquals(ProductIds.PRO, purchaseInFlight(published = ProductIds.PRO, tappedHere = ProductIds.PRO))
    }

    // How purchases end, from a sequence of states

    private val idle = StoreState()
    private val buying = idle.copy(purchasingProductId = ProductIds.PRO)

    private suspend fun endings(vararg states: StoreState): List<PurchaseResult> = flowOf(*states).purchaseEndings().toList()

    @Test fun aFailureIsShownOnce() = runTest {
        val failed = idle.copy(lastError = "Payment declined")
        assertEquals(
            listOf(PurchaseResult.Failed("Payment declined")),
            endings(idle, buying, buying.copy(lastError = "Payment declined"), failed, failed.copy(isRestoring = true), failed),
        )
    }

    @Test fun aPendingPurchaseIsShownOnce() = runTest {
        val pending = idle.copy(isPurchasePending = true)
        assertEquals(
            listOf(PurchaseResult.Pending),
            endings(idle, buying, buying.copy(isPurchasePending = true), pending, pending.copy(isLoading = true), pending),
        )
    }

    @Test fun successAndCancelLeaveNothingToShow() = runTest {
        val owned = idle.copy(activeEntitlements = setOf(Entitlements.PRO), purchasedIds = setOf(ProductIds.PRO))
        assertTrue(endings(idle, buying, owned.copy(purchasingProductId = ProductIds.PRO), owned).isEmpty())
        assertTrue(endings(idle, buying, idle).isEmpty())
    }

    @Test fun whatEndedBeforeTheVisitIsNotNews() = runTest {
        val stale = idle.copy(lastError = "Payment declined", isPurchasePending = true)
        // The store opens on an old failure, then reloads (which clears it).
        assertTrue(endings(stale).isEmpty())
        assertTrue(endings(stale, stale.copy(isLoading = true), idle.copy(isLoading = true), idle).isEmpty())
    }

    @Test fun theSameFailureAgainIsShownAgain() = runTest {
        val failed = idle.copy(lastError = "Payment declined")
        assertEquals(
            listOf(PurchaseResult.Failed("Payment declined"), PurchaseResult.Failed("Payment declined")),
            endings(idle, buying, failed, buying, failed),
        )
        // Also when the visit started on that failure: starting the purchase cleared it.
        assertEquals(listOf(PurchaseResult.Failed("Payment declined")), endings(failed, buying, failed))
        // A different failure replaces it without a purchase start in between being seen.
        assertEquals(listOf(PurchaseResult.Failed("Network error")), endings(failed, failed.copy(lastError = "Network error")))
    }

    @Test fun nothingToWatch_nothingShown() = runTest {
        assertTrue(endings().isEmpty())
        assertTrue(endings(idle).isEmpty())
    }

    // With the manager: the screen that is there when the purchase ends

    private class Purchase(val backend: FakePurchasesBackend) {
        val started = CompletableDeferred<Unit>()
        val playSheet = CompletableDeferred<CustomerSnapshot>()

        init {
            backend.purchaseHandler = {
                started.complete(Unit)
                playSheet.await()
            }
        }
    }

    /** A store screen: it watches from the moment it is composed. */
    private fun TestScope.screen(store: StoreManager): MutableList<PurchaseResult> {
        val shown = mutableListOf<PurchaseResult>()
        backgroundScope.launch { store.state.purchaseEndings().collect { shown += it } }
        runCurrent()
        return shown
    }

    @Test fun theScreenThatReplacedTheOneThatAsked_isBusyAndShowsTheFailure() = runTest {
        val backend = FakePurchasesBackend()
        val purchase = Purchase(backend)
        val store = StoreManager(backend, scope = backgroundScope, debug = null)
        runCurrent()

        val firstShown = screen(store)
        val first = launch { store.purchase(Activity(), ProductIds.PRO) }
        runCurrent()
        assertTrue(purchase.started.isCompleted)

        // The activity is recreated under Google Play's sheet: the first screen is gone...
        first.cancel()
        runCurrent()
        // ...and the one that replaces it never saw the tap, but its buttons are busy.
        val secondShown = screen(store)
        assertEquals(ProductIds.PRO, purchaseInFlight(store.state.value.purchasingProductId, tappedHere = null))

        purchase.playSheet.completeExceptionally(IllegalStateException("Payment declined"))
        runCurrent()
        assertEquals(listOf<PurchaseResult>(PurchaseResult.Failed("Payment declined")), secondShown)
        assertNull(purchaseInFlight(store.state.value.purchasingProductId, tappedHere = null))
        // The first screen was still watching in this test; in the app its collector died with it.
        assertEquals(secondShown, firstShown)
    }

    @Test fun theScreenThatReplacedTheOneThatAsked_showsThePendingNotice() = runTest {
        val backend = FakePurchasesBackend()
        val purchase = Purchase(backend)
        val store = StoreManager(backend, scope = backgroundScope, debug = null)
        runCurrent()

        val first = launch { store.purchase(Activity(), ProductIds.PLUS_YEARLY) }
        runCurrent()
        first.cancel()
        runCurrent()
        val shown = screen(store)

        purchase.playSheet.completeExceptionally(StorePendingException())
        runCurrent()
        assertEquals(listOf<PurchaseResult>(PurchaseResult.Pending), shown)
    }

    @Test fun aPurchaseThatGoesThrough_showsNothing_andTheButtonsAreFreeAgain() = runTest {
        val backend = FakePurchasesBackend()
        val purchase = Purchase(backend)
        val store = StoreManager(backend, scope = backgroundScope, debug = null)
        runCurrent()

        val first = launch { store.purchase(Activity(), ProductIds.PRO) }
        runCurrent()
        first.cancel()
        runCurrent()
        val shown = screen(store)

        purchase.playSheet.complete(customer(ProductIds.PRO, listOf(Entitlements.PRO)))
        runCurrent()
        assertTrue(shown.isEmpty())
        assertTrue(store.ownsPro)
        assertNull(purchaseInFlight(store.state.value.purchasingProductId, tappedHere = null))
    }

    @Test fun aStoreOpenedAfterAFailure_doesNotShowIt_andReloadingClearsIt() = runTest {
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { throw IllegalStateException("Payment declined") }
        val store = StoreManager(backend, scope = backgroundScope, debug = null)
        runCurrent()

        // Nobody is watching when it fails.
        assertEquals(PurchaseResult.Failed("Payment declined"), store.purchase(Activity(), ProductIds.PRO))
        assertEquals("Payment declined", store.state.value.lastError)

        // The next visit opens on that state, then reloads the store, as the screen does.
        val shown = screen(store)
        store.refresh()
        runCurrent()
        assertTrue(shown.isEmpty())
        assertNull(store.state.value.lastError)

        // A failure during this visit is shown.
        assertEquals(PurchaseResult.Failed("Payment declined"), store.purchase(Activity(), ProductIds.PRO))
        runCurrent()
        assertEquals(listOf<PurchaseResult>(PurchaseResult.Failed("Payment declined")), shown)
    }
}
