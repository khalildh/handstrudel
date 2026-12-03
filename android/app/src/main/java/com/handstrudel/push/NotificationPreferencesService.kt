package com.handstrudel.push

import com.handstrudel.social.data.SupabaseRest
import java.util.UUID

/**
 * `notification_preferences` for the signed-in account (iOS `PushManager.loadPreferences` and
 * `save`). The server reads these when it decides whether to queue a push, so they apply to
 * every device of the account.
 */
class NotificationPreferencesService(
    private val rest: SupabaseRest,
    private val userId: () -> UUID?,
) : NotificationPreferencesStore {
    /** Signed out, or no row yet: everything on. */
    override suspend fun load(): NotificationPreferences {
        val user = userId() ?: return NotificationPreferences()
        return rest.from(TABLE).select(NotificationPreferences.COLUMNS).eq("user_id", user)
            .decodeList<NotificationPreferences>().firstOrNull() ?: NotificationPreferences()
    }

    override suspend fun save(preferences: NotificationPreferences) {
        rest.from(TABLE).upsert(preferences.toJson(), onConflict = "user_id").execute()
    }

    private companion object {
        const val TABLE = "notification_preferences"
    }
}
