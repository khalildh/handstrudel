package com.handstrudel.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports iOS `AppAnalytics` rules with fake prefs, store and clock. */
class AppAnalyticsTest {
    private val dayMs = 86_400_000L
    private val store = InMemoryPrefsStore()
    private val prefs = StoreBackedAppPrefs(store)
    /** `event` or `event:detail`, in the order sent. */
    private val sent = mutableListOf<String>()
    private var clock = 20_000 * dayMs + 3_600_000L

    private fun analytics(enabled: Boolean = true) =
        DefaultAppAnalytics(prefs, store, enabled = enabled, nowMillis = { clock }) { hit ->
            sent += if (hit.detail == null) hit.event.raw else "${hit.event.raw}:${hit.detail}"
        }

    @After fun restoreFunnel() {
        Funnel.recorder = FunnelRecorder.None
    }

    @Test fun defaultIsOff() {
        assertFalse(prefs.appUsageAnalyticsEnabled.value)
        assertFalse(analytics().isEnabled.value)
    }

    @Test fun optedOutSendsNothing() {
        val a = analytics()
        a.recordActiveDay()
        AppAnalyticsEvent.entries.forEach(a::record)
        AppAnalyticsEvent.entries.forEach { a.record(it, "pro") }
        AppAnalyticsEvent.entries.forEach { a.recordOnce(it, it.raw) }
        assertTrue(sent.isEmpty())
        assertEquals(null, store.getString(DefaultAppAnalytics.LAST_ACTIVE_DAY_KEY))
    }

    @Test fun turningOnRecordsActiveDayOnce() {
        val a = analytics()
        a.setEnabled(true)
        assertEquals(listOf("active_day"), sent)
        a.setEnabled(true)
        a.recordActiveDay()
        a.record(AppAnalyticsEvent.ACTIVE_DAY)
        assertEquals(listOf("active_day"), sent)
        assertEquals("20000", store.getString(DefaultAppAnalytics.LAST_ACTIVE_DAY_KEY))
    }

    @Test fun activeDayIsPerUtcDayAndReturnDayFollows() {
        val a = analytics()
        prefs.setAppUsageAnalyticsEnabled(true)
        a.recordActiveDay()
        clock += dayMs - 3_600_001L // 23:59:59.999 UTC, same day
        a.recordActiveDay()
        assertEquals(listOf("active_day"), sent)
        clock += 1 // next UTC day
        a.recordActiveDay()
        assertEquals(listOf("active_day", "active_day", "return_day"), sent)
        clock -= 5 * dayMs // clock moved back: never re-sends an older day
        a.recordActiveDay()
        assertEquals(3, sent.size)
    }

    @Test fun returnDayIsNeverSentDirectly() {
        prefs.setAppUsageAnalyticsEnabled(true)
        analytics().record(AppAnalyticsEvent.RETURN_DAY)
        assertTrue(sent.isEmpty())
    }

    @Test fun firstNoteOncePerInstall() {
        prefs.setAppUsageAnalyticsEnabled(true)
        analytics().record(AppAnalyticsEvent.FIRST_NOTE)
        analytics().record(AppAnalyticsEvent.FIRST_NOTE)
        assertEquals(listOf("first_note"), sent)
    }

    @Test fun firstNoteWhileOptedOutDoesNotUseUpTheOnce() {
        val a = analytics()
        a.record(AppAnalyticsEvent.FIRST_NOTE)
        prefs.setAppUsageAnalyticsEnabled(true)
        a.record(AppAnalyticsEvent.FIRST_NOTE)
        assertEquals(listOf("first_note"), sent)
    }

    @Test fun recordingEventsAreSentEachTime() {
        prefs.setAppUsageAnalyticsEnabled(true)
        val a = analytics()
        repeat(2) {
            a.record(AppAnalyticsEvent.RECORDING_STARTED)
            a.record(AppAnalyticsEvent.RECORDING_SAVED)
            a.record(AppAnalyticsEvent.RECORDING_POSTED)
        }
        assertEquals(
            listOf("recording_started", "recording_saved", "recording_posted", "recording_started", "recording_saved", "recording_posted"),
            sent,
        )
    }

    @Test fun disabledInstanceSendsNothingEvenWhenOptedIn() {
        prefs.setAppUsageAnalyticsEnabled(true)
        val a = analytics(enabled = false)
        a.recordActiveDay()
        a.record(AppAnalyticsEvent.RECORDING_SAVED)
        a.record(AppAnalyticsEvent.PURCHASE_STARTED, "pro")
        a.recordOnce(AppAnalyticsEvent.FIRST_POST_PUBLISHED, "first_post_published")
        assertTrue(sent.isEmpty())
    }

    @Test fun payloadAndConfiguration() {
        assertEquals("""{"p_event":"active_day"}""", UsageEventSender.payload(AppAnalyticsEvent.ACTIVE_DAY))
        assertFalse(UsageEventSender.isBackendConfigured("", "key"))
        assertFalse(UsageEventSender.isBackendConfigured("https://x.supabase.co", ""))
        assertFalse(UsageEventSender.isBackendConfigured("https://x.supabase.co", "YOUR-ANON-KEY"))
        assertTrue(UsageEventSender.isBackendConfigured("https://x.supabase.co", "sb_publishable_x"))
    }

    @Test fun unconfiguredSenderNeverLaunches() {
        // Would throw on the JVM (android.util.Log / network) if it tried to send.
        UsageEventSender("", "", isOptedIn = { true }).invoke(AppAnalyticsEvent.ACTIVE_DAY)
        UsageEventSender("", "", isOptedIn = { true }).invoke(AnalyticsHit(AppAnalyticsEvent.PURCHASE_STARTED, "pro"))
    }

    // ---- 1.0.2: details, once-flags, markers (iOS `DiagnosticsFunnelTests`) -----------------

    @Test fun payloadCarriesTheDetailOnlyWhenThereIsOne() {
        assertEquals("""{"p_event":"store_viewed"}""", UsageEventSender.payload(AppAnalyticsEvent.STORE_VIEWED, null))
        assertEquals(
            """{"p_event":"purchase_started","p_detail":"plus_monthly"}""",
            UsageEventSender.payload(AppAnalyticsEvent.PURCHASE_STARTED, "plus_monthly"),
        )
        assertEquals(
            """{"p_event":"notification_opened","p_detail":"other"}""",
            UsageEventSender.payload(AppAnalyticsEvent.NOTIFICATION_OPENED, "other"),
        )
    }

    @Test fun eventsThatNeedADetailSendOnlyAnAllowedOne() {
        prefs.setAppUsageAnalyticsEnabled(true)
        val a = analytics()
        a.record(AppAnalyticsEvent.PURCHASE_STARTED) // no detail
        a.record(AppAnalyticsEvent.PURCHASE_STARTED, null)
        a.record(AppAnalyticsEvent.PURCHASE_STARTED, "kit808") // not a product we count
        a.record(AppAnalyticsEvent.NOTIFICATION_OPENED, "pro") // another event's detail
        a.record(AppAnalyticsEvent.NOTIFICATION_OPENED)
        assertTrue(sent.isEmpty())
        a.record(AppAnalyticsEvent.PURCHASE_STARTED, "pro")
        a.record(AppAnalyticsEvent.PURCHASE_COMPLETED, "plus_yearly")
        a.record(AppAnalyticsEvent.NOTIFICATION_OPENED, "take_reply")
        assertEquals(listOf("purchase_started:pro", "purchase_completed:plus_yearly", "notification_opened:take_reply"), sent)
    }

    @Test fun otherEventsNeverCarryADetail() {
        prefs.setAppUsageAnalyticsEnabled(true)
        val a = analytics()
        a.record(AppAnalyticsEvent.STORE_VIEWED, "pro")
        a.record(AppAnalyticsEvent.FIRST_NOTE, "other")
        a.record(AppAnalyticsEvent.ACTIVE_DAY, "other")
        assertTrue(sent.isEmpty())
        // A refused first_note does not use up the once-per-install send.
        a.record(AppAnalyticsEvent.FIRST_NOTE)
        assertEquals(listOf("first_note"), sent)
    }

    @Test fun allowedDetailsMatchTheDetailEnums() {
        val products = setOf("pro", "plus_monthly", "plus_yearly")
        val kinds = setOf("remix", "take_reply", "like", "comment", "following_post", "challenge", "daily_sound", "streak_at_risk", "other")
        assertEquals(
            mapOf(
                AppAnalyticsEvent.PURCHASE_STARTED to products,
                AppAnalyticsEvent.PURCHASE_COMPLETED to products,
                AppAnalyticsEvent.NOTIFICATION_OPENED to kinds,
            ),
            AppAnalyticsEvent.allowedDetails,
        )
        assertEquals(AppAnalytics.NotificationKind.OTHER, AppAnalytics.NotificationKind.fromPushType("giveaway"))
        assertEquals(AppAnalytics.NotificationKind.OTHER, AppAnalytics.NotificationKind.fromPushType(null))
        assertEquals(AppAnalytics.NotificationKind.STREAK_AT_RISK, AppAnalytics.NotificationKind.fromPushType("streak_at_risk"))
        assertEquals(AppAnalytics.PurchaseProduct.PLUS_MONTHLY, AppAnalytics.PurchaseProduct.fromProductId("com.handstrudel.plus:monthly"))
        assertNull(AppAnalytics.PurchaseProduct.fromProductId("com.handstrudel.kit808"))
    }

    @Test fun recordOnceSendsOnce() {
        prefs.setAppUsageAnalyticsEnabled(true)
        val a = analytics()
        a.recordOnce(AppAnalyticsEvent.FIRST_POST_PUBLISHED, "first_post_published")
        a.recordOnce(AppAnalyticsEvent.FIRST_POST_PUBLISHED, "first_post_published")
        analytics().recordOnce(AppAnalyticsEvent.FIRST_POST_PUBLISHED, "first_post_published") // a later launch
        assertEquals(listOf("first_post_published"), sent)
        assertEquals("true", store.getString("appUsageAnalyticsOnce.first_post_published"))
    }

    @Test fun recordOnceRemembersTheMilestoneWhileOptedOut() {
        val a = analytics()
        a.recordOnce(AppAnalyticsEvent.FIRST_POST_PUBLISHED, "first_post_published")
        assertTrue(sent.isEmpty())
        assertEquals("true", store.getString("appUsageAnalyticsOnce.first_post_published"))
        // Opting in later does not count a later post as the first.
        prefs.setAppUsageAnalyticsEnabled(true)
        a.recordOnce(AppAnalyticsEvent.FIRST_POST_PUBLISHED, "first_post_published")
        assertTrue(sent.isEmpty())
    }

    @Test fun markersStayOnTheDevice() {
        val a = analytics()
        assertFalse(a.hasMarker("invite_code_redeemed"))
        a.setMarker("invite_code_redeemed")
        assertTrue(a.hasMarker("invite_code_redeemed"))
        assertTrue(analytics().hasMarker("invite_code_redeemed"))
        assertEquals("true", store.getString("appUsageAnalyticsMarker.invite_code_redeemed"))
        assertTrue(sent.isEmpty())
    }

    // ---- `Funnel` through the real recorder ------------------------------------------------

    @Test fun everyFunnelFunctionSendsItsEventThroughTheRecorder() {
        prefs.setAppUsageAnalyticsEnabled(true)
        Funnel.recorder = analytics()
        val table: List<Pair<() -> Unit, String>> = listOf(
            Funnel::storeViewed to "store_viewed",
            { Funnel.purchaseStarted("com.handstrudel.pro") } to "purchase_started:pro",
            { Funnel.purchaseCompleted("com.handstrudel.plus:yearly") } to "purchase_completed:plus_yearly",
            Funnel::restoreTapped to "restore_tapped",
            Funnel::inviteLinkShared to "invite_link_shared",
            Funnel::inviteCodeRedeemed to "invite_code_redeemed",
            Funnel::replyStarted to "reply_started",
            Funnel::replyPosted to "reply_posted",
            Funnel::challengeLinkShared to "challenge_link_shared",
            Funnel::challengeLinkOpened to "challenge_link_opened",
            Funnel::dailySoundOpened to "daily_sound_opened",
            Funnel::dailyTakePosted to "daily_take_posted",
            Funnel::streakExtended to "streak_extended",
            Funnel::soundPageOpened to "sound_page_opened",
            Funnel::playThisSoundTapped to "play_this_sound_tapped",
            { Funnel.notificationOpened("comment") } to "notification_opened:comment",
            Funnel::firstNotePlayed to "first_note",
        )
        for ((call, expected) in table) {
            sent.clear()
            call()
            assertEquals(listOf(expected), sent)
        }
    }

    @Test fun funnelSendsNothingWhileOptedOut() {
        Funnel.recorder = analytics()
        Funnel.storeViewed()
        Funnel.purchaseStarted("com.handstrudel.pro")
        Funnel.notificationOpened("like")
        Funnel.inviteCodeRedeemed()
        Funnel.postPublished()
        assertTrue(sent.isEmpty())
    }

    @Test fun unknownPushKindIsCountedAsOtherAndUnknownProductsAreNotCounted() {
        prefs.setAppUsageAnalyticsEnabled(true)
        Funnel.recorder = analytics()
        Funnel.notificationOpened("giveaway")
        Funnel.notificationOpened(null)
        Funnel.purchaseStarted("com.handstrudel.kit808")
        Funnel.purchaseCompleted("")
        assertEquals(listOf("notification_opened:other", "notification_opened:other"), sent)
    }

    @Test fun postPublishedCountsTheFirstPostOnly() {
        prefs.setAppUsageAnalyticsEnabled(true)
        Funnel.recorder = analytics()
        Funnel.postPublished()
        Funnel.postPublished()
        assertEquals(listOf("first_post_published"), sent)
    }

    @Test fun postPublishedAfterAnInviteAlsoCountsTheInvitedFirstPost() {
        prefs.setAppUsageAnalyticsEnabled(true)
        Funnel.recorder = analytics()
        Funnel.inviteCodeRedeemed()
        Funnel.postPublished()
        Funnel.postPublished()
        assertEquals(listOf("invite_code_redeemed", "first_post_published", "invited_first_post"), sent)
    }

    @Test fun anInviteRedeemedWhileOptedOutStillMarksTheInstall() {
        Funnel.recorder = analytics()
        Funnel.inviteCodeRedeemed()
        assertTrue(sent.isEmpty())
        prefs.setAppUsageAnalyticsEnabled(true)
        Funnel.postPublished()
        assertEquals(listOf("first_post_published", "invited_first_post"), sent)
    }
}
