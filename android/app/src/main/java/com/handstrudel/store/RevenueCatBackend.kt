package com.handstrudel.store

import android.app.Activity
import android.content.Context
import com.revenuecat.purchases.CacheFetchPolicy
import com.revenuecat.purchases.CustomerInfo
import com.revenuecat.purchases.LogLevel
import com.revenuecat.purchases.ProductType
import com.revenuecat.purchases.PurchaseParams
import com.revenuecat.purchases.Purchases
import com.revenuecat.purchases.PurchasesConfiguration
import com.revenuecat.purchases.PurchasesErrorCode
import com.revenuecat.purchases.PurchasesException
import com.revenuecat.purchases.PurchasesTransactionException
import com.revenuecat.purchases.awaitCustomerInfo
import com.revenuecat.purchases.awaitGetProducts
import com.revenuecat.purchases.awaitLogIn
import com.revenuecat.purchases.awaitLogOut
import com.revenuecat.purchases.awaitPurchase
import com.revenuecat.purchases.awaitRestore
import com.revenuecat.purchases.interfaces.UpdatedCustomerInfoListener
import com.revenuecat.purchases.models.Period
import com.revenuecat.purchases.models.StoreProduct as RcProduct

/** [PurchasesBackend] over the RevenueCat Android SDK. Only created when an API key exists. */
class RevenueCatBackend private constructor(private val purchases: Purchases) : PurchasesBackend {

    /** RevenueCat products by id, so a purchase doesn't refetch what the store already loaded. */
    private val cache = mutableMapOf<String, RcProduct>()

    /**
     * [fresh] uses `FETCH_CURRENT` rather than `invalidateCustomerInfoCache()`. Both ask the
     * server; invalidating also deletes the cached info, which would lock a paying customer out
     * if the fetch then failed (offline) and the app was restarted before the next success.
     */
    override suspend fun customerInfo(fresh: Boolean): CustomerSnapshot =
        purchases.awaitCustomerInfo(if (fresh) CacheFetchPolicy.FETCH_CURRENT else CacheFetchPolicy.default()).snapshot()

    override suspend fun restore(): CustomerSnapshot = translating { purchases.awaitRestore().snapshot() }

    override suspend fun products(ids: List<String>): List<StoreProduct> =
        fetch(ids).map { it.toStoreProduct() }.sortedBy { saleOrder(it.id) }

    override suspend fun purchase(activity: Activity, productId: String): CustomerSnapshot {
        val product = cache[productId]
            ?: fetch(listOf(ProductIds.fetchId(productId))).firstOrNull { it.id == productId }
            ?: throw IllegalStateException(StoreCopy.productUnavailable(productId))
        return translating {
            // A subscription product buys its default option: the free trial when there is one.
            purchases.awaitPurchase(PurchaseParams.Builder(activity, product).build()).customerInfo.snapshot()
        }
    }

    override suspend fun logIn(appUserId: String): CustomerSnapshot =
        translating { purchases.awaitLogIn(appUserId).customerInfo.snapshot() }

    override suspend fun logOut(): CustomerSnapshot = translating { purchases.awaitLogOut().snapshot() }

    override fun setListener(listener: (CustomerSnapshot) -> Unit) {
        purchases.updatedCustomerInfoListener = UpdatedCustomerInfoListener { listener(it.snapshot()) }
    }

    /**
     * Play returns the subscription `com.handstrudel.plus` as one product per base plan, with
     * the ids `com.handstrudel.plus:monthly` and `com.handstrudel.plus:yearly`.
     */
    private suspend fun fetch(ids: List<String>): List<RcProduct> {
        val query = playQuery(ids)
        val out = mutableListOf<RcProduct>()
        if (query.inApp.isNotEmpty()) out += purchases.awaitGetProducts(query.inApp, ProductType.INAPP)
        if (query.subscriptions.isNotEmpty()) out += purchases.awaitGetProducts(query.subscriptions, ProductType.SUBS)
        out.forEach { cache[it.id] = it }
        return out
    }

    private inline fun <T> translating(block: () -> T): T = try {
        block()
    } catch (e: PurchasesTransactionException) {
        if (e.userCancelled) throw StoreCancelledException()
        throw e.translated()
    } catch (e: PurchasesException) {
        throw e.translated()
    }

    private fun PurchasesException.translated(): Exception = when (code) {
        PurchasesErrorCode.PurchaseCancelledError -> StoreCancelledException()
        PurchasesErrorCode.PaymentPendingError -> StorePendingException()
        else -> IllegalStateException(error.message, this)
    }

    companion object {
        fun configure(context: Context, apiKey: String): RevenueCatBackend {
            if (!Purchases.isConfigured) {
                Purchases.logLevel = LogLevel.ERROR
                Purchases.configure(PurchasesConfiguration.Builder(context, apiKey).build())
            }
            return RevenueCatBackend(Purchases.sharedInstance)
        }
    }
}

// The mapping between RevenueCat's types and the store's plain values. Internal, not private:
// `RevenueCatMappingTest` runs it against the SDK's own objects.

/**
 * Google Play has two kinds of product and is asked for each kind on its own: the HandStrudel+
 * subscription as a subscription, everything else (Pro) as a one-time product.
 */
internal class PlayQuery(val inApp: List<String>, val subscriptions: List<String>)

internal fun playQuery(ids: List<String>): PlayQuery {
    val (subscriptions, inApp) = ids.partition { it == ProductIds.PLUS_SUBSCRIPTION }
    return PlayQuery(inApp = inApp, subscriptions = subscriptions)
}

/**
 * Sort key of a loaded product: what is on sale in fetch order (Pro first), then the Plus plans,
 * monthly before yearly, whatever order Play answered in.
 */
internal fun saleOrder(productId: String): Int {
    val plan = ProductIds.plusPlans.indexOf(productId)
    if (plan >= 0) return 100 + plan
    val i = ProductIds.playFetchIds.indexOf(productId)
    return if (i >= 0) i else 50
}

/**
 * Subscriptions keep RevenueCat's ids: a Play subscription is `<subscription>:<base plan>`
 * (`com.handstrudel.plus:monthly`), an App Store one is its product id; see
 * [ProductIds.isPlusSubscription].
 */
internal fun CustomerInfo.snapshot() = CustomerSnapshot(
    activeEntitlements = entitlements.active.filterValues { it.isActive }.keys,
    activeSubscriptions = activeSubscriptions,
    allPurchasedProductIds = allPurchasedProductIds,
    managementUrl = managementURL?.toString(),
)

/**
 * `price` is the full recurring price of a subscription's base plan (never an offer's price),
 * and `defaultOption` is what a purchase of the product buys: the option with the longest free
 * trial this customer is eligible for, else the cheapest one, else the base plan.
 */
internal fun RcProduct.toStoreProduct() = StoreProduct(
    id = id,
    title = name.ifBlank { title },
    description = description,
    displayPrice = price.formatted,
    isSubscription = type == ProductType.SUBS,
    priceMicros = price.amountMicros,
    currencyCode = price.currencyCode,
    period = period?.toStorePeriod(),
    freeTrial = defaultOption?.freePhase?.billingPeriod?.toStorePeriod(),
)

internal fun Period.toStorePeriod(): StorePeriod? = when (unit) {
    Period.Unit.DAY -> StorePeriod(value, StorePeriod.Unit.DAY)
    Period.Unit.WEEK -> StorePeriod(value, StorePeriod.Unit.WEEK)
    Period.Unit.MONTH -> StorePeriod(value, StorePeriod.Unit.MONTH)
    Period.Unit.YEAR -> StorePeriod(value, StorePeriod.Unit.YEAR)
    Period.Unit.UNKNOWN -> null
}
