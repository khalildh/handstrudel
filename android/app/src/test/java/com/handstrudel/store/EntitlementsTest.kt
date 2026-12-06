package com.handstrudel.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of iOS `StoreManagerTests` (ids and mappings, 1.0.2) plus the Android Play ids. */
class EntitlementsTest {

    // Product id constants

    @Test fun theStoreSellsOnlyProAndTheTwoPlusPlans() {
        assertEquals(setOf(ProductIds.PRO, ProductIds.IOS_PLUS_MONTHLY, ProductIds.IOS_PLUS_YEARLY), ProductIds.iosAllProductIds)
        assertEquals(setOf(ProductIds.PRO, ProductIds.PLUS_MONTHLY, ProductIds.PLUS_YEARLY), ProductIds.playAllProductIds)
        // The old packs and kits are not sold any more.
        listOf(ProductIds.STUDIO_PACK, ProductIds.PARTY_PACK, ProductIds.KIT_808, ProductIds.KIT_ELECTRONIC).forEach {
            assertFalse(it, it in ProductIds.iosAllProductIds)
            assertFalse(it, it in ProductIds.playAllProductIds)
            assertFalse(it, it in ProductIds.playFetchIds)
        }
    }

    @Test fun productIds_matchIos() {
        assertEquals("com.handstrudel.pack.studio", ProductIds.STUDIO_PACK)
        assertEquals("com.handstrudel.pack.party", ProductIds.PARTY_PACK)
        assertEquals("com.handstrudel.kit.808", ProductIds.KIT_808)
        assertEquals("com.handstrudel.kit.electronic", ProductIds.KIT_ELECTRONIC)
        assertEquals("com.handstrudel.pro", ProductIds.PRO)
        assertEquals("com.handstrudel.plus.monthly", ProductIds.IOS_PLUS_MONTHLY)
        assertEquals("com.handstrudel.plus.yearly", ProductIds.IOS_PLUS_YEARLY)
    }

    @Test fun playIds() {
        assertEquals("com.handstrudel.plus", ProductIds.PLUS_SUBSCRIPTION)
        assertEquals("com.handstrudel.plus:monthly", ProductIds.PLUS_MONTHLY)
        assertEquals("com.handstrudel.plus:yearly", ProductIds.PLUS_YEARLY)
        assertEquals(listOf("com.handstrudel.pro", "com.handstrudel.plus"), ProductIds.playFetchIds)
        assertEquals(listOf(ProductIds.PLUS_MONTHLY, ProductIds.PLUS_YEARLY), ProductIds.plusPlans)
    }

    @Test fun aBasePlanIsFetchedThroughItsSubscription() {
        assertEquals("com.handstrudel.plus", ProductIds.fetchId(ProductIds.PLUS_MONTHLY))
        assertEquals("com.handstrudel.plus", ProductIds.fetchId(ProductIds.PLUS_YEARLY))
        assertEquals("com.handstrudel.pro", ProductIds.fetchId(ProductIds.PRO))
    }

    // Entitlement ids (must match the RevenueCat dashboard)

    @Test fun entitlementIds_areDefined() {
        assertEquals("pro", Entitlements.PRO)
        assertEquals("plus_features", Entitlements.PLUS_FEATURES)
        assertEquals("studio_pack", Entitlements.STUDIO)
        assertEquals("party_pack", Entitlements.PARTY)
        assertEquals("kit_808", Entitlements.KIT_808)
        assertEquals("kit_electronic", Entitlements.KIT_ELECTRONIC)
        assertEquals(6, Entitlements.all.size)
    }

    // offer(packId)

    @Test fun looksAreTheOnlyPlusOffer() {
        assertEquals(setOf("filter_pack", "visual_pack", "theme_pack"), Entitlements.PLUS_ONLY_PACK_IDS)
        Entitlements.PLUS_ONLY_PACK_IDS.forEach { assertEquals(it, StoreOffer.PLUS, Entitlements.offer(it)) }
    }

    @Test fun everyMusicPackIsAProOffer() {
        listOf(
            "pro", ProductIds.PRO, "scale_pack",
            "studio", "party", "kit_808", "kit_electronic",
            ProductIds.STUDIO_PACK, ProductIds.PARTY_PACK, ProductIds.KIT_808, ProductIds.KIT_ELECTRONIC,
        ).forEach { assertEquals(it, StoreOffer.PRO, Entitlements.offer(it)) }
    }

    @Test fun anUnknownIdCanNeverEndUpSubscriptionOnly() {
        listOf("unknown_thing", "", "PRO", "FILTER_PACK", "filter_pack ", ProductIds.PLUS_MONTHLY).forEach {
            assertEquals(it, StoreOffer.PRO, Entitlements.offer(it))
        }
    }

    // legacyPackEntitlement(packId)

    @Test fun legacyPackEntitlement_coversTheFourOldPacksByEitherId() {
        assertEquals(Entitlements.STUDIO, Entitlements.legacyPackEntitlement("studio"))
        assertEquals(Entitlements.STUDIO, Entitlements.legacyPackEntitlement(ProductIds.STUDIO_PACK))
        assertEquals(Entitlements.PARTY, Entitlements.legacyPackEntitlement("party"))
        assertEquals(Entitlements.PARTY, Entitlements.legacyPackEntitlement(ProductIds.PARTY_PACK))
        assertEquals(Entitlements.KIT_808, Entitlements.legacyPackEntitlement("kit_808"))
        assertEquals(Entitlements.KIT_808, Entitlements.legacyPackEntitlement(ProductIds.KIT_808))
        assertEquals(Entitlements.KIT_ELECTRONIC, Entitlements.legacyPackEntitlement("kit_electronic"))
        assertEquals(Entitlements.KIT_ELECTRONIC, Entitlements.legacyPackEntitlement(ProductIds.KIT_ELECTRONIC))
    }

    @Test fun legacyPackEntitlement_isNullForEverythingElse() {
        listOf("pro", ProductIds.PRO, "scale_pack", "filter_pack", "visual_pack", "theme_pack", "unknown", "", "KIT_808").forEach {
            assertNull(it, Entitlements.legacyPackEntitlement(it))
        }
    }

    // productId(packId): what a locked item asks the player to buy

    @Test fun productId_followsTheOffer() {
        listOf("pro", "scale_pack", "studio", "party", "kit_808", "kit_electronic", ProductIds.KIT_808, "anything").forEach {
            assertEquals(it, ProductIds.PRO, ProductIds.productId(it))
        }
        listOf("filter_pack", "visual_pack", "theme_pack").forEach {
            assertEquals(it, ProductIds.PLUS_SUBSCRIPTION, ProductIds.productId(it))
        }
    }

    // legacyProductId(entitlement)

    @Test fun legacyProductId_mapping() {
        assertEquals(ProductIds.PRO, Entitlements.legacyProductId(Entitlements.PRO))
        assertEquals(ProductIds.STUDIO_PACK, Entitlements.legacyProductId(Entitlements.STUDIO))
        assertEquals(ProductIds.PARTY_PACK, Entitlements.legacyProductId(Entitlements.PARTY))
        assertEquals(ProductIds.KIT_808, Entitlements.legacyProductId(Entitlements.KIT_808))
        assertEquals(ProductIds.KIT_ELECTRONIC, Entitlements.legacyProductId(Entitlements.KIT_ELECTRONIC))
        assertNull(Entitlements.legacyProductId(Entitlements.PLUS_FEATURES))
        assertNull(Entitlements.legacyProductId("nonexistent"))
    }

    // Subscriptions

    @Test fun isPlusSubscription_acceptsPlayAndIosIds() {
        assertTrue(ProductIds.isPlusSubscription("com.handstrudel.plus"))
        assertTrue(ProductIds.isPlusSubscription("com.handstrudel.plus:monthly"))
        assertTrue(ProductIds.isPlusSubscription("com.handstrudel.plus:yearly"))
        assertTrue(ProductIds.isPlusSubscription("com.handstrudel.plus.monthly"))
        assertTrue(ProductIds.isPlusSubscription("com.handstrudel.plus.yearly"))
        assertFalse(ProductIds.isPlusSubscription("com.handstrudel.pro"))
        assertFalse(ProductIds.isPlusSubscription("com.handstrudel.plusplus"))
        assertFalse(ProductIds.isPlusSubscription("com.handstrudel.plus.weekly"))
    }

    // Lock badge

    @Test fun lockBadge_saysPlusOnlyForLooks() {
        assertEquals("PRO", lockBadgeText(null))
        listOf("pro", "scale_pack", "kit_808", "studio", "unknown").forEach { assertEquals(it, "PRO", lockBadgeText(it)) }
        listOf("filter_pack", "visual_pack", "theme_pack").forEach { assertEquals(it, "PLUS", lockBadgeText(it)) }
    }

    @Test fun restoreMessages_coverEveryOutcome() {
        RestoreOutcome.entries.forEach { assertTrue(it.message.isNotBlank()) }
        assertTrue(RestoreOutcome.NO_ACTIVE_PURCHASES.message.contains("Google account"))
    }
}
