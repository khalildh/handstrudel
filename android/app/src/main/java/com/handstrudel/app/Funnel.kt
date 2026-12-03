package com.handstrudel.app

/**
 * Where [Funnel] sends its events (1.0.2 seam S1). Owner: platform, which implements it on top
 * of `DefaultAppAnalytics` (detail values, once-per-install flags, device-only markers) and
 * installs it from `PlatformLaunch.start`. The default records nothing.
 */
interface FunnelRecorder {
    /** One event, with an optional allow-listed [detail] (iOS `AppAnalytics.record(_:detail:)`). */
    fun record(event: AppAnalyticsEvent, detail: String? = null) = Unit

    /** At most once per install for [key] (iOS `recordOnce`, key prefix `appUsageAnalyticsOnce.`). */
    fun recordOnce(event: AppAnalyticsEvent, key: String) = Unit

    /** Remembers [key] on this device only (iOS `setMarker`, key prefix `appUsageAnalyticsMarker.`). */
    fun setMarker(key: String) = Unit

    fun hasMarker(key: String): Boolean = false

    object None : FunnelRecorder
}

/**
 * Growth-funnel events for 1.0.2: one function per iOS `Funnel` function (`ios/.../App/Funnel.swift`).
 * Feature code calls one line (`Funnel.storeViewed()`); the opt-in, the allow-lists and the
 * once-only rules live in the recorder. Safe to call from any thread, before the recorder is
 * installed, and when Usage Analytics is off.
 *
 * Owner: platform (file frozen for everyone else; callers are listed in
 * docs/android-1.0.2-parity.md 3.2 S1).
 */
object Funnel {
    @Volatile var recorder: FunnelRecorder = FunnelRecorder.None

    // Store
    fun storeViewed() = recorder.record(AppAnalyticsEvent.STORE_VIEWED)

    /** Sends nothing for a product id that is not on the allow-list ([purchaseDetail]). */
    fun purchaseStarted(productId: String) = purchase(AppAnalyticsEvent.PURCHASE_STARTED, productId)
    fun purchaseCompleted(productId: String) = purchase(AppAnalyticsEvent.PURCHASE_COMPLETED, productId)
    fun restoreTapped() = recorder.record(AppAnalyticsEvent.RESTORE_TAPPED)

    // Invites
    fun inviteLinkShared() = recorder.record(AppAnalyticsEvent.INVITE_LINK_SHARED)

    /**
     * Call once the server accepted the code. Also remembers (on the device only) that this
     * install was invited, so its first post also counts as `invited_first_post`.
     */
    fun inviteCodeRedeemed() {
        val recorder = recorder
        recorder.setMarker(INVITED_MARKER)
        recorder.record(AppAnalyticsEvent.INVITE_CODE_REDEEMED)
    }

    // Replies and challenges
    fun replyStarted() = recorder.record(AppAnalyticsEvent.REPLY_STARTED)
    fun replyPosted() = recorder.record(AppAnalyticsEvent.REPLY_POSTED)
    fun challengeLinkShared() = recorder.record(AppAnalyticsEvent.CHALLENGE_LINK_SHARED)
    fun challengeLinkOpened() = recorder.record(AppAnalyticsEvent.CHALLENGE_LINK_OPENED)

    // Daily sound
    fun dailySoundOpened() = recorder.record(AppAnalyticsEvent.DAILY_SOUND_OPENED)
    fun dailyTakePosted() = recorder.record(AppAnalyticsEvent.DAILY_TAKE_POSTED)
    fun streakExtended() = recorder.record(AppAnalyticsEvent.STREAK_EXTENDED)

    // Sounds
    fun soundPageOpened() = recorder.record(AppAnalyticsEvent.SOUND_PAGE_OPENED)
    fun playThisSoundTapped() = recorder.record(AppAnalyticsEvent.PLAY_THIS_SOUND_TAPPED)

    // Push
    /** [pushType] is the payload's type string; unknown types (and none) are counted as `other`. */
    fun notificationOpened(pushType: String?) =
        recorder.record(AppAnalyticsEvent.NOTIFICATION_OPENED, notificationDetail(pushType))

    // Activation
    /**
     * Once per install (shares the existing `first_note` counter). Kept for parity with iOS; on
     * Android `first_note` stays on its 1.0.1 path (`engine.onFirstNote` → `analytics.record`).
     */
    fun firstNotePlayed() = recorder.record(AppAnalyticsEvent.FIRST_NOTE)

    /**
     * Call on every confirmed public post; only the install's first one counts, and it also
     * counts as `invited_first_post` when this install redeemed an invite.
     */
    fun postPublished() {
        val recorder = recorder
        recorder.recordOnce(AppAnalyticsEvent.FIRST_POST_PUBLISHED, "first_post_published")
        if (recorder.hasMarker(INVITED_MARKER)) {
            recorder.recordOnce(AppAnalyticsEvent.INVITED_FIRST_POST, "invited_first_post")
        }
    }

    /**
     * iOS `AppAnalytics.PurchaseProduct`: the `p_detail` for a product id, or null for anything
     * else (then nothing is sent). Accepts the Play ids (`product:basePlan`) and the App Store ids.
     */
    fun purchaseDetail(productId: String): String? = when (productId) {
        "com.handstrudel.pro" -> "pro"
        "com.handstrudel.plus:monthly", "com.handstrudel.plus.monthly" -> "plus_monthly"
        "com.handstrudel.plus:yearly", "com.handstrudel.plus.yearly" -> "plus_yearly"
        else -> null
    }

    /** iOS `AppAnalytics.NotificationKind`: the push type when it is on the allow-list, else `other`. */
    fun notificationDetail(pushType: String?): String =
        if (pushType != null && pushType in NOTIFICATION_KINDS) pushType else "other"

    private const val INVITED_MARKER = "invite_code_redeemed"

    private val NOTIFICATION_KINDS = setOf(
        "remix", "take_reply", "like", "comment", "following_post", "challenge", "daily_sound", "streak_at_risk",
    )

    private fun purchase(event: AppAnalyticsEvent, productId: String) {
        val detail = purchaseDetail(productId) ?: return
        recorder.record(event, detail)
    }
}
