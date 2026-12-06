package com.handstrudel.ui.store

import com.handstrudel.remote.RemoteValues
import com.handstrudel.store.Entitlements
import com.handstrudel.store.LockedSoundOffer
import com.handstrudel.store.ProductIds
import com.handstrudel.store.PurchaseResult
import com.handstrudel.store.StoreGate
import com.handstrudel.store.StoreOffer
import com.handstrudel.store.StorePeriod
import com.handstrudel.store.StoreProduct
import com.handstrudel.store.StoreState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

// The store screen's rules as plain functions (iOS `Views/StoreView.swift` and
// `Views/PaywallOverlay.swift`), so they are unit-tested without Compose. The composables in
// `StoreScreen.kt` only lay out what these return.

/**
 * How the store was opened (iOS `StoreView`'s `highlight`, `headline`, `detail`, `unlocks`).
 * [unlocks] is a pack or product id: the screen closes itself as soon as that becomes unlocked.
 */
data class StorePresentation(
    val highlight: StoreOffer? = null,
    val headline: String = DEFAULT_HEADLINE,
    val detail: String = DEFAULT_DETAIL,
    val unlocks: String? = null,
) {
    companion object {
        const val DEFAULT_HEADLINE = "Play every sound"
        const val DEFAULT_DETAIL = "Own all the music once with Pro, or get it all with HandStrudel+."
        const val PRO_PAYWALL_TITLE = "Unlock every sound"
        const val PRO_PAYWALL_DETAIL = "Every instrument, scale, and chord progression is yours with Pro."

        /** iOS `proPaywall(title:detail:)`: the store opened from a locked music item. */
        fun proPaywall(title: String = PRO_PAYWALL_TITLE, detail: String = PRO_PAYWALL_DETAIL) =
            StorePresentation(StoreOffer.PRO, title, detail, unlocks = ProductIds.PRO)

        /**
         * The unlock screen of a posted sound (iOS `ContentView`:
         * `proPaywall(storeManager:title: offer.title, detail: offer.detail)`).
         */
        fun lockedSound(offer: LockedSoundOffer) = proPaywall(offer.title, offer.detail)

        /** iOS `upgradeSheet(packId:)`: the store opened from any locked item, featuring the plan that unlocks it. */
        fun upgrade(packId: String) = when (Entitlements.offer(packId)) {
            StoreOffer.PLUS -> StorePresentation(
                StoreOffer.PLUS, "Make it look like you",
                "Premium camera filters and hand themes come with HandStrudel+, along with everything in Pro.",
                unlocks = packId,
            )
            StoreOffer.PRO -> StorePresentation(
                StoreOffer.PRO, "Unlock every sound",
                "This is part of Pro: every instrument, scale, progression, preset and drum pack.",
                unlocks = packId,
            )
        }
    }
}

/** iOS `isTargetUnlocked`: the locked item that opened the store is now playable. Never true for the plain store. */
fun StorePresentation.isTargetUnlocked(store: StoreGate): Boolean = unlocks?.let(store::isUnlocked) ?: false

/**
 * iOS `.onChange(of: isTargetUnlocked) { unlocked in if unlocked { dismiss() } }`: the store
 * closes itself when the item it was opened for goes from locked to unlocked while it is open (a
 * purchase, a restore, an invite reward). Opened for something that is already unlocked, it
 * stays open.
 */
class UnlockWatch(private var wasUnlocked: Boolean) {
    /** Takes the current answer; true when it just turned from locked to unlocked. */
    fun turnedUnlocked(isUnlocked: Boolean): Boolean {
        val turned = isUnlocked && !wasUnlocked
        wasUnlocked = isUnlocked
        return turned
    }
}

/**
 * The product whose purchase is running, for the spinner on its button and for disabling every
 * buy button (iOS `purchasing`): what the manager has in flight, whoever started it, else what
 * was just tapped on this screen.
 */
fun purchaseInFlight(published: String?, tappedHere: String?): String? = published ?: tappedHere

/**
 * How purchases end, for a store screen to show: [PurchaseResult.Failed] for the alert and
 * [PurchaseResult.Pending] for the notice, read from what the manager publishes
 * ([StoreState.lastError], [StoreState.isPurchasePending]).
 *
 * A purchase is followed to its end whatever happens to the screen that started it
 * (`StoreManager.purchase`), so the screen that is showing when it ends may not be the one that
 * asked: the store was closed and opened again meanwhile, or the activity was recreated under
 * Google Play's sheet. The call's result goes to the screen that is gone; the one that is
 * showing gets it from here.
 *
 * What the state already says when watching starts is skipped: a purchase that ended before this
 * visit is not news (on iOS the alert belongs to the sheet that was up).
 */
fun Flow<StoreState>.purchaseEndings(): Flow<PurchaseResult> = flow {
    var before: StoreState? = null
    collect { now ->
        val was = before
        before = now
        if (was == null) return@collect
        val error = now.lastError
        if (error != null && error != was.lastError) emit(PurchaseResult.Failed(error))
        if (now.isPurchasePending && !was.isPurchasePending) emit(PurchaseResult.Pending)
    }
}

/** The two HandStrudel+ plans (iOS `StoreView.Plan`). */
enum class StorePlan(val productId: String, val title: String, val tag: String) {
    MONTHLY(ProductIds.PLUS_MONTHLY, "Monthly", "store-plan-monthly"),
    YEARLY(ProductIds.PLUS_YEARLY, "Yearly", "store-plan-yearly"),
}

/** Lead with what the player came for, or the plan they're on. */
fun storeCardOrder(highlight: StoreOffer?, hasSubscription: Boolean): List<StoreOffer> =
    if (highlight == StoreOffer.PLUS || (highlight == null && hasSubscription)) {
        listOf(StoreOffer.PLUS, StoreOffer.PRO)
    } else {
        listOf(StoreOffer.PRO, StoreOffer.PLUS)
    }

/** The featured card gets the accent edge and glow: Pro only when it is the highlight, Plus otherwise. */
fun isCardFeatured(card: StoreOffer, highlight: StoreOffer?): Boolean = when (card) {
    StoreOffer.PRO -> highlight == StoreOffer.PRO
    StoreOffer.PLUS -> highlight != StoreOffer.PRO
}

/** What the Pro card says below its features. */
enum class ProCardState {
    /** `You own Pro`. */
    OWNED,
    /** `Included with HandStrudel+`, with the secondary button `Own it forever`. */
    INCLUDED,
    /** The main button `Unlock Pro`. */
    AVAILABLE,
}

fun proCardState(ownsPro: Boolean, hasProAccess: Boolean): ProCardState = when {
    ownsPro -> ProCardState.OWNED
    hasProAccess -> ProCardState.INCLUDED
    else -> ProCardState.AVAILABLE
}

// 1.0.3 (#114, owner remote): the Pro card's title, bullets and note are remote copy
// (`store.pro_title`, `store.pro_features`, `store.pro_note`; iOS `StoreView.proCard`). The
// defaults are the 1.0.2 card. The "One-time" tag, prices and buttons never come from remote
// config.

/** The icon of a Pro bullet, by position (iOS `proFeatureIcons(count:)`). */
enum class ProFeatureIcon {
    /** `pianokeys`. */
    PIANO_KEYS,
    /** `music.quarternote.3`. */
    QUARTER_NOTE_TRIPLET,
    /** `arrow.triangle.2.circlepath`. */
    CIRCULAR_ARROWS,
    /** `square.stack.3d.up`. */
    SQUARE_STACK,
    /** `checkmark`: bullets 5 and 6, which only remote copy can add. */
    CHECKMARK,
}

data class ProCardCopy(val title: String, val features: List<Pair<ProFeatureIcon, String>>, val note: String?)

private val PRO_FEATURE_ICONS = listOf(
    ProFeatureIcon.PIANO_KEYS, ProFeatureIcon.QUARTER_NOTE_TRIPLET, ProFeatureIcon.CIRCULAR_ARROWS, ProFeatureIcon.SQUARE_STACK,
)

fun proCardCopy(values: RemoteValues): ProCardCopy = ProCardCopy(
    title = values.proTitle,
    features = values.proFeatures.mapIndexed { index, text -> (PRO_FEATURE_ICONS.getOrNull(index) ?: ProFeatureIcon.CHECKMARK) to text },
    note = values.proNote,
)

/** `Unlock Pro` is the filled button unless the store was opened for HandStrudel+. */
fun isProButtonProminent(highlight: StoreOffer?): Boolean = highlight != StoreOffer.PLUS

/** `Subscribe` is the filled button unless the store was opened for Pro by someone without it. */
fun isSubscribeProminent(highlight: StoreOffer?, hasProAccess: Boolean): Boolean =
    highlight != StoreOffer.PRO || hasProAccess

/** `/yr`, `/mo`, `/wk`, `/day`; nothing for a one-time product. */
fun periodSuffix(period: StorePeriod?): String = when (period?.unit) {
    StorePeriod.Unit.YEAR -> "/yr"
    StorePeriod.Unit.MONTH -> "/mo"
    StorePeriod.Unit.WEEK -> "/wk"
    StorePeriod.Unit.DAY -> "/day"
    null -> ""
}

/** `$29.99/yr`; null while the product has not loaded. */
fun priceWithPeriod(product: StoreProduct?): String? = product?.let { it.displayPrice + periodSuffix(it.period) }

/** The big line of a plan tile. */
fun planPriceText(product: StoreProduct?): String = priceWithPeriod(product) ?: MISSING_PRICE

/** The small line of a plan tile: the yearly plan's price per month, or `Billed monthly`. */
fun planCaption(plan: StorePlan, product: StoreProduct?, locale: Locale = Locale.getDefault()): String = when (plan) {
    // A blank keeps the tile's height when the price per month is unknown, like iOS.
    StorePlan.YEARLY -> product?.let { pricePerMonth(it, locale) }?.let { "$it/mo" } ?: " "
    StorePlan.MONTHLY -> "Billed monthly"
}

/**
 * RevenueCat iOS `localizedPricePerMonth`: the price divided by the period's length in months,
 * rounded down to the currency's smallest unit (so twelve of them never exceed the year), in the
 * product's currency.
 */
fun pricePerMonth(product: StoreProduct, locale: Locale = Locale.getDefault()): String? {
    val period = product.period ?: return null
    if (product.priceMicros <= 0 || period.value <= 0) return null
    val currency = runCatching { Currency.getInstance(product.currencyCode) }.getOrNull() ?: return null
    val value = BigDecimal(period.value)
    val months = when (period.unit) {
        StorePeriod.Unit.YEAR -> value * BigDecimal(12)
        StorePeriod.Unit.MONTH -> value
        StorePeriod.Unit.WEEK -> value.divide(WEEKS_PER_MONTH, MathContext.DECIMAL64)
        StorePeriod.Unit.DAY -> value.divide(DAYS_PER_MONTH, MathContext.DECIMAL64)
    }
    // Cents for most currencies, none for the yen: `setCurrency` alone keeps the locale's digits.
    val digits = currency.defaultFractionDigits.coerceAtLeast(0)
    val perMonth = BigDecimal(product.priceMicros).movePointLeft(6).divide(months, digits, RoundingMode.DOWN)
    val format = NumberFormat.getCurrencyInstance(locale)
    format.currency = currency
    format.minimumFractionDigits = digits
    format.maximumFractionDigits = digits
    return format.format(perMonth)
}

/**
 * `Save 44%` when a year costs less than twelve months: the floor of the saving against
 * 12 × monthly, shown only from 5 % up.
 */
fun savingsBadge(monthly: StoreProduct?, yearly: StoreProduct?): String? {
    if (monthly == null || yearly == null || monthly.priceMicros <= 0 || yearly.priceMicros <= 0) return null
    val full = monthly.priceMicros * 12
    val percent = Math.floorDiv((full - yearly.priceMicros) * 100, full)
    return if (percent >= 5) "Save $percent%" else null
}

/** `Try 1 week free`, `Try 3 days free`, …; null without a free trial. Whole weeks of days read as weeks. */
fun trialText(trial: StorePeriod?): String? {
    if (trial == null || trial.value <= 0) return null
    val (count, unit) = when (trial.unit) {
        StorePeriod.Unit.DAY -> if (trial.value % 7 == 0) trial.value / 7 to "week" else trial.value to "day"
        StorePeriod.Unit.WEEK -> trial.value to "week"
        StorePeriod.Unit.MONTH -> trial.value to "month"
        StorePeriod.Unit.YEAR -> trial.value to "year"
    }
    return "Try $count $unit${if (count == 1) "" else "s"} free"
}

/** The subscribe button's title: the selected plan's free trial, or `Subscribe`. */
fun subscribeTitle(selected: StoreProduct?): String = trialText(selected?.freeTrial) ?: "Subscribe"

/** A button's full text: `Unlock Pro · $9.99`, `Try 1 week free · $29.99/yr`, or just the title without a price. */
fun buttonText(title: String, price: String?): String = listOfNotNull(title, price).joinToString(" · ")

/**
 * Where `Manage subscription` goes: Google Play's page for the HandStrudel+ subscription. A
 * member who subscribed on another store (an App Store subscriber signed in here) has nothing
 * to manage on Play, so they go to the page RevenueCat names for that store instead.
 */
fun manageSubscriptionUrl(managementUrl: String?): String =
    managementUrl?.takeIf { it.startsWith("https://") && "play.google.com" !in it } ?: PLAY_SUBSCRIPTION_URL

/** Shown where a price would be while the product has not loaded. */
const val MISSING_PRICE = "—"

internal const val PLAY_SUBSCRIPTION_URL =
    "https://play.google.com/store/account/subscriptions?sku=com.handstrudel.plus&package=com.handstrudel.app"
internal const val PRIVACY_URL = "https://handstrudel.com/privacy"
/** iOS links Apple's standard EULA; Android links our own terms (docs/android-parity.md 1.8). */
internal const val TERMS_URL = "https://handstrudel.com/terms"

// RevenueCat iOS `SubscriptionPeriod.unitsPerMonth`.
private val DAYS_PER_MONTH = BigDecimal(30)
private val WEEKS_PER_MONTH = BigDecimal(365).divide(BigDecimal(7 * 12), MathContext.DECIMAL64)
