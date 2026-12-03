package com.handstrudel.store

import android.app.Activity
import com.handstrudel.app.AppAnalyticsEvent
import com.handstrudel.app.Funnel
import com.handstrudel.app.FunnelRecorder
import com.handstrudel.store.FakePurchasesBackend.Companion.customer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * The store's funnel events (1.0.2 #109; iOS `StoreManager.purchase`): `purchase_started` once
 * there is a product to buy, `purchase_completed` when the purchase finished and was not
 * cancelled, each with the product as its detail (`pro`, `plus_monthly`, `plus_yearly`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PurchaseDetailTest {

    private class Recorder : FunnelRecorder {
        val events = mutableListOf<Pair<String, String?>>()
        override fun record(event: AppAnalyticsEvent, detail: String?) {
            events += event.raw to detail
        }
    }

    private val recorder = Recorder()
    private lateinit var previous: FunnelRecorder

    @Before fun install() {
        previous = Funnel.recorder
        Funnel.recorder = recorder
    }

    @After fun restore() {
        Funnel.recorder = previous
    }

    private fun TestScope.store(backend: FakePurchasesBackend?) =
        StoreManager(backend, scope = backgroundScope, debug = null)

    // Product id → detail

    @Test fun everyProductOnSaleHasADetail() {
        assertEquals("pro", Funnel.purchaseDetail(ProductIds.PRO))
        assertEquals("plus_monthly", Funnel.purchaseDetail(ProductIds.PLUS_MONTHLY))
        assertEquals("plus_yearly", Funnel.purchaseDetail(ProductIds.PLUS_YEARLY))
        // Everything the Play build sells is on the allow-list, so no purchase goes uncounted.
        ProductIds.playAllProductIds.forEach { assertTrue(it, Funnel.purchaseDetail(it) != null) }
    }

    @Test fun theIosIdsMapToTheSameDetails() {
        assertEquals("plus_monthly", Funnel.purchaseDetail(ProductIds.IOS_PLUS_MONTHLY))
        assertEquals("plus_yearly", Funnel.purchaseDetail(ProductIds.IOS_PLUS_YEARLY))
    }

    @Test fun anythingElseHasNoDetailAndSendsNothing() {
        listOf(ProductIds.KIT_808, ProductIds.STUDIO_PACK, ProductIds.PLUS_SUBSCRIPTION, "pro", "").forEach {
            assertNull(it, Funnel.purchaseDetail(it))
            Funnel.purchaseStarted(it)
            Funnel.purchaseCompleted(it)
        }
        assertTrue(recorder.events.isEmpty())
    }

    // What a purchase records

    @Test fun aPurchaseRecordsStartedThenCompleted() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { customer(it, listOf(Entitlements.PRO)) }
        assertEquals(PurchaseResult.Success, store(backend).purchase(Activity(), ProductIds.PRO))
        assertEquals(listOf("purchase_started" to "pro", "purchase_completed" to "pro"), recorder.events)
    }

    @Test fun eachPlanIsRecordedUnderItsOwnDetail() = runTest(UnconfinedTestDispatcher()) {
        val store = store(FakePurchasesBackend())
        store.purchase(Activity(), ProductIds.PLUS_MONTHLY)
        store.purchase(Activity(), ProductIds.PLUS_YEARLY)
        assertEquals(
            listOf(
                "purchase_started" to "plus_monthly", "purchase_completed" to "plus_monthly",
                "purchase_started" to "plus_yearly", "purchase_completed" to "plus_yearly",
            ),
            recorder.events,
        )
    }

    @Test fun aCancelledPurchaseRecordsStartedButNotCompleted() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        backend.purchaseHandler = { throw StoreCancelledException() }
        assertEquals(PurchaseResult.Cancelled, store(backend).purchase(Activity(), ProductIds.PLUS_YEARLY))
        assertEquals(listOf("purchase_started" to "plus_yearly"), recorder.events)
    }

    @Test fun aPendingOrFailedPurchaseIsNotCompleted() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val store = store(backend)

        backend.purchaseHandler = { throw StorePendingException() }
        assertEquals(PurchaseResult.Pending, store.purchase(Activity(), ProductIds.PRO))
        backend.purchaseHandler = { throw IOException("Payment declined") }
        assertEquals(PurchaseResult.Failed("Payment declined"), store.purchase(Activity(), ProductIds.PRO))

        assertEquals(listOf("purchase_started" to "pro", "purchase_started" to "pro"), recorder.events)
    }

    @Test fun aProductThatCannotBeLoadedRecordsNothing() = runTest(UnconfinedTestDispatcher()) {
        // iOS throws `productNotFound` before `purchase(_:)` is reached.
        val backend = FakePurchasesBackend().apply { catalog = emptyList() }
        val result = store(backend).purchase(Activity(), ProductIds.PRO)
        assertEquals(PurchaseResult.Failed("Product unavailable: com.handstrudel.pro"), result)
        assertTrue(recorder.events.isEmpty())
    }

    @Test fun withoutAStoreKeyNothingIsRecorded() = runTest(UnconfinedTestDispatcher()) {
        // iOS: `guard Purchases.isConfigured else { throw StoreError.purchasesUnavailable }` comes first.
        val result = store(null).purchase(Activity(), ProductIds.PRO)
        assertEquals(PurchaseResult.Failed("Purchases are unavailable in this test build."), result)
        assertTrue(recorder.events.isEmpty())
    }

    @Test fun aPurchaseThatOutlivesItsScreenIsStillCompleted() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        val playSheet = CompletableDeferred<CustomerSnapshot>()
        backend.purchaseHandler = { playSheet.await() }
        val store = store(backend)

        val screen = launch { store.purchase(Activity(), ProductIds.PRO) }
        assertEquals(listOf("purchase_started" to "pro"), recorder.events)
        screen.cancel()

        playSheet.complete(customer(ProductIds.PRO, listOf(Entitlements.PRO)))
        screen.join()
        assertEquals(listOf("purchase_started" to "pro", "purchase_completed" to "pro"), recorder.events)
    }

    @Test fun restoringIsNotAPurchase() = runTest(UnconfinedTestDispatcher()) {
        val backend = FakePurchasesBackend()
        backend.restoreHandler = { customer(ProductIds.PRO, listOf(Entitlements.PRO)) }
        assertEquals(RestoreOutcome.ACCESS_AVAILABLE, store(backend).restore())
        assertTrue(recorder.events.isEmpty())
    }
}
