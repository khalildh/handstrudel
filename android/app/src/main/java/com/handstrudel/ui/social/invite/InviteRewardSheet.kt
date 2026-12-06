package com.handstrudel.ui.social.invite

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.WavingHand
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.social.invite.InviteCelebration
import com.handstrudel.social.invite.InviteText
import com.handstrudel.ui.social.StudioActionButton
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioFonts
import kotlin.math.cos
import kotlin.math.sin

/**
 * iOS `InviteRewardSheet`: "A week of HandStrudel+ is yours", shown once a reward has landed
 * (1.0.2 #113). Owner: growth. [onDone] is "Start playing" (marks the reward seen);
 * [onDismiss] is closing the sheet any other way (the reward stays unseen, like iOS).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun InviteRewardSheet(celebration: InviteCelebration, onDone: () -> Unit, onDismiss: () -> Unit) {
    val p = LocalStudioPalette.current
    val view = LocalView.current
    val appear = remember(celebration.id) { Animatable(0f) }
    LaunchedEffect(celebration.id) {
        // iOS `UINotificationFeedbackGenerator().notificationOccurred(.success)`.
        view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
        // iOS `.spring(response: 0.6, dampingFraction: 0.6)`.
        appear.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 110f))
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.statusBarsPadding(),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = p.background,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp).padding(bottom = 12.dp)
                .semantics { testTagsAsResourceId = true }.testTag("invite-reward"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            val progress = appear.value
            Box(Modifier.fillMaxWidth().height(190.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                for (i in 0 until 8) {
                    val angle = i * Math.PI / 4
                    Icon(
                        SPARKLES[i % SPARKLES.size], null, tint = p.accent.copy(alpha = 0.8f),
                        modifier = Modifier
                            .offset(x = (cos(angle) * 78 * progress).dp, y = (sin(angle) * 78 * progress).dp)
                            .size(20.dp).alpha(progress.coerceIn(0f, 1f)),
                    )
                }
                Icon(
                    Icons.Filled.CardGiftcard, null, tint = p.accent,
                    modifier = Modifier.size(62.dp).scale(0.4f + 0.6f * progress),
                )
            }
            Text(
                InviteText.REWARD_TITLE, color = p.ink, fontSize = 22.sp, lineHeight = 28.sp, fontFamily = StudioFonts.Serif,
                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() }.testTag("invite-reward-title"),
            )
            Text(
                celebration.message, color = p.muted, fontSize = 17.sp, lineHeight = 22.sp, textAlign = TextAlign.Center,
                modifier = Modifier.testTag("invite-reward-message"),
            )
            celebration.expiryText()?.let {
                Text(it, color = p.muted, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
            }
            StudioActionButton(InviteText.REWARD_DONE, onClick = onDone, modifier = Modifier.testTag("invite-reward-done"))
        }
    }
}

private val SPARKLES = listOf(Icons.Filled.AutoAwesome, Icons.Filled.MusicNote, Icons.Filled.Star, Icons.Filled.WavingHand)
