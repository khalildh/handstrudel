package com.handstrudel.store

import android.app.Activity

/** In-memory [PurchasesBackend] for JVM tests. Every call is scripted through lambdas. */
class FakePurchasesBackend(
    var info: CustomerSnapshot = CustomerSnapshot(),
) : PurchasesBackend {
    var restoreHandler: suspend () -> CustomerSnapshot = { info }
    var purchaseHandler: suspend (String) -> CustomerSnapshot = { info }

    /** What Play has on sale; `products` answers like Play does (see [products]). */
    var catalog: List<StoreProduct> = STORE_CATALOG
    var productsError: Exception? = null
    var customerInfoError: Exception? = null

    var restoreCalls = 0
    val logIns = mutableListOf<String>()
    var logOuts = 0
    val purchases = mutableListOf<String>()

    /** One entry per `customerInfo` call: was it asked fresh from the server? */
    val customerInfoFetches = mutableListOf<Boolean>()

    /** One entry per `products` call: the ids asked for. */
    val productFetches = mutableListOf<List<String>>()
    private var listener: ((CustomerSnapshot) -> Unit)? = null

    override suspend fun customerInfo(fresh: Boolean): CustomerSnapshot {
        customerInfoFetches += fresh
        customerInfoError?.let { throw it }
        return info
    }

    override suspend fun restore(): CustomerSnapshot {
        restoreCalls++
        return restoreHandler()
    }

    /** Like Play: a one-time product by its id, the subscription by its id as one product per base plan. */
    override suspend fun products(ids: List<String>): List<StoreProduct> {
        productFetches += ids
        productsError?.let { throw it }
        return catalog.filter { ProductIds.fetchId(it.id) in ids }
    }

    override suspend fun purchase(activity: Activity, productId: String): CustomerSnapshot {
        purchases += productId
        return purchaseHandler(productId)
    }

    override suspend fun logIn(appUserId: String): CustomerSnapshot {
        logIns += appUserId
        return info
    }

    override suspend fun logOut(): CustomerSnapshot {
        logOuts++
        return CustomerSnapshot()
    }

    override fun setListener(listener: (CustomerSnapshot) -> Unit) {
        this.listener = listener
    }

    /** Simulates RevenueCat's `UpdatedCustomerInfoListener`. */
    fun push(info: CustomerSnapshot) {
        this.info = info
        listener?.invoke(info)
    }

    companion object {
        val PRO_PRODUCT = StoreProduct(
            ProductIds.PRO, "Pro", "", "$9.99", isSubscription = false, priceMicros = 9_990_000, currencyCode = "USD",
        )
        val MONTHLY_PRODUCT = StoreProduct(
            ProductIds.PLUS_MONTHLY, "HandStrudel+", "", "$4.99", isSubscription = true, priceMicros = 4_990_000,
            currencyCode = "USD", period = StorePeriod(1, StorePeriod.Unit.MONTH),
        )
        val YEARLY_PRODUCT = StoreProduct(
            ProductIds.PLUS_YEARLY, "HandStrudel+", "", "$29.99", isSubscription = true, priceMicros = 29_990_000,
            currencyCode = "USD", period = StorePeriod(1, StorePeriod.Unit.YEAR),
            freeTrial = StorePeriod(1, StorePeriod.Unit.WEEK),
        )

        /** Everything 1.0.2 sells. */
        val STORE_CATALOG = listOf(PRO_PRODUCT, MONTHLY_PRODUCT, YEARLY_PRODUCT)

        /** iOS test helper `customerInfo(productId:entitlementIds:expiration:)`: active unless [expired]. */
        fun customer(productId: String? = null, entitlementIds: List<String> = emptyList(), expired: Boolean = false, subscription: Boolean = false) =
            CustomerSnapshot(
                activeEntitlements = if (productId != null && !expired) entitlementIds.toSet() else emptySet(),
                activeSubscriptions = if (productId != null && subscription && !expired) setOf(productId) else emptySet(),
                allPurchasedProductIds = setOfNotNull(productId),
            )
    }
}
