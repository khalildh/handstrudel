package com.handstrudel.store

/** What a locked item asks the player to buy (iOS `StoreManager.Offer`). */
enum class StoreOffer {
    /**
     * Music: instruments, scales, progressions, preset and drum packs.
     * Pro unlocks it once; HandStrudel+ includes it.
     */
    PRO,

    /** Looks: premium camera filters and hand themes. HandStrudel+ only. */
    PLUS,
}

/**
 * RevenueCat entitlement ids and the packId → offer mapping. A 1:1 port of iOS
 * `StoreManager.offer(for:)`, `legacyPackEntitlement(for:)` and
 * `legacyProductId(forEntitlement:)` (`Models/StoreManager.swift`, 1.0.2). Pure: no
 * RevenueCat types, unit-tested in `AT/store/EntitlementsTest`.
 *
 * The ids must match the RevenueCat dashboard (shared with iOS, so a purchase on
 * one platform unlocks the same content on the other for the same account).
 */
object Entitlements {
    /** Music content unlock (Pro one-time + Plus subscriptions). */
    const val PRO = "pro"
    /** Camera filters and hand themes: Plus subscriptions only. */
    const val PLUS_FEATURES = "plus_features"
    const val STUDIO = "studio_pack"
    const val PARTY = "party_pack"
    const val KIT_808 = "kit_808"
    const val KIT_ELECTRONIC = "kit_electronic"

    val all: Set<String> = setOf(PRO, PLUS_FEATURES, STUDIO, PARTY, KIT_808, KIT_ELECTRONIC)

    /**
     * Item pack ids that only HandStrudel+ unlocks. Everything else is music, which Pro
     * unlocks — including unknown ids, so a new item can never end up subscription-only
     * by accident.
     */
    val PLUS_ONLY_PACK_IDS: Set<String> = setOf("filter_pack", "visual_pack", "theme_pack")

    /** iOS `StoreManager.offer(for:)`. */
    fun offer(packId: String): StoreOffer = if (packId in PLUS_ONLY_PACK_IDS) StoreOffer.PLUS else StoreOffer.PRO

    /** The entitlement of a pack people could once buy on its own, if any (iOS `legacyPackEntitlement(for:)`). */
    fun legacyPackEntitlement(packId: String): String? = when (packId) {
        "studio", ProductIds.STUDIO_PACK -> STUDIO
        "party", ProductIds.PARTY_PACK -> PARTY
        "kit_808", ProductIds.KIT_808 -> KIT_808
        "kit_electronic", ProductIds.KIT_ELECTRONIC -> KIT_ELECTRONIC
        else -> null
    }

    /** Entitlement → the legacy product id it stands for; null for [PLUS_FEATURES] and unknown ids. */
    fun legacyProductId(entitlementId: String): String? = when (entitlementId) {
        STUDIO -> ProductIds.STUDIO_PACK
        PARTY -> ProductIds.PARTY_PACK
        KIT_808 -> ProductIds.KIT_808
        KIT_ELECTRONIC -> ProductIds.KIT_ELECTRONIC
        PRO -> ProductIds.PRO
        else -> null
    }
}

/**
 * Badge text on a locked row (1.0.2 seam S4): `PLUS` for the looks only HandStrudel+ unlocks
 * (camera filters, hand themes), else `PRO`. Callers: stage's lock capsules and store's `ProBadge`.
 */
fun lockBadgeText(packId: String?): String =
    if (packId != null && Entitlements.offer(packId) == StoreOffer.PLUS) "PLUS" else "PRO"
