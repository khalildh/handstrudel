package com.handstrudel.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.handstrudel.push.NotificationPreferences
import com.handstrudel.push.NotificationSettingsModel
import com.handstrudel.push.PlatformServices
import com.handstrudel.push.PushAuthorization
import com.handstrudel.ui.social.SocialMaterialTheme
import com.handstrudel.ui.social.SocialScreen
import com.handstrudel.ui.social.rememberSocial
import com.handstrudel.ui.theme.GroupedCell
import com.handstrudel.ui.theme.GroupedFooter
import com.handstrudel.ui.theme.GroupedHeader
import com.handstrudel.ui.theme.IosGrouped
import com.handstrudel.ui.theme.IosSwitch
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.iosLight

/** The sheet's fixed copy (iOS `NotificationSettingsView`; "iPhone" reads "device" / "Settings" here). */
object NotificationSettingsCopy {
    const val TITLE = "Notifications"
    const val OFF = "Notifications are off for HandStrudel."
    const val OPEN_SETTINGS = "Open Settings"
    const val TURN_ON = "Turn on notifications"
    const val ON = "Notifications are on"
    const val FOOTER = "Choose which activity sends a notification to this device."
    const val SECTION = "Notify me about"
    const val SIGNED_OUT = "Sign in to get notified about activity on your posts."
    const val FAILED_TITLE = "Couldn't update notification settings"
    const val FAILED_MESSAGE = "Check your connection and try again."
}

/**
 * Account → Notifications (iOS `NotificationSettingsView`). Shown through
 * `PlatformSlots.NotificationSettingsSheet`, and only in builds with Firebase values.
 */
@Composable
fun NotificationSettingsScreen(onDismiss: () -> Unit) {
    val platform = PlatformServices.current
    val social = rememberSocial()
    if (platform == null || social == null) {
        // The account menu hides the row in this case; never leave its host with a stuck sheet.
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val push = platform.push
    val p = LocalStudioPalette.current
    val light = iosLight()
    val context = LocalContext.current
    // Saves run in the process-wide social scope, so closing the sheet right after a change
    // does not drop it (iOS saves in an unstructured task).
    val model = remember { NotificationSettingsModel(platform.notificationPreferences, social.scope) }
    val authorization by push.authorization.collectAsState()
    val signedIn = social.auth.userId.collectAsState().value != null
    val preferences by model.preferences.collectAsState()
    val loaded by model.loaded.collectAsState()
    val failed by model.failed.collectAsState()

    LaunchedEffect(Unit) {
        push.refreshAuthorization()
        if (signedIn) model.load()
    }
    // Back from the system settings: the permission may have changed.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { push.refreshAuthorization() }

    SocialScreen(NotificationSettingsCopy.TITLE, onDismiss, background = IosGrouped.background(light)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 20.dp, bottom = 20.dp).testTag("notification-settings")) {
            when (authorization) {
                PushAuthorization.DENIED -> {
                    GroupedCell(0, 2) { RowText(NotificationSettingsCopy.OFF, p.ink) }
                    GroupedCell(1, 2) {
                        RowText(
                            NotificationSettingsCopy.OPEN_SETTINGS, p.accent,
                            Modifier.clickable { openNotificationSettings(context) }.testTag("notification-open-settings"),
                        )
                    }
                }
                PushAuthorization.NOT_ASKED -> GroupedCell(0, 1) {
                    RowText(
                        NotificationSettingsCopy.TURN_ON, p.accent,
                        Modifier.clickable { push.requestPermission() }.testTag("notification-turn-on"),
                    )
                }
                PushAuthorization.ON -> GroupedCell(0, 1) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = IosGrouped.CellInset, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(Icons.Outlined.NotificationsActive, null, tint = p.accent, modifier = Modifier.size(22.dp))
                        Text(NotificationSettingsCopy.ON, color = p.ink, fontSize = 17.sp)
                    }
                }
            }
            GroupedFooter(NotificationSettingsCopy.FOOTER)
            Spacer(Modifier.height(35.dp))

            if (signedIn) {
                GroupedHeader(NotificationSettingsCopy.SECTION)
                val toggles = NotificationPreferences.Toggle.entries
                toggles.forEachIndexed { index, toggle ->
                    GroupedCell(index, toggles.size) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .toggleable(value = preferences[toggle], enabled = loaded, role = Role.Switch) { model.set(toggle, it) }
                                .testTag(toggle.testTag)
                                .alpha(if (loaded) 1f else 0.5f)
                                .padding(horizontal = IosGrouped.CellInset, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(toggle.title, color = p.ink, fontSize = 17.sp)
                                Text(toggle.detail, color = IosGrouped.secondaryLabel(light), fontSize = 12.sp)
                            }
                            IosSwitch(checked = preferences[toggle], onCheckedChange = null, enabled = loaded)
                        }
                    }
                }
            } else {
                GroupedCell(0, 1) { RowText(NotificationSettingsCopy.SIGNED_OUT, p.ink) }
            }
        }
    }

    if (failed) {
        SocialMaterialTheme {
            AlertDialog(
                onDismissRequest = model::dismissFailure,
                title = { Text(NotificationSettingsCopy.FAILED_TITLE) },
                text = { Text(NotificationSettingsCopy.FAILED_MESSAGE) },
                confirmButton = {
                    TextButton(onClick = model::dismissFailure, modifier = Modifier.testTag("notification-settings-failed-ok")) { Text("OK") }
                },
            )
        }
    }
}

@Composable
private fun RowText(text: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    Text(
        text, color = color, fontSize = 17.sp,
        modifier = modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = IosGrouped.CellInset, vertical = 11.dp),
    )
}

/** The app's page in the system notification settings (iOS opens the app's Settings page). */
private fun openNotificationSettings(context: Context) {
    val notifications = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(notifications)
    } catch (_: Exception) {
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(details) }
    }
}
