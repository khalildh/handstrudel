package com.handstrudel.ui.slots

import androidx.compose.runtime.Composable

/**
 * Places in other owners' screens where platform's 1.0.2 features appear (seam S2,
 * docs/android-1.0.2-parity.md 3.2). Owner: platform. The signatures are frozen.
 * Stubs: no Notifications row and an empty sheet, so the app looks like 1.0.1.
 */
object PlatformSlots {
    /**
     * The account menu shows "Notifications" only when true. Platform returns
     * `PushConfig.isConfigured`: a build without Firebase values can never receive a push.
     */
    val notificationsAvailable: Boolean get() = false

    /**
     * The Notifications settings sheet (iOS `NotificationSettingsView`). Hosted by growth's
     * `AccountTab.kt` for `AccountSheet.NOTIFICATIONS`; the call is already placed.
     */
    @Composable
    fun NotificationSettingsSheet(onDismiss: () -> Unit) {
    }
}
