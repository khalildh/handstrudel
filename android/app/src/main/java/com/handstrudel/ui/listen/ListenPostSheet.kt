package com.handstrudel.ui.listen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.BuildConfig
import com.handstrudel.social.listen.ListenConsent
import com.handstrudel.social.listen.ListenPostState
import com.handstrudel.social.listen.ListenStrings
import com.handstrudel.social.listen.ListenTags
import com.handstrudel.social.listen.LiveListenService
import com.handstrudel.ui.social.ProfileActionButton
import com.handstrudel.ui.social.SocialMaterialTheme
import com.handstrudel.ui.social.rememberSocial
import com.handstrudel.ui.theme.IosSwitch
import com.handstrudel.ui.theme.LocalStudioPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * The owner post menu's "Listen" sheet (spec 3.2). Loads the post's state on appear:
 * play-alongs say they are never included; with the account setting turned off (it is on by
 * default: no `listen_preferences` row means included) it points to Listen
 * settings; otherwise "Include this post in Listen" PATCHes `listen_excluded`, reverting with
 * "Couldn't save. Try again." when no row changed or the call failed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ListenPostSheet(video: UUID, onDismiss: () -> Unit) {
    val social = rememberSocial() ?: return
    val p = LocalStudioPalette.current
    val scope = rememberCoroutineScope()
    val service = remember { LiveListenService(social.rest, BuildConfig.VERSION_NAME) }
    var post by remember { mutableStateOf<ListenPostState?>(null) }
    var accountOn by remember { mutableStateOf(ListenConsent.ACCOUNT_DEFAULT) }
    var loading by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var showSettings by remember { mutableStateOf(false) }

    suspend fun load() {
        loading = true
        loadFailed = false
        try {
            val user = social.auth.userId.value ?: throw IllegalStateException("signed out")
            post = service.postState(video)
            accountOn = service.includePosts(user)
            if (post == null) loadFailed = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadFailed = true
        } finally { loading = false }
    }
    LaunchedEffect(video) { load() }

    SocialMaterialTheme {
        ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = p.background) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(ListenStrings.POST_MENU_ITEM, color = p.ink, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                val state = post
                Box(Modifier.widthIn(max = 520.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator(color = p.accent)
                        loadFailed || state == null -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("${ListenStrings.ERROR_BODY}", color = p.muted, fontSize = 15.sp)
                            ProfileActionButton(ListenStrings.TRY_AGAIN, onClick = { scope.launch { load() } }, modifier = Modifier.fillMaxWidth())
                        }
                        ListenConsent.postSheet(state, accountOn) == ListenConsent.PostSheet.PLAY_ALONG -> Text(ListenStrings.POST_PLAY_ALONG, color = p.ink, fontSize = 16.sp)
                        ListenConsent.postSheet(state, accountOn) == ListenConsent.PostSheet.ACCOUNT_OFF -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(ListenStrings.POST_ACCOUNT_OFF, color = p.ink, fontSize = 16.sp)
                            ProfileActionButton(ListenStrings.OPEN_SETTINGS, onClick = { showSettings = true }, modifier = Modifier.fillMaxWidth())
                        }
                        else -> Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(value = !state.excluded, enabled = !saving, role = Role.Switch) { include ->
                                    val before = state
                                    post = state.copy(excluded = !include)
                                    saving = true
                                    message = null
                                    scope.launch {
                                        try {
                                            service.setPostExcluded(video, !include)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            post = before
                                            message = ListenStrings.SAVE_FAILED
                                        } finally { saving = false }
                                    }
                                }
                                .testTag(ListenTags.POST_TOGGLE),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(ListenStrings.POST_TOGGLE, color = p.ink, fontSize = 17.sp, modifier = Modifier.weight(1f).padding(end = 12.dp))
                            IosSwitch(checked = !state.excluded, onCheckedChange = null, enabled = !saving)
                        }
                    }
                }
                message?.let { Text(it, color = p.recording, fontSize = 14.sp) }
            }
        }
    }
    if (showSettings) {
        ListenSettingsScreen(onDismiss = {
            showSettings = false
            scope.launch { load() }
        })
    }
}
