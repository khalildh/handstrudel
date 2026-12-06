package com.handstrudel.store

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import com.handstrudel.BuildConfig
import com.handstrudel.app.Funnel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What RevenueCat knows about the customer, reduced to plain values so the
 * gating logic is testable without the SDK. Built from `CustomerInfo` by
 * [RevenueCatBackend].
 */
data class CustomerSnapshot(
    /** Entitlement ids whose `isActive` is true. */
    val activeEntitlements: Set<String> = emptySet(),
    val activeSubscriptions: Set<String> = emptySet(),
    /** Every product ever bought, active or not (iOS `allPurchasedProductIdentifiers`). */
    val allPurchasedProductIds: Set<String> = emptySet(),
    val managementUrl: String? = null,
)

/** Thrown by a [PurchasesBackend] when the user cancelled (RevenueCat `purchaseCancelledError`). */
class StoreCancelledException : Exception("cancelled")

/** Thrown by a [PurchasesBackend] when Play reports the payment as pending. */
class StorePendingException : Exception("pending")

/** The RevenueCat surface [StoreManager] needs. [RevenueCatBackend] is the real one; tests fake it. */
interface PurchasesBackend {
    /**
     * The customer's purchases. With [fresh] the answer comes from RevenueCat's server, never
     * from its cache, which can be minutes old (iOS `invalidateCustomerInfoCache()` then
     * `customerInfo()`, used right after an invite reward was granted server-side).
     */
    suspend fun customerInfo(fresh: Boolean = false): CustomerSnapshot
    suspend fun restore(): CustomerSnapshot
    /**
     * Loads products. A subscription is asked for by its subscription id and comes back as one
     * product per base plan (`com.handstrudel.plus` → `com.handstrudel.plus:monthly`, `:yearly`).
     */
    suspend fun products(ids: List<String>): List<StoreProduct>
    /** Buys [productId]; returns the new customer info. Throws [StoreCancelledException] / [StorePendingException]. */
    suspend fun purchase(activity: Activity, productId: String): CustomerSnapshot
    suspend fun logIn(appUserId: String): CustomerSnapshot
    suspend fun logOut(): CustomerSnapshot
    /** Pushes every customer-info change (RevenueCat `UpdatedCustomerInfoListener`). */
    fun setListener(listener: (CustomerSnapshot) -> Unit)
}

/**
 * Debug-only overrides (iOS `--force-locked`, `--uitest-store-state=pro|plus|none` and the demo
 * "everything unlocked" switches). [StoreManager] honours them only in debug builds; set them
 * from `StoreDebugActivity` (src/debug) over adb, so the store and the unlocked states can be
 * seen without a RevenueCat key.
 */
class StoreDebugOverrides {
    /** Entitlements treated as active on top of the real ones. */
    val grantedEntitlements = MutableStateFlow<Set<String>>(emptySet())
    /** Subscription ids treated as active (e.g. `com.handstrudel.plus:monthly`). */
    val grantedSubscriptions = MutableStateFlow<Set<String>>(emptySet())
    /** Product ids treated as bought (e.g. `com.handstrudel.pro`, for "You own Pro"). */
    val grantedPurchases = MutableStateFlow<Set<String>>(emptySet())
    /** Every pack reports locked, whatever is owned. */
    val forceLocked = MutableStateFlow(false)

    fun reset() {
        grantedEntitlements.value = emptySet()
        grantedSubscriptions.value = emptySet()
        grantedPurchases.value = emptySet()
        forceLocked.value = false
    }

    companion object {
        val shared = StoreDebugOverrides()
    }
}

/**
 * RevenueCat-backed [StoreGate]. Port of iOS `Models/StoreManager.swift` (1.0.2): the store
 * sells Pro (one-time) and HandStrudel+ (monthly or yearly), and nothing else.
 *
 * With no backend (blank `REVENUECAT_API_KEY`) it is unconfigured, like iOS when
 * `Purchases.isConfigured` is false: only free content (`packId == null`) unlocks, nothing
 * touches RevenueCat, no products load, a purchase fails with "Purchases are unavailable in this
 * test build." and a restore fails.
 */
class StoreManager(
    private val backend: PurchasesBackend?,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val debug: StoreDebugOverrides? = if (BuildConfig.DEBUG) StoreDebugOverrides.shared else null,
    /** The clock theme loans end on (iOS `ProcessInfo.systemUptime`). */
    private val elapsedRealtimeMs: () -> Long = SystemClock::elapsedRealtime,
) : StoreGate {

    override val isConfigured: Boolean get() = backend != null

    private val _state = MutableStateFlow(StoreState(entitlementsLoaded = backend == null))
    override val state: StateFlow<StoreState> = _state.asStateFlow()

    /** Last customer info from RevenueCat; null until the first fetch (iOS `customerInfo`). */
    @Volatile private var customerInfo: CustomerSnapshot? = null
    private val restoring = AtomicBoolean(false)

    /** iOS `streakThemeLoan`. */
    @Volatile private var themeLoan: StreakThemeLoan? = null
    private var themeLoanEnd: Job? = null

    init {
        if (backend != null) {
            backend.setListener { apply(it) }
            scope.launch { refreshCustomerInfo() }
        }
        if (debug != null) {
            scope.launch {
                combine(debug.grantedEntitlements, debug.grantedSubscriptions, debug.grantedPurchases, debug.forceLocked) { _, _, _, _ -> }
                    .collect { publish() }
            }
        }
    }

    // MARK: - Access checks

    /** Real info merged with debug grants; null when there is neither. */
    private fun effective(): CustomerSnapshot? {
        val real = customerInfo
        val d = debug ?: return real
        if (d.forceLocked.value) return CustomerSnapshot()
        val ents = d.grantedEntitlements.value
        val subs = d.grantedSubscriptions.value
        val bought = d.grantedPurchases.value
        if (ents.isEmpty() && subs.isEmpty() && bought.isEmpty()) return real
        val base = real ?: CustomerSnapshot()
        return base.copy(
            activeEntitlements = base.activeEntitlements + ents,
            activeSubscriptions = base.activeSubscriptions + subs,
            allPurchasedProductIds = base.allPurchasedProductIds + bought,
        )
    }

    /** iOS `isUnlocked(_ packId:)`. */
    override fun isUnlocked(packId: String?): Boolean {
        if (packId == null) return true
        val info = effective() ?: return false
        return when (Entitlements.offer(packId)) {
            StoreOffer.PLUS -> info.hasPlusFeatures
            StoreOffer.PRO -> {
                if (info.hasProAccess) return true
                // People who bought one of the old packs keep that pack, and only that pack.
                val entitlement = Entitlements.legacyPackEntitlement(packId) ?: return false
                entitlement in info.activeEntitlements
            }
        }
    }

    /** iOS `isUnlocked(_ offer:)`. */
    fun isOfferUnlocked(offer: StoreOffer): Boolean = when (offer) {
        StoreOffer.PRO -> hasProAccess
        StoreOffer.PLUS -> hasPlusFeatures
    }

    /** True when the user owns Pro music content (via Pro one-time or a Plus subscription). */
    override val hasProAccess: Boolean get() = effective()?.hasProAccess == true

    /**
     * True when the user has Plus-only features (camera filters, hand themes).
     * Only Plus subscriptions grant this; Pro one-time does not.
     */
    override val hasPlusFeatures: Boolean get() = effective()?.hasPlusFeatures == true

    /**
     * True when the user has an active recurring subscription (monthly or yearly).
     * Does not include the one-time Pro purchase; [hasProAccess] covers both.
     */
    override val hasSubscription: Boolean get() = effective()?.hasSubscription == true

    /** Bought the one-time Pro unlock (as opposed to getting Pro through HandStrudel+). */
    override val ownsPro: Boolean get() = effective()?.allPurchasedProductIds?.contains(ProductIds.PRO) == true

    /** iOS `isUnlocked(theme:)`. */
    override fun isThemeUnlocked(themeId: String, isPremium: Boolean, packId: String?): Boolean {
        if (!isPremium) return true
        if (packId != null && isUnlocked(packId)) return true
        return themeLoan?.isActive(themeId, elapsedRealtimeMs()) == true
    }

    /**
     * iOS `streakThemeLoan = loan`. The loan is published in [state], and [state] changes again
     * when it runs out, so a screen that collects the state re-locks the theme by itself.
     */
    override fun setStreakThemeLoan(loan: StreakThemeLoan?) {
        themeLoan = loan
        themeLoanEnd?.cancel()
        themeLoanEnd = null
        publish()
        if (loan == null) return
        themeLoanEnd = scope.launch {
            // `delay` pauses while the device sleeps; the monotonic clock does not, so re-check.
            while (true) {
                val remaining = loan.expiresAtElapsedMs - elapsedRealtimeMs()
                if (remaining <= 0) break
                delay(remaining)
            }
            if (themeLoan === loan) {
                themeLoan = null
                publish()
            }
        }
    }

    // MARK: - Load

    /**
     * iOS `loadProducts`, plus what iOS `InviteRewardStore.refreshRewards` does to RevenueCat:
     * the customer info is asked from the server, not from RevenueCat's cache, so an entitlement
     * granted a moment ago (an invite reward) is there when this returns. Offline, the last known
     * info stays.
     *
     * The products and the customer info are two round trips (Google Play, RevenueCat's server)
     * and neither waits for the other: the prices show, and the buy buttons enable, as soon as
     * Play answers (iOS asks for the products first).
     */
    override suspend fun refresh() {
        val backend = backend ?: run {
            // iOS: `guard Purchases.isConfigured else { products = []; return }`.
            _state.update { it.copy(products = emptyList(), lastError = null) }
            return
        }
        // How an earlier purchase ended shouldn't greet the next visit.
        _state.update { it.copy(isLoading = true, lastError = null, isPurchasePending = false) }
        try {
            // Returns once both are done.
            coroutineScope {
                launch { refreshCustomerInfo(fresh = true) }
                // Fetch everything on sale directly: the Pro button needs the one-time product too.
                val products = try {
                    backend.products(ProductIds.playFetchIds)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                _state.update { it.copy(products = products) }
            }
        } finally {
            _state.update { it.copy(isLoading = false) }
        }
    }

    private suspend fun refreshCustomerInfo(fresh: Boolean = false) {
        val backend = backend ?: return
        try {
            apply(backend.customerInfo(fresh))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline etc.: keep what we had (iOS logs and moves on).
        }
    }

    // MARK: - Purchase

    /**
     * iOS `purchase(productId:)`: fetches the product on demand if it hasn't been loaded yet
     * (instead of failing silently), then buys it. `purchase_started` is recorded once there is
     * a product to buy and `purchase_completed` when the purchase finished and was not cancelled.
     *
     * The screen that asked may be gone when the purchase ends, and what it would have shown
     * with it. So the purchase is also in [state] from start to end, for whichever store screen
     * is showing by then: [StoreState.purchasingProductId] while it runs, then
     * [StoreState.lastError] if it failed or [StoreState.isPurchasePending] if Google Play is
     * waiting for the payment.
     */
    override suspend fun purchase(activity: Activity, productId: String): PurchaseResult {
        val backend = backend ?: return failed(StoreCopy.PURCHASES_UNAVAILABLE)
        // Google Play's sheet covers the app and the screen that asked may go away meanwhile (the
        // activity is recreated, or the store closes itself as soon as the item unlocks). A
        // purchase that was started is followed to its end whatever happens to the caller.
        return withContext(NonCancellable) { buy(backend, activity, productId) }
    }

    private suspend fun buy(backend: PurchasesBackend, activity: Activity, productId: String): PurchaseResult {
        _state.update { it.copy(purchasingProductId = productId, lastError = null, isPurchasePending = false) }
        return try {
            if (!isLoaded(productId) && !loadOnDemand(backend, productId)) {
                return failed(StoreCopy.productUnavailable(productId))
            }
            Funnel.purchaseStarted(productId)
            apply(backend.purchase(activity, productId))
            Funnel.purchaseCompleted(productId)
            PurchaseResult.Success
        } catch (e: StoreCancelledException) {
            PurchaseResult.Cancelled
        } catch (e: StorePendingException) {
            _state.update { it.copy(isPurchasePending = true) }
            PurchaseResult.Pending
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e.message?.takeIf { it.isNotBlank() } ?: "Purchase failed. Please try again.")
        } finally {
            _state.update { it.copy(purchasingProductId = null) }
        }
    }

    private fun failed(message: String): PurchaseResult.Failed {
        _state.update { it.copy(lastError = message) }
        return PurchaseResult.Failed(message)
    }

    private fun isLoaded(productId: String): Boolean = _state.value.products.any { it.id == productId }

    /** Fetches [productId] from the store and adds it to the loaded products for later lookups. */
    private suspend fun loadOnDemand(backend: PurchasesBackend, productId: String): Boolean {
        val fetched = try {
            backend.products(listOf(ProductIds.fetchId(productId)))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        if (fetched.none { it.id == productId }) return false
        _state.update { state ->
            val known = state.products.map { it.id }.toSet()
            state.copy(products = state.products + fetched.filter { it.id !in known })
        }
        return true
    }

    // MARK: - Restore

    /** iOS `restorePurchases(for:)`. Null means another restore is already running. */
    override suspend fun restore(packId: String?): RestoreOutcome? {
        val backend = backend ?: return RestoreOutcome.FAILED
        if (!restoring.compareAndSet(false, true)) return null
        _state.update { it.copy(isRestoring = true) }
        try {
            val info = backend.restore()
            apply(info)
            if (packId != null && isUnlocked(packId)) return RestoreOutcome.ACCESS_AVAILABLE
            // Purchase history can include expired subscriptions. Only active access counts.
            val hasActivePurchase = hasSubscription || info.activeEntitlements.any {
                Entitlements.legacyProductId(it) != null || it == Entitlements.PLUS_FEATURES
            }
            if (!hasActivePurchase) return RestoreOutcome.NO_ACTIVE_PURCHASES
            return if (packId == null) RestoreOutcome.ACCESS_AVAILABLE else RestoreOutcome.REQUESTED_ITEM_UNAVAILABLE
        } catch (e: StoreCancelledException) {
            return RestoreOutcome.CANCELLED
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return RestoreOutcome.FAILED
        } finally {
            restoring.set(false)
            _state.update { it.copy(isRestoring = false) }
        }
    }

    // MARK: - Account binding

    /** RevenueCat `logIn`. [appUserId] is the Supabase user id, uppercase like iOS `uuidString`. */
    override suspend fun logIn(appUserId: String) {
        val backend = backend ?: return
        try {
            apply(backend.logIn(appUserId))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // iOS: `try?` — purchases stay on the current RevenueCat user.
        }
    }

    override suspend fun logOut() {
        val backend = backend ?: return
        try {
            apply(backend.logOut())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /**
     * Follows sign-in: a new signed-in user → `logIn(UUID uppercase)` (iOS
     * `Purchases.logIn(session.user.id.uuidString)`), signing out → `logOut()`.
     * Launching signed-out does nothing (stays on the anonymous RevenueCat user).
     */
    override fun bind(userId: StateFlow<UUID?>) {
        if (backend == null) return
        scope.launch {
            var last: UUID? = null
            userId.collect { id ->
                when {
                    id != null && id != last -> logIn(appUserId(id))
                    id == null && last != null -> logOut()
                }
                last = id
            }
        }
    }

    // MARK: - Apply

    private fun apply(info: CustomerSnapshot) {
        customerInfo = info
        publish()
    }

    /** Recomputes the published state from the effective customer info. */
    private fun publish() {
        val info = effective()
        // Map active entitlements back to legacy product ids, plus every raw product id (iOS `purchasedIds`).
        val ids = buildSet {
            info?.activeEntitlements?.forEach { ent -> Entitlements.legacyProductId(ent)?.let(::add) }
            info?.allPurchasedProductIds?.let(::addAll)
        }
        _state.update {
            it.copy(
                activeEntitlements = info?.activeEntitlements.orEmpty(),
                activeSubscriptions = info?.activeSubscriptions.orEmpty(),
                purchasedIds = ids,
                managementUrl = info?.managementUrl,
                streakThemeLoan = themeLoan,
                // The real customer info, not a debug grant: a grant says nothing about what was loaded.
                entitlementsLoaded = backend == null || customerInfo != null,
            )
        }
    }

    companion object {
        /**
         * RevenueCat app user id for a Supabase user: the UUID uppercased, as iOS `UUID.uuidString`.
         * Invite rewards grant promotional `plus_features` and `pro` to this id server-side.
         */
        fun appUserId(userId: UUID): String = userId.toString().uppercase()

        @Volatile private var instance: StoreManager? = null

        /**
         * The process-wide store. Configures RevenueCat only when
         * `BuildConfig.REVENUECAT_API_KEY` is non-blank; otherwise returns an
         * unconfigured manager (everything paid stays locked).
         */
        fun create(context: Context, apiKey: String = BuildConfig.REVENUECAT_API_KEY): StoreManager =
            instance ?: synchronized(this) {
                instance ?: StoreManager(
                    backend = apiKey.takeIf { it.isNotBlank() }?.let { RevenueCatBackend.configure(context.applicationContext, it) },
                ).also { instance = it }
            }
    }
}

// The 1.0.2 access rules (iOS `hasSubscription`, `hasPlusFeatures`, `hasProAccess`), on plain values.

/** An active subscription is HandStrudel+ (Play's product or base plans, or the App Store's two products). */
internal val CustomerSnapshot.hasSubscription: Boolean
    get() = activeSubscriptions.any(ProductIds::isPlusSubscription)

/** The `plus_features` entitlement (a subscription, or an invite reward), or an active subscription. */
internal val CustomerSnapshot.hasPlusFeatures: Boolean
    get() = Entitlements.PLUS_FEATURES in activeEntitlements || hasSubscription

/** HandStrudel+ includes everything in Pro, whatever the dashboard maps. */
internal val CustomerSnapshot.hasProAccess: Boolean
    get() = Entitlements.PRO in activeEntitlements || hasPlusFeatures
