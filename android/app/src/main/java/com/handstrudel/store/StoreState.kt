package com.handstrudel.store

/** Store UI state, published by [StoreGate.state]. */
data class StoreState(
    /** What is for sale and loaded: Pro and the two HandStrudel+ plans (iOS `products`). */
    val products: List<StoreProduct> = emptyList(),
    val isLoading: Boolean = false,
    val isRestoring: Boolean = false,
    /**
     * The product being bought, from the tap until the purchase has ended. A purchase outlives
     * the screen that started it, so every store screen reads its busy state from here.
     */
    val purchasingProductId: String? = null,
    /** Active entitlement ids: `pro`, `plus_features`, `studio_pack`, `party_pack`, `kit_808`, `kit_electronic`. */
    val activeEntitlements: Set<String> = emptySet(),
    /**
     * Why the last purchase failed. It and [isPurchasePending] say how a purchase ended, for a
     * store screen that did not start it; both are cleared when the next purchase starts and
     * when the store is reloaded.
     */
    val lastError: String? = null,
    /** The last purchase ended with Google Play still waiting for the payment ([StoreCopy.PENDING]). */
    val isPurchasePending: Boolean = false,
    /** iOS `purchasedIds`: legacy product ids of active entitlements + every purchased product id. */
    val purchasedIds: Set<String> = emptySet(),
    /** Active subscription product ids (any store in the RevenueCat project). */
    val activeSubscriptions: Set<String> = emptySet(),
    /** Where RevenueCat says this customer manages their subscription, when known. */
    val managementUrl: String? = null,
    /**
     * iOS `streakThemeLoan`: the hand theme a 7-day daily-sound streak lends for a week. Part of
     * the state so everything that collects it re-checks its locks when a loan starts or ends.
     */
    val streakThemeLoan: StreakThemeLoan? = null,
    /**
     * True once the customer's purchases were loaded at least once, and from the start when the
     * store has no key (nothing paid ever unlocks then, so there is nothing to load). While it is
     * false, "locked" only means that nobody has asked yet: nothing the player may own should be
     * taken away on it. (iOS has no such flag: it starts every launch on free selections.)
     */
    val entitlementsLoaded: Boolean = false,
)

/** A billing or trial period (RevenueCat `Period`, iOS `SubscriptionPeriod`). */
data class StorePeriod(val value: Int, val unit: Unit) {
    enum class Unit { DAY, WEEK, MONTH, YEAR }
}

data class StoreProduct(
    val id: String,
    val title: String,
    val description: String,
    /** The store's own formatted price, e.g. `$4.99` (iOS `localizedPriceString`). */
    val displayPrice: String,
    val isSubscription: Boolean,
    /** The price in millionths of the currency unit; 0 when unknown. */
    val priceMicros: Long = 0,
    /** ISO 4217 code of [priceMicros]; blank when unknown. */
    val currencyCode: String = "",
    /** How often a subscription renews; null for a one-time product. */
    val period: StorePeriod? = null,
    /** The free trial this customer would get (iOS `introductoryDiscount` with `.freeTrial`), if any. */
    val freeTrial: StorePeriod? = null,
)

sealed interface PurchaseResult {
    data object Success : PurchaseResult
    data object Cancelled : PurchaseResult
    data object Pending : PurchaseResult
    data class Failed(val message: String) : PurchaseResult
}

/** User-facing store copy shared by the manager and the UI. */
object StoreCopy {
    /** Google Play pending purchase (e.g. cash or a slow payment method). */
    const val PENDING = "Your purchase is pending. It will unlock once the payment completes."

    /** iOS `StoreError.purchasesUnavailable`: the build has no connection to the live store. */
    const val PURCHASES_UNAVAILABLE = "Purchases are unavailable in this test build."

    /** iOS `StoreError.productNotFound`. */
    fun productUnavailable(id: String) = "Product unavailable: $id"
}
