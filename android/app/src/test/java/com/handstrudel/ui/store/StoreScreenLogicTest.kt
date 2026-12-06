package com.handstrudel.ui.store

import com.handstrudel.store.ProductIds
import com.handstrudel.store.StoreOffer
import com.handstrudel.store.StorePeriod
import com.handstrudel.store.StoreProduct
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** The store screen's rules (iOS `Views/StoreView.swift`, `Views/PaywallOverlay.swift`) without Compose. */
class StoreScreenLogicTest {

    private fun sub(id: String, price: String, micros: Long, period: StorePeriod?, trial: StorePeriod? = null, currency: String = "USD") =
        StoreProduct(id, "HandStrudel+", "", price, isSubscription = true, priceMicros = micros, currencyCode = currency, period = period, freeTrial = trial)

    private val month = StorePeriod(1, StorePeriod.Unit.MONTH)
    private val year = StorePeriod(1, StorePeriod.Unit.YEAR)
    private val monthly = sub(ProductIds.PLUS_MONTHLY, "$4.99", 4_990_000, month)
    private val yearly = sub(ProductIds.PLUS_YEARLY, "$29.99", 29_990_000, year)
    private val pro = StoreProduct(ProductIds.PRO, "Pro", "", "$9.99", isSubscription = false, priceMicros = 9_990_000, currencyCode = "USD")

    // Card order and emphasis

    @Test fun proLeadsUnlessTheVisitIsAboutPlus() {
        val proFirst = listOf(StoreOffer.PRO, StoreOffer.PLUS)
        val plusFirst = listOf(StoreOffer.PLUS, StoreOffer.PRO)
        assertEquals(proFirst, storeCardOrder(highlight = null, hasSubscription = false))
        assertEquals(proFirst, storeCardOrder(StoreOffer.PRO, hasSubscription = false))
        assertEquals(plusFirst, storeCardOrder(StoreOffer.PLUS, hasSubscription = false))
        // A member opening the plain store sees their plan first.
        assertEquals(plusFirst, storeCardOrder(highlight = null, hasSubscription = true))
        // But a member sent here for a music item still gets Pro first.
        assertEquals(proFirst, storeCardOrder(StoreOffer.PRO, hasSubscription = true))
        assertEquals(plusFirst, storeCardOrder(StoreOffer.PLUS, hasSubscription = true))
    }

    @Test fun exactlyOneCardIsFeatured() {
        for (highlight in listOf(null, StoreOffer.PRO, StoreOffer.PLUS)) {
            val featured = StoreOffer.entries.filter { isCardFeatured(it, highlight) }
            assertEquals("$highlight", 1, featured.size)
        }
        assertTrue(isCardFeatured(StoreOffer.PLUS, null))
        assertTrue(isCardFeatured(StoreOffer.PLUS, StoreOffer.PLUS))
        assertTrue(isCardFeatured(StoreOffer.PRO, StoreOffer.PRO))
    }

    @Test fun proCardState_ownedBeatsIncludedBeatsAvailable() {
        assertEquals(ProCardState.AVAILABLE, proCardState(ownsPro = false, hasProAccess = false))
        assertEquals(ProCardState.INCLUDED, proCardState(ownsPro = false, hasProAccess = true))
        assertEquals(ProCardState.OWNED, proCardState(ownsPro = true, hasProAccess = true))
        // Bought once, entitlement gone for now (a refund in flight): still shown as owned, like iOS.
        assertEquals(ProCardState.OWNED, proCardState(ownsPro = true, hasProAccess = false))
    }

    @Test fun theFilledButtonFollowsTheVisit() {
        assertTrue(isProButtonProminent(null))
        assertTrue(isProButtonProminent(StoreOffer.PRO))
        assertFalse(isProButtonProminent(StoreOffer.PLUS))

        assertTrue(isSubscribeProminent(null, hasProAccess = false))
        assertTrue(isSubscribeProminent(StoreOffer.PLUS, hasProAccess = false))
        assertFalse(isSubscribeProminent(StoreOffer.PRO, hasProAccess = false))
        // A Pro owner has nothing left to buy but the subscription.
        assertTrue(isSubscribeProminent(StoreOffer.PRO, hasProAccess = true))
    }

    // Prices

    @Test fun periodSuffixes() {
        assertEquals("/yr", periodSuffix(year))
        assertEquals("/mo", periodSuffix(month))
        assertEquals("/wk", periodSuffix(StorePeriod(1, StorePeriod.Unit.WEEK)))
        assertEquals("/day", periodSuffix(StorePeriod(3, StorePeriod.Unit.DAY)))
        assertEquals("", periodSuffix(null))
    }

    @Test fun planPrices() {
        assertEquals("$29.99/yr", priceWithPeriod(yearly))
        assertEquals("$4.99/mo", priceWithPeriod(monthly))
        assertEquals("$9.99", priceWithPeriod(pro))
        assertNull(priceWithPeriod(null))
        assertEquals("$29.99/yr", planPriceText(yearly))
    }

    @Test fun aMissingPriceIsADash() {
        assertEquals("—", planPriceText(null))
        assertEquals("—", MISSING_PRICE)
    }

    @Test fun theYearlyTileShowsItsPricePerMonth() {
        assertEquals("$2.49/mo", planCaption(StorePlan.YEARLY, yearly, Locale.US))
        assertEquals("Billed monthly", planCaption(StorePlan.MONTHLY, monthly, Locale.US))
        assertEquals("Billed monthly", planCaption(StorePlan.MONTHLY, null, Locale.US))
        // A blank keeps the tile's height while the price is unknown.
        assertEquals(" ", planCaption(StorePlan.YEARLY, null, Locale.US))
        assertEquals(" ", planCaption(StorePlan.YEARLY, yearly.copy(priceMicros = 0), Locale.US))
    }

    @Test fun pricePerMonth_roundsDownSoTwelveNeverExceedTheYear() {
        assertEquals("$2.49", pricePerMonth(yearly, Locale.US)) // 29.99 / 12 = 2.4991…
        assertEquals("$3.33", pricePerMonth(sub("y", "$39.99", 39_990_000, year), Locale.US)) // 3.3325
        assertEquals("$1.99", pricePerMonth(sub("y", "$23.99", 23_990_000, year), Locale.US)) // 1.9991…
        assertEquals("$4.99", pricePerMonth(monthly, Locale.US))
        assertEquals("$5.00", pricePerMonth(sub("q", "$15.00", 15_000_000, StorePeriod(3, StorePeriod.Unit.MONTH)), Locale.US))
        assertEquals("$2.50", pricePerMonth(sub("y2", "$60.00", 60_000_000, StorePeriod(2, StorePeriod.Unit.YEAR)), Locale.US))
    }

    @Test fun pricePerMonth_forShortPeriods() {
        // A month is 30 days, or 365 / 84 weeks (RevenueCat iOS).
        assertEquals("$30.00", pricePerMonth(sub("d", "$1.00", 1_000_000, StorePeriod(1, StorePeriod.Unit.DAY)), Locale.US))
        assertEquals("$4.34", pricePerMonth(sub("w", "$1.00", 1_000_000, StorePeriod(1, StorePeriod.Unit.WEEK)), Locale.US))
    }

    @Test fun pricePerMonth_usesTheProductsCurrency() {
        val euro = sub("y", "29,99 €", 29_990_000, year, currency = "EUR")
        assertEquals("€2.49", pricePerMonth(euro, Locale.US))
        // No cents for the yen: 3,100 / 12 = 258.33… reads 258.
        val yen = sub("y", "¥3,100", 3_100_000_000, year, currency = "JPY")
        val perMonth = pricePerMonth(yen, Locale.US)!!
        assertTrue(perMonth, perMonth.endsWith("258"))
    }

    @Test fun pricePerMonth_isUnknownWithoutAPriceAPeriodOrACurrency() {
        assertNull(pricePerMonth(pro, Locale.US))
        assertNull(pricePerMonth(yearly.copy(priceMicros = 0), Locale.US))
        assertNull(pricePerMonth(yearly.copy(currencyCode = ""), Locale.US))
        assertNull(pricePerMonth(yearly.copy(currencyCode = "not a currency"), Locale.US))
        assertNull(pricePerMonth(yearly.copy(period = StorePeriod(0, StorePeriod.Unit.YEAR)), Locale.US))
    }

    // Save N%

    @Test fun savings_isTheFloorAgainstTwelveMonths() {
        // 12 × 4.99 = 59.88; 29.99 saves 49.916… %.
        assertEquals("Save 49%", savingsBadge(monthly, yearly))
        // 12 × 4.99 = 59.88; 33.53 saves 44.004… %.
        assertEquals("Save 44%", savingsBadge(monthly, sub("y", "$33.53", 33_530_000, year)))
        // Exactly half.
        assertEquals("Save 50%", savingsBadge(sub("m", "$5.00", 5_000_000, month), sub("y", "$30.00", 30_000_000, year)))
    }

    @Test fun savings_isHiddenUnderFivePercent() {
        val m = sub("m", "$1.00", 1_000_000, month)
        assertEquals("Save 5%", savingsBadge(m, sub("y", "$11.40", 11_400_000, year)))
        assertNull(savingsBadge(m, sub("y", "$11.41", 11_410_000, year))) // 4.91… %
        assertNull(savingsBadge(m, sub("y", "$12.00", 12_000_000, year))) // no saving
        assertNull(savingsBadge(m, sub("y", "$15.00", 15_000_000, year))) // a year costs more
    }

    @Test fun savings_needsBothPrices() {
        assertNull(savingsBadge(null, yearly))
        assertNull(savingsBadge(monthly, null))
        assertNull(savingsBadge(null, null))
        assertNull(savingsBadge(monthly.copy(priceMicros = 0), yearly))
        assertNull(savingsBadge(monthly, yearly.copy(priceMicros = 0)))
    }

    // Free trial

    @Test fun trialWording_singularAndPlural() {
        assertEquals("Try 1 week free", trialText(StorePeriod(1, StorePeriod.Unit.WEEK)))
        assertEquals("Try 2 weeks free", trialText(StorePeriod(2, StorePeriod.Unit.WEEK)))
        assertEquals("Try 1 day free", trialText(StorePeriod(1, StorePeriod.Unit.DAY)))
        assertEquals("Try 3 days free", trialText(StorePeriod(3, StorePeriod.Unit.DAY)))
        assertEquals("Try 1 month free", trialText(StorePeriod(1, StorePeriod.Unit.MONTH)))
        assertEquals("Try 2 months free", trialText(StorePeriod(2, StorePeriod.Unit.MONTH)))
        assertEquals("Try 1 year free", trialText(StorePeriod(1, StorePeriod.Unit.YEAR)))
        assertEquals("Try 2 years free", trialText(StorePeriod(2, StorePeriod.Unit.YEAR)))
    }

    @Test fun trialWording_wholeWeeksOfDaysReadAsWeeks() {
        // Google Play gives a one-week trial as P1W or P7D.
        assertEquals("Try 1 week free", trialText(StorePeriod(7, StorePeriod.Unit.DAY)))
        assertEquals("Try 2 weeks free", trialText(StorePeriod(14, StorePeriod.Unit.DAY)))
        assertEquals("Try 10 days free", trialText(StorePeriod(10, StorePeriod.Unit.DAY)))
    }

    @Test fun noTrial_noTrialText() {
        assertNull(trialText(null))
        assertNull(trialText(StorePeriod(0, StorePeriod.Unit.WEEK)))
    }

    @Test fun theSubscribeButtonLeadsWithTheTrial() {
        val withTrial = yearly.copy(freeTrial = StorePeriod(1, StorePeriod.Unit.WEEK))
        assertEquals("Subscribe", subscribeTitle(yearly))
        assertEquals("Subscribe", subscribeTitle(null))
        assertEquals("Try 1 week free", subscribeTitle(withTrial))
        assertEquals("Try 1 week free · $29.99/yr", buttonText(subscribeTitle(withTrial), priceWithPeriod(withTrial)))
        assertEquals("Subscribe · $4.99/mo", buttonText(subscribeTitle(monthly), priceWithPeriod(monthly)))
    }

    @Test fun buttonText_joinsTitleAndPrice() {
        assertEquals("Unlock Pro · $9.99", buttonText("Unlock Pro", "$9.99"))
        assertEquals("Own it forever · $9.99", buttonText("Own it forever", "$9.99"))
        // Without a loaded product there is only the title (and the button is disabled).
        assertEquals("Unlock Pro", buttonText("Unlock Pro", null))
        assertEquals("Subscribe", buttonText("Subscribe", null))
    }

    // Plans

    @Test fun plans() {
        assertEquals(ProductIds.PLUS_MONTHLY, StorePlan.MONTHLY.productId)
        assertEquals(ProductIds.PLUS_YEARLY, StorePlan.YEARLY.productId)
        assertEquals("Monthly", StorePlan.MONTHLY.title)
        assertEquals("Yearly", StorePlan.YEARLY.title)
        assertEquals("store-plan-monthly", StorePlan.MONTHLY.tag)
        assertEquals("store-plan-yearly", StorePlan.YEARLY.tag)
    }

    // How the store is opened

    @Test fun thePlainStore() {
        val p = StorePresentation()
        assertNull(p.highlight)
        assertEquals("Play every sound", p.headline)
        assertEquals("Own all the music once with Pro, or get it all with HandStrudel+.", p.detail)
        assertNull(p.unlocks)
    }

    @Test fun theProPaywall() {
        val p = StorePresentation.proPaywall()
        assertEquals(StoreOffer.PRO, p.highlight)
        assertEquals("Unlock every sound", p.headline)
        assertEquals("Every instrument, scale, and chord progression is yours with Pro.", p.detail)
        // Closes itself as soon as Pro is unlocked.
        assertEquals("com.handstrudel.pro", p.unlocks)

        val sound = StorePresentation.proPaywall("Unlock Violin", "C Major · 120 BPM. This sound uses Pro.")
        assertEquals("Unlock Violin", sound.headline)
        assertEquals("C Major · 120 BPM. This sound uses Pro.", sound.detail)
        assertEquals(StoreOffer.PRO, sound.highlight)
        assertEquals(ProductIds.PRO, sound.unlocks)
    }

    @Test fun aLockedLookOpensTheStoreOnPlus() {
        for (pack in listOf("filter_pack", "visual_pack", "theme_pack")) {
            val p = StorePresentation.upgrade(pack)
            assertEquals(StoreOffer.PLUS, p.highlight)
            assertEquals("Make it look like you", p.headline)
            assertEquals("Premium camera filters and hand themes come with HandStrudel+, along with everything in Pro.", p.detail)
            assertEquals(pack, p.unlocks)
        }
    }

    @Test fun aLockedMusicItemOpensTheStoreOnPro() {
        for (pack in listOf("pro", "scale_pack", "kit_808", "kit_electronic", "studio", "party", "something_new")) {
            val p = StorePresentation.upgrade(pack)
            assertEquals(StoreOffer.PRO, p.highlight)
            assertEquals("Unlock every sound", p.headline)
            assertEquals("This is part of Pro: every instrument, scale, progression, preset and drum pack.", p.detail)
            // The item's own pack: someone who restores the old kit gets in without buying Pro.
            assertEquals(pack, p.unlocks)
        }
    }

    // Manage subscription

    @Test fun manageSubscription_opensGooglePlaysPageForPlus() {
        val play = "https://play.google.com/store/account/subscriptions?sku=com.handstrudel.plus&package=com.handstrudel.app"
        assertEquals(play, PLAY_SUBSCRIPTION_URL)
        assertEquals(play, manageSubscriptionUrl(null))
        // RevenueCat's generic Play link is replaced by the one that opens this subscription.
        assertEquals(play, manageSubscriptionUrl("https://play.google.com/store/account/subscriptions"))
        assertEquals(play, manageSubscriptionUrl(""))
        assertEquals(play, manageSubscriptionUrl("itms-apps://apps.apple.com/account/subscriptions"))
    }

    @Test fun manageSubscription_sendsAnAppStoreSubscriberToTheAppStore() {
        val apple = "https://apps.apple.com/account/subscriptions"
        assertEquals(apple, manageSubscriptionUrl(apple))
    }

    @Test fun links() {
        assertEquals("https://handstrudel.com/privacy", PRIVACY_URL)
        assertEquals("https://handstrudel.com/terms", TERMS_URL)
    }
}
