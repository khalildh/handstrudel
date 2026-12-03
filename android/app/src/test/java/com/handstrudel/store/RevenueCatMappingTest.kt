package com.handstrudel.store

import com.revenuecat.purchases.CustomerInfo
import com.revenuecat.purchases.VerificationResult
import com.revenuecat.purchases.models.Period
import com.revenuecat.purchases.models.Price
import com.revenuecat.purchases.models.TestStoreProduct
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * `RevenueCatBackend`'s mapping, run against the RevenueCat SDK's own objects instead of
 * `FakePurchasesBackend`: products from the SDK's `TestStoreProduct` (its options and default
 * offer are the SDK's logic), and customer info parsed by the SDK from a response shaped like
 * the one RevenueCat's server sends. What Google Play itself returns is not covered here.
 */
class RevenueCatMappingTest {

    // Products

    private val week = Period(1, Period.Unit.WEEK, "P1W")
    private val month = Period(1, Period.Unit.MONTH, "P1M")
    private val year = Period(1, Period.Unit.YEAR, "P1Y")

    private fun plan(id: String, price: Price, period: Period, freeTrial: Period? = null, intro: Price? = null) =
        TestStoreProduct(
            id = id, name = "HandStrudel+", title = "HandStrudel+ (HandStrudel)", description = "Everything in Pro, and more",
            price = price, period = period, freeTrialPeriod = freeTrial, introPrice = intro,
        )

    @Test fun pro_isAOneTimeProductWithItsPrice() {
        val pro = TestStoreProduct(
            id = ProductIds.PRO, name = "Pro", title = "Pro (HandStrudel)", description = "Every sound",
            price = Price("$9.99", 9_990_000, "USD"), period = null,
        ).toStoreProduct()
        assertEquals(
            StoreProduct(
                id = "com.handstrudel.pro", title = "Pro", description = "Every sound", displayPrice = "$9.99",
                isSubscription = false, priceMicros = 9_990_000, currencyCode = "USD", period = null, freeTrial = null,
            ),
            pro,
        )
    }

    @Test fun aPlanKeepsItsBasePlanIdItsFullPriceAndItsPeriod() {
        val monthly = plan(ProductIds.PLUS_MONTHLY, Price("$4.99", 4_990_000, "USD"), month).toStoreProduct()
        assertEquals("com.handstrudel.plus:monthly", monthly.id)
        assertTrue(monthly.isSubscription)
        assertEquals("$4.99", monthly.displayPrice)
        assertEquals(4_990_000L, monthly.priceMicros)
        assertEquals("USD", monthly.currencyCode)
        assertEquals(StorePeriod(1, StorePeriod.Unit.MONTH), monthly.period)
        assertNull(monthly.freeTrial)
    }

    @Test fun aFreeTrialComesFromTheOfferAPurchaseWouldBuy() {
        val yearly = plan(ProductIds.PLUS_YEARLY, Price("€29,99", 29_990_000, "EUR"), year, freeTrial = week).toStoreProduct()
        assertEquals("com.handstrudel.plus:yearly", yearly.id)
        assertEquals(StorePeriod(1, StorePeriod.Unit.YEAR), yearly.period)
        assertEquals(StorePeriod(1, StorePeriod.Unit.WEEK), yearly.freeTrial)
        // The price shown is the plan's own, never the trial's ("Free").
        assertEquals("€29,99", yearly.displayPrice)
        assertEquals(29_990_000L, yearly.priceMicros)
        assertEquals("EUR", yearly.currencyCode)
    }

    @Test fun aTrialGivenInDaysStaysInDays() {
        // Google Play writes a one-week trial as P1W or P7D; the screen reads both as a week.
        val yearly = plan(ProductIds.PLUS_YEARLY, Price("$29.99", 29_990_000, "USD"), year, freeTrial = Period(7, Period.Unit.DAY, "P7D"))
        assertEquals(StorePeriod(7, StorePeriod.Unit.DAY), yearly.toStoreProduct().freeTrial)
    }

    @Test fun aCheaperFirstPeriodIsNotAFreeTrial() {
        val yearly = plan(ProductIds.PLUS_YEARLY, Price("$29.99", 29_990_000, "USD"), year, intro = Price("$0.99", 990_000, "USD")).toStoreProduct()
        assertNull(yearly.freeTrial)
        // Still the full price: the store never shows an introductory price as the plan's price.
        assertEquals("$29.99", yearly.displayPrice)
        assertEquals(29_990_000L, yearly.priceMicros)
    }

    @Test fun aProductWithoutANameUsesItsTitle() {
        val pro = TestStoreProduct(
            id = ProductIds.PRO, name = "", title = "Pro (HandStrudel)", description = "",
            price = Price("$9.99", 9_990_000, "USD"), period = null,
        ).toStoreProduct()
        assertEquals("Pro (HandStrudel)", pro.title)
    }

    @Test fun periods() {
        assertEquals(StorePeriod(3, StorePeriod.Unit.DAY), Period(3, Period.Unit.DAY, "P3D").toStorePeriod())
        assertEquals(StorePeriod(2, StorePeriod.Unit.WEEK), Period(2, Period.Unit.WEEK, "P2W").toStorePeriod())
        assertEquals(StorePeriod(6, StorePeriod.Unit.MONTH), Period(6, Period.Unit.MONTH, "P6M").toStorePeriod())
        assertEquals(StorePeriod(1, StorePeriod.Unit.YEAR), year.toStorePeriod())
        // A period the SDK could not read: no suffix and no per-month price rather than a wrong one.
        assertNull(Period(0, Period.Unit.UNKNOWN, "PT5M").toStorePeriod())
        val odd = plan(ProductIds.PLUS_MONTHLY, Price("$4.99", 4_990_000, "USD"), Period(0, Period.Unit.UNKNOWN, "PT5M")).toStoreProduct()
        assertTrue(odd.isSubscription)
        assertNull(odd.period)
    }

    // What Play is asked for, and the order the answer is listed in

    @Test fun theSubscriptionIsAskedForAsASubscription_everythingElseAsAOneTimeProduct() {
        val onSale = playQuery(ProductIds.playFetchIds)
        assertEquals(listOf("com.handstrudel.pro"), onSale.inApp)
        assertEquals(listOf("com.handstrudel.plus"), onSale.subscriptions)

        // A plan bought before the products loaded is fetched through its subscription.
        for (plan in ProductIds.plusPlans) {
            val one = playQuery(listOf(ProductIds.fetchId(plan)))
            assertEquals(plan, emptyList<String>(), one.inApp)
            assertEquals(plan, listOf("com.handstrudel.plus"), one.subscriptions)
        }
        val pro = playQuery(listOf(ProductIds.fetchId(ProductIds.PRO)))
        assertEquals(listOf("com.handstrudel.pro"), pro.inApp)
        assertTrue(pro.subscriptions.isEmpty())

        val nothing = playQuery(emptyList())
        assertTrue(nothing.inApp.isEmpty())
        assertTrue(nothing.subscriptions.isEmpty())
    }

    @Test fun loadedProductsAreListedProThenMonthlyThenYearly() {
        val expected = listOf(ProductIds.PRO, ProductIds.PLUS_MONTHLY, ProductIds.PLUS_YEARLY)
        assertEquals(expected, listOf(ProductIds.PLUS_YEARLY, ProductIds.PLUS_MONTHLY, ProductIds.PRO).sortedBy(::saleOrder))
        assertEquals(expected, listOf(ProductIds.PLUS_MONTHLY, ProductIds.PRO, ProductIds.PLUS_YEARLY).sortedBy(::saleOrder))
        // Anything unexpected sits between Pro and the plans.
        assertEquals(
            listOf(ProductIds.PRO, "something.else", ProductIds.PLUS_MONTHLY),
            listOf("something.else", ProductIds.PLUS_MONTHLY, ProductIds.PRO).sortedBy(::saleOrder),
        )
    }

    // Customer info

    // The SDK treats a response older than three days by today's date, so the dates are relative to now.
    private val now = Date()
    private val nextMonth = Date(now.time + TimeUnit.DAYS.toMillis(30))
    private val yesterday = Date(now.time - TimeUnit.DAYS.toMillis(1))
    private val lastMonth = Date(now.time - TimeUnit.DAYS.toMillis(30))

    private fun iso(date: Date): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(date)

    /** One entry of the response's `subscriptions`. */
    private fun subscription(store: String, expires: Date, basePlan: String? = null) = JSONObject()
        .put("expires_date", iso(expires))
        .put("purchase_date", iso(lastMonth))
        .put("original_purchase_date", iso(lastMonth))
        .put("period_type", "normal")
        .put("store", store)
        .put("is_sandbox", false)
        .put("ownership_type", "PURCHASED")
        .put("unsubscribe_detected_at", JSONObject.NULL)
        .put("billing_issues_detected_at", JSONObject.NULL)
        .apply { if (basePlan != null) put("product_plan_identifier", basePlan) }

    /** One entry of the response's `entitlements`. */
    private fun entitlement(product: String, expires: Date?, basePlan: String? = null) = JSONObject()
        .put("expires_date", expires?.let(::iso) ?: JSONObject.NULL)
        .put("purchase_date", iso(lastMonth))
        .put("product_identifier", product)
        .apply { if (basePlan != null) put("product_plan_identifier", basePlan) }

    /** One purchase in the response's `non_subscriptions`. */
    private fun oneTimePurchase(store: String = "play_store") = JSONArray().put(
        JSONObject()
            .put("id", "a1b2c3d4e5")
            .put("purchase_date", iso(lastMonth))
            .put("original_purchase_date", iso(lastMonth))
            .put("store", store)
            .put("is_sandbox", false),
    )

    /** A customer info as the SDK builds it from the server's answer (`GET /v1/subscribers/<id>`). */
    private fun customerInfo(
        entitlements: Map<String, JSONObject> = emptyMap(),
        subscriptions: Map<String, JSONObject> = emptyMap(),
        nonSubscriptions: Map<String, JSONArray> = emptyMap(),
    ): CustomerInfo {
        val subscriber = JSONObject()
            .put("original_app_user_id", "6F1C2B9E-1D2A-4C3B-9E8F-7A6B5C4D3E2F")
            .put("first_seen", iso(lastMonth))
            .put("original_purchase_date", JSONObject.NULL)
            .put("management_url", JSONObject.NULL)
            .put("entitlements", JSONObject().apply { entitlements.forEach { (id, value) -> put(id, value) } })
            .put("subscriptions", JSONObject().apply { subscriptions.forEach { (id, value) -> put(id, value) } })
            .put("non_subscriptions", JSONObject().apply { nonSubscriptions.forEach { (id, value) -> put(id, value) } })
        val body = JSONObject().put("request_date", iso(now)).put("subscriber", subscriber)
        // The SDK's parser is not public API; the test calls it the way the SDK does.
        val factory = Class.forName("com.revenuecat.purchases.common.CustomerInfoFactory")
        val build = factory.getMethod("buildCustomerInfo", JSONObject::class.java, Date::class.java, VerificationResult::class.java)
        return build.invoke(factory.getField("INSTANCE").get(null), body, now, VerificationResult.NOT_REQUESTED) as CustomerInfo
    }

    @Test fun aNewCustomerOwnsNothing() {
        val snapshot = customerInfo().snapshot()
        assertEquals(CustomerSnapshot(), snapshot)
        assertFalse(snapshot.hasProAccess)
    }

    @Test fun aProOwner() {
        val snapshot = customerInfo(
            entitlements = mapOf("pro" to entitlement("com.handstrudel.pro", expires = null)),
            nonSubscriptions = mapOf("com.handstrudel.pro" to oneTimePurchase()),
        ).snapshot()
        assertEquals(setOf("pro"), snapshot.activeEntitlements)
        assertTrue(snapshot.activeSubscriptions.isEmpty())
        // `ownsPro` reads this.
        assertEquals(setOf("com.handstrudel.pro"), snapshot.allPurchasedProductIds)
        assertTrue(snapshot.hasProAccess)
        assertFalse(snapshot.hasPlusFeatures)
        assertFalse(snapshot.hasSubscription)
    }

    @Test fun aPlaySubscriber_isActiveUnderTheBasePlanId() {
        val snapshot = customerInfo(
            entitlements = mapOf(
                "pro" to entitlement("com.handstrudel.plus", nextMonth, basePlan = "monthly"),
                "plus_features" to entitlement("com.handstrudel.plus", nextMonth, basePlan = "monthly"),
            ),
            subscriptions = mapOf("com.handstrudel.plus" to subscription("play_store", nextMonth, basePlan = "monthly")),
        ).snapshot()
        assertEquals(setOf("pro", "plus_features"), snapshot.activeEntitlements)
        assertEquals(setOf("com.handstrudel.plus:monthly"), snapshot.activeSubscriptions)
        assertEquals(setOf("com.handstrudel.plus:monthly"), snapshot.allPurchasedProductIds)
        assertTrue(snapshot.hasSubscription)
        assertTrue(snapshot.hasPlusFeatures)
        assertTrue(snapshot.hasProAccess)
    }

    @Test fun anAppStoreSubscriber_isAMemberHereToo() {
        // Same RevenueCat project: the App Store subscription arrives under its own product id.
        for (product in listOf("com.handstrudel.plus.monthly", "com.handstrudel.plus.yearly")) {
            val snapshot = customerInfo(
                entitlements = mapOf("pro" to entitlement(product, nextMonth), "plus_features" to entitlement(product, nextMonth)),
                subscriptions = mapOf(product to subscription("app_store", nextMonth)),
            ).snapshot()
            assertEquals(product, setOf(product), snapshot.activeSubscriptions)
            assertTrue(product, snapshot.hasSubscription)
            assertTrue(product, snapshot.hasPlusFeatures)
        }
    }

    @Test fun aSubscriberWhoAlsoBoughtPro() {
        val snapshot = customerInfo(
            entitlements = mapOf(
                "pro" to entitlement("com.handstrudel.pro", expires = null),
                "plus_features" to entitlement("com.handstrudel.plus", nextMonth, basePlan = "yearly"),
            ),
            subscriptions = mapOf("com.handstrudel.plus" to subscription("play_store", nextMonth, basePlan = "yearly")),
            nonSubscriptions = mapOf("com.handstrudel.pro" to oneTimePurchase()),
        ).snapshot()
        assertEquals(setOf("com.handstrudel.plus:yearly"), snapshot.activeSubscriptions)
        assertEquals(setOf("com.handstrudel.pro", "com.handstrudel.plus:yearly"), snapshot.allPurchasedProductIds)
        assertTrue(ProductIds.PRO in snapshot.allPurchasedProductIds)
    }

    @Test fun aLapsedSubscription_leavesHistoryAndNoAccess() {
        val snapshot = customerInfo(
            entitlements = mapOf(
                "pro" to entitlement("com.handstrudel.plus", yesterday, basePlan = "monthly"),
                "plus_features" to entitlement("com.handstrudel.plus", yesterday, basePlan = "monthly"),
            ),
            subscriptions = mapOf("com.handstrudel.plus" to subscription("play_store", yesterday, basePlan = "monthly")),
        ).snapshot()
        assertTrue(snapshot.activeEntitlements.isEmpty())
        assertTrue(snapshot.activeSubscriptions.isEmpty())
        // Restore tells an expired subscription from none at all by this.
        assertEquals(setOf("com.handstrudel.plus:monthly"), snapshot.allPurchasedProductIds)
        assertFalse(snapshot.hasSubscription)
        assertFalse(snapshot.hasPlusFeatures)
        assertFalse(snapshot.hasProAccess)
    }

    @Test fun anInviteReward_grantsTheEntitlementsWithoutASubscription() {
        // A promotional entitlement is its own product on the "promotional" store.
        val snapshot = customerInfo(
            entitlements = mapOf(
                "pro" to entitlement("rc_promo_pro_monthly", nextMonth),
                "plus_features" to entitlement("rc_promo_plus_features_monthly", nextMonth),
            ),
            subscriptions = mapOf(
                "rc_promo_pro_monthly" to subscription("promotional", nextMonth),
                "rc_promo_plus_features_monthly" to subscription("promotional", nextMonth),
            ),
        ).snapshot()
        assertEquals(setOf("pro", "plus_features"), snapshot.activeEntitlements)
        assertTrue(snapshot.hasPlusFeatures)
        assertTrue(snapshot.hasProAccess)
        // Not a member: the store still offers the subscription, and Pro is not "owned".
        assertFalse(snapshot.hasSubscription)
        assertFalse(ProductIds.PRO in snapshot.allPurchasedProductIds)
    }

    @Test fun aKitBoughtBefore_keepsItsEntitlement() {
        val snapshot = customerInfo(
            entitlements = mapOf("kit_808" to entitlement("com.handstrudel.kit.808", expires = null)),
            nonSubscriptions = mapOf("com.handstrudel.kit.808" to oneTimePurchase(store = "app_store")),
        ).snapshot()
        assertEquals(setOf("kit_808"), snapshot.activeEntitlements)
        assertEquals(setOf("com.handstrudel.kit.808"), snapshot.allPurchasedProductIds)
        assertFalse(snapshot.hasProAccess)
    }
}
