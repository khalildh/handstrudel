package com.handstrudel.store

/**
 * Store product ids (iOS `StoreManager`, 1.0.2).
 *
 * Two things are for sale: Pro (one-time) and HandStrudel+ (monthly or yearly). The four old
 * packs are no longer sold; their ids stay so people who bought one keep it (see
 * [Entitlements.legacyPackEntitlement] and `StoreManager.isUnlocked`).
 */
object ProductIds {
    // Legacy packs and kits: never fetched or sold, only looked up for entitlements.
    const val STUDIO_PACK = "com.handstrudel.pack.studio"
    const val PARTY_PACK = "com.handstrudel.pack.party"
    const val KIT_808 = "com.handstrudel.kit.808"
    const val KIT_ELECTRONIC = "com.handstrudel.kit.electronic"

    const val PRO = "com.handstrudel.pro"
    const val IOS_PLUS_MONTHLY = "com.handstrudel.plus.monthly"
    const val IOS_PLUS_YEARLY = "com.handstrudel.plus.yearly"

    /** iOS `allProductIds`: what the App Store build sells. */
    val iosAllProductIds: Set<String> = setOf(PRO, IOS_PLUS_MONTHLY, IOS_PLUS_YEARLY)

    // Google Play. Pro keeps the iOS id (one-time, non-consumable). Plus is one subscription
    // with two base plans; RevenueCat names each purchasable option `<subscriptionId>:<basePlanId>`.
    const val PLUS_SUBSCRIPTION = "com.handstrudel.plus"
    const val PLUS_MONTHLY = "$PLUS_SUBSCRIPTION:monthly"
    const val PLUS_YEARLY = "$PLUS_SUBSCRIPTION:yearly"

    /** What `StoreManager.refresh` asks Play for (the subscription by its subscription id). */
    val playFetchIds: List<String> = listOf(PRO, PLUS_SUBSCRIPTION)

    /** Plus base plans, monthly first. */
    val plusPlans: List<String> = listOf(PLUS_MONTHLY, PLUS_YEARLY)

    /** Everything the Play build sells, as purchasable ids (iOS `allProductIds`). */
    val playAllProductIds: Set<String> = setOf(PRO, PLUS_MONTHLY, PLUS_YEARLY)

    /**
     * True for an active-subscription id that is HandStrudel+ on either store:
     * Play (`com.handstrudel.plus` / `com.handstrudel.plus:<basePlan>`) or the iOS
     * monthly/yearly products (same RevenueCat project, so an iOS subscription
     * shows up in the Android customer info).
     */
    fun isPlusSubscription(id: String): Boolean =
        id == PLUS_SUBSCRIPTION || id.startsWith("$PLUS_SUBSCRIPTION:") ||
            id == IOS_PLUS_MONTHLY || id == IOS_PLUS_YEARLY

    /**
     * The id `PurchasesBackend.products` takes to load [productId]: a Plus base plan is fetched
     * through its subscription; anything else by its own id.
     */
    fun fetchId(productId: String): String = productId.substringBefore(':')

    /**
     * The product a locked item asks the player to buy, following [Entitlements.offer]:
     * looks (filters, hand themes) → the HandStrudel+ subscription, everything else → Pro.
     * The legacy pack and kit ids are not sold any more, so they resolve to Pro as well.
     */
    fun productId(packId: String): String = when (Entitlements.offer(packId)) {
        StoreOffer.PLUS -> PLUS_SUBSCRIPTION
        StoreOffer.PRO -> PRO
    }
}
