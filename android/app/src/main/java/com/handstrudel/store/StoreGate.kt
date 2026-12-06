package com.handstrudel.store

import android.app.Activity
import com.handstrudel.models.SoundSetup
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/**
 * Entitlement and purchase seam. Owner: store (WS6). Ports iOS `StoreManager`.
 * Consumers (studio-ui, capture, shell) only call this interface.
 */
interface StoreGate {
    /**
     * False when `BuildConfig.REVENUECAT_API_KEY` is blank (iOS `!Purchases.isConfigured`): nothing
     * paid unlocks. The store and the lock badges still show; the store screen says "Purchases
     * unavailable" and a purchase fails with "Purchases are unavailable in this test build."
     */
    val isConfigured: Boolean
    val state: StateFlow<StoreState>

    /**
     * True for free content (`packId == null`). Looks (`filter_pack`, `visual_pack`, `theme_pack`)
     * need HandStrudel+; everything else is music, which Pro unlocks, HandStrudel+ includes, and
     * a pack bought before 1.0.2 keeps unlocked for its own pack.
     */
    fun isUnlocked(packId: String?): Boolean
    /** Pro music content: Pro one-time, or HandStrudel+ (which includes everything in Pro). */
    val hasProAccess: Boolean
    /** HandStrudel+ features (camera filters, hand themes). Pro one-time does not grant these. */
    val hasPlusFeatures: Boolean
    /** An active recurring HandStrudel+ subscription (monthly or yearly, on either store). */
    val hasSubscription: Boolean

    suspend fun purchase(activity: Activity, productId: String): PurchaseResult
    /** iOS `restorePurchases(for:)`; null when a restore is already running. */
    suspend fun restore(packId: String? = null): RestoreOutcome?

    /**
     * Reloads the products on sale and the customer info, the latter from RevenueCat's server and
     * not its cache, so an entitlement granted a moment ago (an invite reward) is there on return
     * (iOS `loadProducts`, and `InviteRewardStore.refreshRewards` for the cache).
     * The store screen calls it on appear. Default no-op so test fakes needn't implement it.
     */
    suspend fun refresh() {}

    suspend fun logIn(appUserId: String)
    suspend fun logOut()
    /** Shell calls this once in `AppServices` wiring; store follows sign-in/out (RevenueCat logIn/logOut). */
    fun bind(userId: StateFlow<UUID?>)

    // ---- 1.0.2 (seam S4). Defaults keep fakes and [UnconfiguredStoreGate] compiling;
    // `StoreManager` overrides `ownsPro`, `isThemeUnlocked` and `setStreakThemeLoan`. ---------

    /**
     * iOS `SoundSetup.isLocked(unlocked:)`: a playable sound the viewer can't open until they
     * unlock what it needs. An invalid setup is never "locked" (it is simply unavailable).
     */
    fun isLocked(setup: SoundSetup): Boolean = setup.isValid && !setup.requiredPacks.all { isUnlocked(it) }

    /** True only when the Pro product itself was bought (not Pro access through a subscription). */
    val ownsPro: Boolean get() = false

    /**
     * iOS `isUnlocked(theme:)`: a hand theme is usable when it is free, its pack is unlocked,
     * or the 7-day streak loan covers it. Default: no loans.
     */
    fun isThemeUnlocked(themeId: String, isPremium: Boolean, packId: String?): Boolean =
        !isPremium || (packId != null && isUnlocked(packId))

    /** Discovery hands over the streak reward (iOS `streakThemeLoan`); null clears it. Default: ignored. */
    fun setStreakThemeLoan(loan: StreakThemeLoan?) = Unit
}

/**
 * The "no RevenueCat key" behaviour as a plain fake (handy in other workstreams' tests).
 * The app uses [StoreManager.create], which behaves the same way when the key is blank.
 */
class UnconfiguredStoreGate : StoreGate {
    override val isConfigured: Boolean = false
    override val state: StateFlow<StoreState> = MutableStateFlow(StoreState(entitlementsLoaded = true))
    override fun isUnlocked(packId: String?): Boolean = packId == null
    override val hasProAccess: Boolean = false
    override val hasPlusFeatures: Boolean = false
    override val hasSubscription: Boolean = false
    override suspend fun purchase(activity: Activity, productId: String): PurchaseResult =
        PurchaseResult.Failed(StoreCopy.PURCHASES_UNAVAILABLE)
    override suspend fun restore(packId: String?): RestoreOutcome = RestoreOutcome.FAILED
    override suspend fun logIn(appUserId: String) = Unit
    override suspend fun logOut() = Unit
    override fun bind(userId: StateFlow<UUID?>) = Unit
}
