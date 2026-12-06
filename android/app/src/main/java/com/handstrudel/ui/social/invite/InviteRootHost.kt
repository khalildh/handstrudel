package com.handstrudel.ui.social.invite

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.handstrudel.social.invite.GrowthServices
import com.handstrudel.social.invite.InviteText
import com.handstrudel.ui.social.SocialMaterialTheme
import kotlinx.coroutines.launch

/**
 * "The app came back to the foreground", from lifecycle events (iOS `scenePhase == .active`).
 * Only a resume that follows a pause counts: the launch's own first resume, and the events
 * replayed to a newly added observer, are covered by the account change in [InviteRootHost].
 */
internal class ForegroundReturn(private val onReturn: () -> Unit) {
    private var paused = false

    fun onEvent(event: Lifecycle.Event) {
        when (event) {
            Lifecycle.Event.ON_PAUSE -> paused = true
            Lifecycle.Event.ON_RESUME -> if (paused) {
                paused = false
                onReturn()
            }
            else -> Unit
        }
    }
}

/**
 * iOS `InviteRewardsModifier` (`.inviteRewards(auth:)` on the app root): wires redemption of a
 * saved code, the reward sheet and the "Invite" alert into the app (1.0.2 #113). Owner: growth.
 * Composed for the whole life of the UI by `GrowthSlots.RootHost`; nothing when social is not
 * configured.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun InviteRootHost() {
    val growth = GrowthServices.current ?: return
    val invites = growth.invites
    val auth = growth.social.auth
    val userId by auth.userId.collectAsState()
    val profile by auth.profile.collectAsState()
    val needsSetup by auth.needsProfileSetupFlow.collectAsState()
    // iOS `auth.isSignedIn && auth.profile != nil && !auth.needsProfileSetup`.
    val ready = userId != null && profile != null && !needsSetup

    // The account changed or finished setup: redeem a saved code, load the tally, look for rewards.
    LaunchedEffect(userId, ready) { invites.accountChanged(userId, ready) }

    // Coming back to the foreground (iOS `scenePhase == .active`): a friend may have posted meanwhile.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val isReady by rememberUpdatedState(ready)
    DisposableEffect(lifecycle) {
        val foreground = ForegroundReturn { if (isReady) scope.launch { invites.refreshRewards() } }
        val observer = LifecycleEventObserver { _, event -> foreground.onEvent(event) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val celebration by invites.celebration.collectAsState()
    celebration?.let { shown ->
        InviteRewardSheet(
            celebration = shown,
            onDone = { invites.finishCelebration(shown) },
            onDismiss = { invites.dismissCelebration() },
        )
    }

    val notice by invites.notice.collectAsState()
    notice?.let { text ->
        SocialMaterialTheme {
            AlertDialog(
                onDismissRequest = { invites.dismissNotice() },
                confirmButton = {
                    TextButton(onClick = { invites.dismissNotice() }, modifier = Modifier.testTag("invite-notice-ok")) { Text("OK") }
                },
                title = { Text(InviteText.ALERT_TITLE) },
                text = { Text(text, modifier = Modifier.testTag("invite-notice")) },
                modifier = Modifier.semantics { testTagsAsResourceId = true },
            )
        }
    }
}
