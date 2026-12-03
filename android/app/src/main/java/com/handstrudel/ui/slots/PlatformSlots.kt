package com.handstrudel.ui.slots

import androidx.compose.runtime.Composable
import com.handstrudel.push.PushConfig
import com.handstrudel.ui.settings.NotificationSettingsScreen

/**
 * Places in other owners' screens where platform's 1.0.2 features appear (seam S2,
 * docs/android-1.0.2-parity.md 3.2). Owner: platform. The signatures are frozen.
 */
object PlatformSlots {
    /**
     * The account menu shows "Notifications" only when true: a build without Firebase values
     * can never receive a push, so it looks like 1.0.1 there.
     */
    val notificationsAvailable: Boolean get() = PushConfig.isConfigured

    /**
     * The Notifications settings sheet (iOS `NotificationSettingsView`). Hosted by growth's
     * `AccountTab.kt` for `AccountSheet.NOTIFICATIONS`; the call is already placed.
     */
    @Composable
    fun NotificationSettingsSheet(onDismiss: () -> Unit) {
        NotificationSettingsScreen(onDismiss)
    }
}
