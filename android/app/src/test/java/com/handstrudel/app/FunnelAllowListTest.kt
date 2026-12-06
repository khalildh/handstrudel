package com.handstrudel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The app's event and detail lists against the database's allow-lists, read from the migration
 * itself (iOS `AppAnalyticsFunnelTests`). An event the database does not know is rejected with
 * 22023 and silently lost, so the two lists must be the same.
 */
class FunnelAllowListTest {
    private val sql: String by lazy {
        val name = "supabase/migrations/20261121070000_crash_diagnostics_funnel.sql"
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, name).isFile) dir = dir.parentFile
        checkNotNull(dir) { "Could not find $name above ${System.getProperty("user.dir")}" }
        // Comments hold quotes and brackets of their own.
        File(dir, name).readLines().joinToString("\n") { it.substringBefore("--") }
    }

    private fun quoted(list: String): Set<String> = Regex("'([^']*)'").findAll(list).map { it.groupValues[1] }.toSet()

    private fun only(pattern: String): String {
        val matches = Regex(pattern, RegexOption.DOT_MATCHES_ALL).findAll(sql).toList()
        assertEquals("Expected one match of $pattern", 1, matches.size)
        return matches.single().groupValues[1]
    }

    private val appEvents = AppAnalyticsEvent.entries.map { it.raw }.toSet()

    @Test fun everyEventIsOnTheTableAllowListAndTheOtherWayRound() {
        assertEquals(quoted(only("""check \(event in \(([^)]*)\)\)""")), appEvents)
    }

    @Test fun theRpcAcceptsTheSameEvents() {
        assertEquals(quoted(only("""p_event not in \(([^)]*)\)""")), appEvents)
    }

    @Test fun eventNamesAreUnique() {
        assertEquals(AppAnalyticsEvent.entries.size, appEvents.size)
        assertEquals(26, appEvents.size)
    }

    @Test fun purchaseDetailsMatchTheDatabase() {
        val events = quoted(only("""when p_event in \(([^)]*)\)\s+then p_detail in"""))
        val details = quoted(only("""when p_event in \([^)]*\)\s+then p_detail in \(([^)]*)\)"""))
        assertEquals(setOf("purchase_started", "purchase_completed"), events)
        assertEquals(details, AppAnalytics.PurchaseProduct.entries.map { it.raw }.toSet())
        for (event in listOf(AppAnalyticsEvent.PURCHASE_STARTED, AppAnalyticsEvent.PURCHASE_COMPLETED)) {
            assertEquals(details, AppAnalyticsEvent.allowedDetails[event])
        }
    }

    @Test fun notificationDetailsMatchTheDatabase() {
        val details = quoted(only("""when p_event = 'notification_opened'\s+then p_detail in \(([^)]*)\)"""))
        assertEquals(details, AppAnalytics.NotificationKind.entries.map { it.raw }.toSet())
        assertEquals(details, AppAnalyticsEvent.allowedDetails[AppAnalyticsEvent.NOTIFICATION_OPENED])
    }

    @Test fun onlyThoseThreeEventsTakeADetail() {
        // The SQL's last branch: every other event must send none.
        assertTrue(sql.contains("else p_detail is null"))
        assertEquals(
            setOf(AppAnalyticsEvent.PURCHASE_STARTED, AppAnalyticsEvent.PURCHASE_COMPLETED, AppAnalyticsEvent.NOTIFICATION_OPENED),
            AppAnalyticsEvent.allowedDetails.keys,
        )
    }

    @Test fun everyPushKindTheServerQueuesHasItsOwnDetail() {
        // `notifications.kind` values (supabase/migrations/20261121000000_push_notifications.sql).
        val queued = listOf("remix", "take_reply", "like", "comment", "following_post", "challenge")
        for (kind in queued) assertEquals(kind, Funnel.notificationDetail(kind))
    }
}
