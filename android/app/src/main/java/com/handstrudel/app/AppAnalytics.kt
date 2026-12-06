package com.handstrudel.app

import android.util.Log
import com.handstrudel.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.floor

/**
 * Opt-in usage analytics (iOS `App/AppAnalytics.swift`). Owner: shell; 1.0.2: platform. Default
 * off. Other workstreams call [record] (or one line of [Funnel]); [DefaultAppAnalytics] implements
 * the POST to `rest/v1/rpc/record_app_usage_event` and the once-per-day / once-per-install rules.
 */
interface AppAnalytics {
    val isEnabled: StateFlow<Boolean>

    /** Turning it on also records today's active day (iOS `UsageAnalyticsSettings.onChange`). */
    fun setEnabled(enabled: Boolean)

    /**
     * No-op when opted out. `first_note` is sent once per install. [AppAnalyticsEvent.ACTIVE_DAY]
     * is the same as [recordActiveDay]; [AppAnalyticsEvent.RETURN_DAY] is derived from it and
     * ignored here.
     */
    fun record(event: AppAnalyticsEvent)

    /**
     * iOS `recordActiveDay`: at most once per UTC day (`floor(epoch / 86400)`); also sends
     * `return_day` when an earlier day was recorded. Shell calls it whenever the app comes
     * to the foreground.
     */
    fun recordActiveDay() = record(AppAnalyticsEvent.ACTIVE_DAY)

    /** The `p_detail` sent with purchase events (iOS `AppAnalytics.PurchaseProduct`). */
    enum class PurchaseProduct(val raw: String) {
        PRO("pro"),
        PLUS_MONTHLY("plus_monthly"),
        PLUS_YEARLY("plus_yearly");

        companion object {
            /**
             * The product for a store product id, or null for anything else (then nothing is sent).
             * Play ids are `product:basePlan`; the App Store ids are accepted too.
             */
            fun fromProductId(productId: String): PurchaseProduct? = when (productId) {
                "com.handstrudel.pro" -> PRO
                "com.handstrudel.plus:monthly", "com.handstrudel.plus.monthly" -> PLUS_MONTHLY
                "com.handstrudel.plus:yearly", "com.handstrudel.plus.yearly" -> PLUS_YEARLY
                else -> null
            }
        }
    }

    /** The `p_detail` sent with `notification_opened` (iOS `AppAnalytics.NotificationKind`). */
    enum class NotificationKind(val raw: String) {
        REMIX("remix"),
        TAKE_REPLY("take_reply"),
        LIKE("like"),
        COMMENT("comment"),
        FOLLOWING_POST("following_post"),
        CHALLENGE("challenge"),
        DAILY_SOUND("daily_sound"),
        STREAK_AT_RISK("streak_at_risk"),
        OTHER("other");

        companion object {
            /** Unknown push types (and none) are sent as `other`. */
            fun fromPushType(pushType: String?): NotificationKind = entries.firstOrNull { it.raw == pushType } ?: OTHER
        }
    }
}

/** One event as sent to `record_app_usage_event` (iOS `AppAnalytics.Hit`). */
data class AnalyticsHit(val event: AppAnalyticsEvent, val detail: String? = null)

/** `p_event` values. */
enum class AppAnalyticsEvent(val raw: String) {
    ACTIVE_DAY("active_day"),
    RETURN_DAY("return_day"),
    FIRST_NOTE("first_note"),
    RECORDING_STARTED("recording_started"),
    RECORDING_SAVED("recording_saved"),
    RECORDING_POSTED("recording_posted"),

    // 1.0.2 (iOS `AppAnalytics.Event`; every name is on the server allow-list in
    // `supabase/migrations/20261121070000_crash_diagnostics_funnel.sql`).
    /** A Pro sound opened from the feed by someone without Pro. Recorded by store, not through `Funnel`. */
    LOCKED_SOUND_TAPPED("locked_sound_tapped"),
    /** That sound unlocked (purchase or restore) from its unlock screen. Recorded by store. */
    LOCKED_SOUND_UNLOCKED("locked_sound_unlocked"),

    // Growth funnel. See `Funnel` for when each is sent.
    STORE_VIEWED("store_viewed"),
    PURCHASE_STARTED("purchase_started"),
    PURCHASE_COMPLETED("purchase_completed"),
    RESTORE_TAPPED("restore_tapped"),
    INVITE_LINK_SHARED("invite_link_shared"),
    INVITE_CODE_REDEEMED("invite_code_redeemed"),
    INVITED_FIRST_POST("invited_first_post"),
    REPLY_STARTED("reply_started"),
    REPLY_POSTED("reply_posted"),
    CHALLENGE_LINK_SHARED("challenge_link_shared"),
    CHALLENGE_LINK_OPENED("challenge_link_opened"),
    DAILY_SOUND_OPENED("daily_sound_opened"),
    DAILY_TAKE_POSTED("daily_take_posted"),
    STREAK_EXTENDED("streak_extended"),
    SOUND_PAGE_OPENED("sound_page_opened"),
    PLAY_THIS_SOUND_TAPPED("play_this_sound_tapped"),
    NOTIFICATION_OPENED("notification_opened"),
    FIRST_POST_PUBLISHED("first_post_published");

    companion object {
        /**
         * Events that must carry a detail, and the details the database accepts for them (iOS
         * `Event.allowedDetails`). Every other event must be sent without one.
         */
        val allowedDetails: Map<AppAnalyticsEvent, Set<String>> = mapOf(
            PURCHASE_STARTED to AppAnalytics.PurchaseProduct.entries.map { it.raw }.toSet(),
            PURCHASE_COMPLETED to AppAnalytics.PurchaseProduct.entries.map { it.raw }.toSet(),
            NOTIFICATION_OPENED to AppAnalytics.NotificationKind.entries.map { it.raw }.toSet(),
        )
    }
}

/** Stores the opt-in, sends nothing (tests / previews). */
class NoopAppAnalytics(private val prefs: AppPrefs) : AppAnalytics {
    override val isEnabled: StateFlow<Boolean> get() = prefs.appUsageAnalyticsEnabled
    override fun setEnabled(enabled: Boolean) = prefs.setAppUsageAnalyticsEnabled(enabled)
    override fun record(event: AppAnalyticsEvent) = Unit
}

/**
 * The real analytics (iOS `AppAnalytics`). Dedupe state lives in [store] under the iOS
 * key names; the opt-in is the `appUsageAnalyticsEnabled` pref. [send] is called
 * synchronously for each event that passes the rules; it must not block (see
 * [UsageEventSender]). [enabled] = false disables everything (iOS `--uitesting`).
 *
 * It is also the [FunnelRecorder] behind [Funnel] (installed by `PlatformLaunch.start`): detail
 * values, once-per-install flags and device-only markers.
 */
class DefaultAppAnalytics(
    private val prefs: AppPrefs,
    private val store: PrefsStore,
    private val enabled: Boolean = true,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val send: (AnalyticsHit) -> Unit,
) : AppAnalytics, FunnelRecorder {

    override val isEnabled: StateFlow<Boolean> get() = prefs.appUsageAnalyticsEnabled

    private val isOptedIn: Boolean get() = enabled && prefs.appUsageAnalyticsEnabled.value

    override fun setEnabled(enabled: Boolean) {
        val wasEnabled = prefs.appUsageAnalyticsEnabled.value
        prefs.setAppUsageAnalyticsEnabled(enabled)
        if (enabled && !wasEnabled) recordActiveDay()
    }

    @Synchronized
    override fun recordActiveDay() {
        if (!isOptedIn) return
        val day = floor(nowMillis() / 1000.0 / SECONDS_PER_DAY).toLong()
        val previous = store.getString(LAST_ACTIVE_DAY_KEY)?.toLongOrNull()
        if (previous != null && day <= previous) return
        store.putString(LAST_ACTIVE_DAY_KEY, day.toString())
        send(AnalyticsHit(AppAnalyticsEvent.ACTIVE_DAY))
        if (previous != null) send(AnalyticsHit(AppAnalyticsEvent.RETURN_DAY))
    }

    @Synchronized
    override fun record(event: AppAnalyticsEvent) {
        when (event) {
            AppAnalyticsEvent.ACTIVE_DAY -> return recordActiveDay()
            AppAnalyticsEvent.RETURN_DAY -> return
            else -> Unit
        }
        if (!isOptedIn) return
        if (event == AppAnalyticsEvent.FIRST_NOTE) {
            if (store.getString(FIRST_NOTE_KEY).toBoolean()) return
            store.putString(FIRST_NOTE_KEY, "true")
        }
        // iOS asserts here in debug builds; the database would reject the event anyway.
        if (event in AppAnalyticsEvent.allowedDetails) return
        send(AnalyticsHit(event))
    }

    /**
     * iOS `record(_:detail:)`: sent only when [detail] is one the database accepts for [event].
     * Without a detail it is [record] (which sends nothing for an event that needs one).
     */
    @Synchronized
    override fun record(event: AppAnalyticsEvent, detail: String?) {
        if (detail == null) return record(event)
        if (!isOptedIn) return
        if (AppAnalyticsEvent.allowedDetails[event]?.contains(detail) != true) return
        send(AnalyticsHit(event, detail))
    }

    /**
     * Sends [event] the first time this install reaches it. The milestone is remembered even
     * while opted out (on the device only), so opting in later doesn't count a later post as
     * the first.
     */
    @Synchronized
    override fun recordOnce(event: AppAnalyticsEvent, key: String) {
        val flag = ONCE_KEY_PREFIX + key
        if (store.getString(flag).toBoolean()) return
        store.putString(flag, "true")
        record(event)
    }

    /** A local, never-sent marker (for example "this install redeemed an invite"). */
    override fun setMarker(key: String) = store.putString(MARKER_KEY_PREFIX + key, "true")

    override fun hasMarker(key: String): Boolean = store.getString(MARKER_KEY_PREFIX + key).toBoolean()

    companion object {
        const val OPT_IN_KEY = "appUsageAnalyticsEnabled"
        const val LAST_ACTIVE_DAY_KEY = "appUsageAnalyticsLastActiveDay"
        const val FIRST_NOTE_KEY = "appUsageAnalyticsFirstNote"
        const val ONCE_KEY_PREFIX = "appUsageAnalyticsOnce."
        const val MARKER_KEY_PREFIX = "appUsageAnalyticsMarker."
        private const val SECONDS_PER_DAY = 86_400.0

        /**
         * The app's analytics, built once per process by `AppServices.create`. That file is
         * frozen in 1.0.2, so whatever changes about how analytics is built (the sender taking
         * a detail, the funnel's once-flags) changes here. Owner: platform. The result is also a
         * [FunnelRecorder]; `PlatformLaunch.start` installs it as `Funnel.recorder`.
         */
        fun create(prefs: AppPrefs, prefsStore: PrefsStore): AppAnalytics {
            val sender = UsageEventSender(
                supabaseUrl = BuildConfig.SUPABASE_URL,
                anonKey = BuildConfig.SUPABASE_ANON_KEY,
                isOptedIn = { prefs.appUsageAnalyticsEnabled.value },
            )
            return DefaultAppAnalytics(prefs, prefsStore, send = sender)
        }
    }
}

/**
 * Best-effort POST of one event to `rest/v1/rpc/record_app_usage_event` with
 * `{"p_event": "<event>"}` (plus `"p_detail"` when the event has one) and the anon `apikey`
 * header: no auth header, no cookies, 8 s timeout, no queue or retry (iOS
 * `AppAnalytics.sendEvent`). Re-checks the opt-in at send time like iOS. Does nothing when the
 * backend isn't configured.
 */
class UsageEventSender(
    private val supabaseUrl: String,
    private val anonKey: String,
    private val isOptedIn: () -> Boolean,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : (AnalyticsHit) -> Unit {

    val isConfigured: Boolean get() = isBackendConfigured(supabaseUrl, anonKey)

    fun invoke(event: AppAnalyticsEvent) = invoke(AnalyticsHit(event))

    override fun invoke(hit: AnalyticsHit) {
        if (!isConfigured) return
        val event = hit.event
        scope.launch {
            if (!isOptedIn()) return@launch
            try {
                val url = URL(supabaseUrl.trimEnd('/') + "/rest/v1/rpc/record_app_usage_event")
                val connection = url.openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "POST"
                    connection.connectTimeout = TIMEOUT_MS
                    connection.readTimeout = TIMEOUT_MS
                    connection.useCaches = false
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.setRequestProperty("apikey", anonKey)
                    connection.outputStream.use { it.write(payload(event, hit.detail).toByteArray()) }
                    val status = connection.responseCode
                    Log.i(TAG, "sent ${event.raw} ($status)")
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                Log.i(TAG, "dropped ${event.raw}: ${e.javaClass.simpleName}")
            }
        }
    }

    companion object {
        private const val TAG = "AppAnalytics"
        private const val TIMEOUT_MS = 8_000

        /**
         * The request body. 1.0.1-era servers only know `p_event`, so `p_detail` is left out
         * when there is no detail.
         */
        fun payload(event: AppAnalyticsEvent, detail: String? = null): String = buildJsonObject {
            put("p_event", event.raw)
            if (detail != null) put("p_detail", detail)
        }.toString()

        /** iOS `SocialConfig.isConfigured`: a URL and a key that isn't a `YOUR-…` placeholder. */
        fun isBackendConfigured(url: String, key: String): Boolean =
            url.isNotBlank() && key.isNotBlank() && !key.startsWith("YOUR-")
    }
}
