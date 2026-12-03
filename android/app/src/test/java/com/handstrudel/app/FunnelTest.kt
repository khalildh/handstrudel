package com.handstrudel.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `Funnel` against a recording [FunnelRecorder]: which event and detail each function sends
 * (iOS `App/Funnel.swift`). Owner: platform (from the seams commit).
 */
class FunnelTest {
    private class Recorder(private val markers: MutableSet<String> = mutableSetOf()) : FunnelRecorder {
        val calls = mutableListOf<String>()
        override fun record(event: AppAnalyticsEvent, detail: String?) {
            calls += if (detail == null) event.raw else "${event.raw}:$detail"
        }
        override fun recordOnce(event: AppAnalyticsEvent, key: String) {
            calls += "once ${event.raw} $key"
        }
        override fun setMarker(key: String) {
            markers += key
            calls += "marker $key"
        }
        override fun hasMarker(key: String): Boolean = key in markers
    }

    private val recorder = Recorder().also { Funnel.recorder = it }

    @After fun restore() {
        Funnel.recorder = FunnelRecorder.None
    }

    @Test fun everyPlainFunctionSendsItsEvent() {
        val table: List<Pair<() -> Unit, String>> = listOf(
            Funnel::storeViewed to "store_viewed",
            Funnel::restoreTapped to "restore_tapped",
            Funnel::inviteLinkShared to "invite_link_shared",
            Funnel::replyStarted to "reply_started",
            Funnel::replyPosted to "reply_posted",
            Funnel::challengeLinkShared to "challenge_link_shared",
            Funnel::challengeLinkOpened to "challenge_link_opened",
            Funnel::dailySoundOpened to "daily_sound_opened",
            Funnel::dailyTakePosted to "daily_take_posted",
            Funnel::streakExtended to "streak_extended",
            Funnel::soundPageOpened to "sound_page_opened",
            Funnel::playThisSoundTapped to "play_this_sound_tapped",
            Funnel::firstNotePlayed to "first_note",
        )
        for ((call, event) in table) {
            recorder.calls.clear()
            call()
            assertEquals(listOf(event), recorder.calls)
        }
    }

    @Test fun purchasesCarryTheProductDetailAndUnknownProductsSendNothing() {
        Funnel.purchaseStarted("com.handstrudel.pro")
        Funnel.purchaseCompleted("com.handstrudel.pro")
        Funnel.purchaseStarted("com.handstrudel.plus:monthly")
        Funnel.purchaseCompleted("com.handstrudel.plus:yearly")
        Funnel.purchaseStarted("com.handstrudel.kit808")
        Funnel.purchaseCompleted("")
        assertEquals(
            listOf("purchase_started:pro", "purchase_completed:pro", "purchase_started:plus_monthly", "purchase_completed:plus_yearly"),
            recorder.calls,
        )
    }

    @Test fun purchaseDetailAcceptsPlayAndAppStoreIds() {
        assertEquals("pro", Funnel.purchaseDetail("com.handstrudel.pro"))
        assertEquals("plus_monthly", Funnel.purchaseDetail("com.handstrudel.plus:monthly"))
        assertEquals("plus_monthly", Funnel.purchaseDetail("com.handstrudel.plus.monthly"))
        assertEquals("plus_yearly", Funnel.purchaseDetail("com.handstrudel.plus:yearly"))
        assertEquals("plus_yearly", Funnel.purchaseDetail("com.handstrudel.plus.yearly"))
        assertNull(Funnel.purchaseDetail("com.handstrudel.plus"))
        assertNull(Funnel.purchaseDetail("com.handstrudel.studio_pack"))
        assertNull(Funnel.purchaseDetail("pro"))
    }

    @Test fun notificationKindsOutsideTheAllowListAreOther() {
        val known = listOf("remix", "take_reply", "like", "comment", "following_post", "challenge", "daily_sound", "streak_at_risk")
        for (kind in known) assertEquals(kind, Funnel.notificationDetail(kind))
        assertEquals("other", Funnel.notificationDetail("follow"))
        assertEquals("other", Funnel.notificationDetail(""))
        assertEquals("other", Funnel.notificationDetail(null))
        assertEquals("other", Funnel.notificationDetail("LIKE"))

        Funnel.notificationOpened("like")
        Funnel.notificationOpened("something_new")
        Funnel.notificationOpened(null)
        assertEquals(listOf("notification_opened:like", "notification_opened:other", "notification_opened:other"), recorder.calls)
    }

    @Test fun firstPostCountsOnceAndAsInvitedOnlyAfterARedeemedInvite() {
        Funnel.postPublished()
        assertEquals(listOf("once first_post_published first_post_published"), recorder.calls)

        recorder.calls.clear()
        Funnel.inviteCodeRedeemed()
        assertEquals(listOf("marker invite_code_redeemed", "invite_code_redeemed"), recorder.calls)

        recorder.calls.clear()
        Funnel.postPublished()
        assertEquals(
            listOf("once first_post_published first_post_published", "once invited_first_post invited_first_post"),
            recorder.calls,
        )
    }

    @Test fun withoutARecorderEveryCallIsANoOp() {
        Funnel.recorder = FunnelRecorder.None
        Funnel.storeViewed()
        Funnel.purchaseStarted("com.handstrudel.pro")
        Funnel.inviteCodeRedeemed()
        Funnel.notificationOpened("like")
        Funnel.postPublished()
        assertTrue(recorder.calls.isEmpty())
    }

    @Test fun theNewEventNamesMatchIos() {
        val expected = listOf(
            "locked_sound_tapped", "locked_sound_unlocked", "store_viewed", "purchase_started", "purchase_completed",
            "restore_tapped", "invite_link_shared", "invite_code_redeemed", "invited_first_post", "reply_started",
            "reply_posted", "challenge_link_shared", "challenge_link_opened", "daily_sound_opened", "daily_take_posted",
            "streak_extended", "sound_page_opened", "play_this_sound_tapped", "notification_opened", "first_post_published",
        )
        val raw = AppAnalyticsEvent.entries.map { it.raw }
        assertEquals(expected, raw.drop(raw.indexOf("recording_posted") + 1))
        assertEquals(raw.size, raw.toSet().size)
    }
}
