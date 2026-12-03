package com.handstrudel.ui.social.daily

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.social.daily.DailySoundText
import com.handstrudel.social.daily.DailyStreakProfile
import com.handstrudel.ui.social.sound.rememberDiscovery
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioFonts
import kotlinx.coroutines.CancellationException

/**
 * iOS `DailyStreakProfileStrip` (`stats.dailyStreakStrip(username:)`): the streak line on a
 * creator profile — current, best and earned badges. Nothing until the creator has a streak
 * to show (`best > 0`), and nothing when the lookup fails.
 */
@Composable
fun DailyStreakStrip(username: String?, modifier: Modifier = Modifier) {
    val discovery = rememberDiscovery() ?: return
    val name = username?.takeIf { it.isNotEmpty() } ?: return
    val streak by produceState<DailyStreakProfile?>(null, discovery, name) {
        // iOS `try?`.
        value = try {
            discovery.dailyService.profileStreak(name)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    val shown = streak?.takeIf { it.best > 0 } ?: return
    val p = LocalStudioPalette.current
    Row(
        modifier.fillMaxWidth().testTag("profile-daily-streak").semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            Icons.Filled.LocalFireDepartment, null, tint = if (shown.current > 0) p.accent else p.muted,
            modifier = Modifier.size(17.dp),
        )
        Text(
            DailySoundText.profileStreak(shown.current), color = p.ink, fontSize = 15.sp,
            fontFamily = StudioFonts.Mono, fontWeight = FontWeight.SemiBold,
        )
        Text(DailySoundText.best(shown.best), color = p.muted, fontSize = 12.sp, fontFamily = StudioFonts.Mono)
        Spacer(Modifier.weight(1f))
        DailyBadgeRow(shown.badges, showsUnearned = false)
    }
}
