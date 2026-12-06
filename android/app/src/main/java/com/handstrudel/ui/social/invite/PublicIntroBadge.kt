package com.handstrudel.ui.social.invite

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.social.invite.GrowthServices
import com.handstrudel.social.invite.IntroStats
import com.handstrudel.social.invite.InviteManager
import com.handstrudel.ui.theme.LocalStudioPalette
import java.util.UUID

/** iOS `IntroBadgeChip`: "Connector · 12 intros" in an accent capsule. */
@Composable
fun IntroBadgeChip(text: String, modifier: Modifier = Modifier) {
    val p = LocalStudioPalette.current
    Row(
        modifier.clip(CircleShape).background(p.accent.copy(alpha = 0.15f)).padding(horizontal = 9.dp, vertical = 5.dp).testTag("intro-badge"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.WorkspacePremium, null, tint = p.accent, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, color = p.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/**
 * iOS `PublicIntroBadge`: a creator's public intro badge (1.0.2 #113). Names stay private; only
 * the count and the badge are public. Renders nothing until the stats say there is a badge.
 */
@Composable
fun PublicIntroBadge(userId: UUID, modifier: Modifier = Modifier) {
    val rest = GrowthServices.current?.social?.rest ?: return
    var stats by remember(userId) { mutableStateOf<IntroStats?>(null) }
    LaunchedEffect(userId) { stats = InviteManager.introStats(rest, userId) }
    stats?.badgeText?.let { IntroBadgeChip(it, modifier) }
}
