package com.handstrudel.ui.listen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.BuildConfig
import com.handstrudel.social.listen.ListenConsent
import com.handstrudel.social.listen.ListenStrings
import com.handstrudel.social.listen.ListenTags
import com.handstrudel.social.listen.LiveListenService
import com.handstrudel.ui.social.SocialMaterialTheme
import com.handstrudel.ui.social.SocialScreen
import com.handstrudel.ui.social.rememberSocial
import com.handstrudel.ui.theme.GroupedCell
import com.handstrudel.ui.theme.GroupedFooter
import com.handstrudel.ui.theme.IosGrouped
import com.handstrudel.ui.theme.IosSwitch
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.iosLight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Account → Listen (spec 3.2), on the `NotificationSettingsScreen` template: "Include my posts in
 * Listen" (on by default: Listen is opt-out), disabled until loaded; a failed load or save shows an alert and the toggle reverts.
 */
@Composable
internal fun ListenSettingsScreen(onDismiss: () -> Unit) {
    val social = rememberSocial()
    if (social == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val p = LocalStudioPalette.current
    val light = iosLight()
    val service = remember { LiveListenService(social.rest, BuildConfig.VERSION_NAME) }
    val userId by social.auth.userId.collectAsState()
    var include by remember { mutableStateOf(ListenConsent.ACCOUNT_DEFAULT) }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(userId) {
        loaded = false
        val user = userId ?: return@LaunchedEffect
        try {
            include = service.includePosts(user)
            loaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = ListenStrings.ERROR_BODY
        }
    }

    fun set(value: Boolean) {
        if (!loaded || saving) return
        val before = include
        include = value
        saving = true
        // The process-wide social scope: closing the screen right after a change keeps it.
        social.scope.launch {
            try {
                service.setIncludePosts(value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                include = before
                failed = ListenStrings.SAVE_FAILED
            } finally { saving = false }
        }
    }

    SocialScreen(ListenStrings.SETTINGS_TITLE, onDismiss, background = IosGrouped.background(light)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 20.dp, bottom = 20.dp)) {
            GroupedCell(0, 1) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(value = include, enabled = loaded && !saving, role = Role.Switch) { set(it) }
                        .testTag(ListenTags.SETTINGS_TOGGLE)
                        .alpha(if (loaded) 1f else 0.5f)
                        .padding(horizontal = IosGrouped.CellInset, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(ListenStrings.SETTINGS_TOGGLE, color = p.ink, fontSize = 17.sp, modifier = Modifier.weight(1f).padding(end = 12.dp))
                    IosSwitch(checked = include, onCheckedChange = null, enabled = loaded && !saving)
                }
            }
            GroupedFooter(ListenStrings.SETTINGS_FOOTER)
        }
    }

    failed?.let { message ->
        SocialMaterialTheme {
            AlertDialog(
                onDismissRequest = { failed = null },
                title = { Text(message) },
                confirmButton = { TextButton(onClick = { failed = null }) { Text("OK") } },
            )
        }
    }
}
