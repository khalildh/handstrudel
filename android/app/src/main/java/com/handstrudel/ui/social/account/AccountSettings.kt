package com.handstrudel.ui.social.account

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.app.AppAnalyticsEvent
import com.handstrudel.app.LocalAppServices
import com.handstrudel.social.SocialConfig
import com.handstrudel.social.moderation.ModerationText
import com.handstrudel.ui.slots.PlatformSlots
import com.handstrudel.ui.social.SocialMaterialTheme
import com.handstrudel.ui.social.SocialScreen
import com.handstrudel.ui.social.openPlayListing
import com.handstrudel.ui.social.openUrl
import com.handstrudel.ui.theme.LocalStudioPalette

/** Which account sheet the gear menu opened. */
enum class AccountSheet { APPEARANCE, USAGE_ANALYTICS, NOTIFICATIONS, BLOCKED, DELETE_ACCOUNT, MODERATION, LISTEN }

/**
 * iOS `ProfileView.header` menu: Appearance, Usage Analytics, Notifications, (signed in) Blocked
 * users, Sign out, Delete account…, (moderators) Moderation, Community Guidelines, Terms of Use,
 * Write a review, Get help.
 * Notifications (1.0.2) only shows when push can work in this build (`PlatformSlots`).
 * Moderation (1.0.2 #119) only shows to a signed-in moderator ([isModerator], `ModerationAccess`).
 */
@Composable
fun AccountSettingsMenu(signedIn: Boolean, onOpen: (AccountSheet) -> Unit, onSignOut: () -> Unit, isModerator: Boolean = false) {
    val p = LocalStudioPalette.current
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = "Account settings" }.testTag("account-settings")) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(p.surface).border(1.dp, p.border, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Settings, null, tint = p.ink)
            }
        }
        SocialMaterialTheme {
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                fun go(action: () -> Unit) { open = false; action() }
                DropdownMenuItem(text = { Text("Appearance") }, trailingIcon = { Icon(Icons.Outlined.Palette, null) }, onClick = { go { onOpen(AccountSheet.APPEARANCE) } })
                DropdownMenuItem(text = { Text("Usage Analytics") }, trailingIcon = { Icon(Icons.Outlined.BarChart, null) }, onClick = { go { onOpen(AccountSheet.USAGE_ANALYTICS) } })
                // 1.0.2 (platform's sheet, placed by the seams commit; `profile-notifications` is an Android-only tag).
                if (PlatformSlots.notificationsAvailable) {
                    DropdownMenuItem(text = { Text("Notifications") }, trailingIcon = { Icon(Icons.Outlined.Notifications, null) },
                        onClick = { go { onOpen(AccountSheet.NOTIFICATIONS) } }, modifier = Modifier.testTag("profile-notifications"))
                }
                // docs/listen.md 3.2: only with `listen.creator_controls || listen.enabled`.
                com.handstrudel.ui.slots.ListenSlots.SettingsRow(signedIn) { go { onOpen(AccountSheet.LISTEN) } }
                if (signedIn) {
                    DropdownMenuItem(text = { Text("Blocked users") }, onClick = { go { onOpen(AccountSheet.BLOCKED) } }, modifier = Modifier.testTag("menu-blocked-users"))
                    DropdownMenuItem(text = { Text("Sign out") }, onClick = { go(onSignOut) }, modifier = Modifier.testTag("menu-sign-out"))
                    DropdownMenuItem(text = { Text("Delete account…", color = p.recording) }, onClick = { go { onOpen(AccountSheet.DELETE_ACCOUNT) } },
                        modifier = Modifier.testTag("menu-delete-account"))
                }
                if (signedIn && isModerator) {
                    DropdownMenuItem(text = { Text(ModerationText.MENU_ROW) }, trailingIcon = { Icon(Icons.Outlined.Shield, null) },
                        onClick = { go { onOpen(AccountSheet.MODERATION) } }, modifier = Modifier.testTag("profile-moderation"))
                }
                DropdownMenuItem(text = { Text("Community Guidelines") }, onClick = { go { openUrl(context, SocialConfig.GUIDELINES_URL) } })
                DropdownMenuItem(text = { Text("Terms of Use") }, onClick = { go { openUrl(context, SocialConfig.TERMS_URL) } })
                HorizontalDivider()
                DropdownMenuItem(text = { Text("Write a review") }, trailingIcon = { Icon(Icons.Outlined.StarOutline, null) }, onClick = { go { openPlayListing(context) } })
                DropdownMenuItem(text = { Text("Get help") }, trailingIcon = { Icon(Icons.AutoMirrored.Outlined.HelpOutline, null) }, onClick = { go { openUrl(context, SocialConfig.SUPPORT_URL) } })
            }
        }
    }
}

