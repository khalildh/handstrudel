package com.handstrudel.ui.social.daily

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.app.LocalAppServices
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.daily.DailySoundText
import com.handstrudel.social.daily.StreakThemeLoanCoordinator
import com.handstrudel.ui.social.sound.rememberDiscovery
import com.handstrudel.ui.theme.LocalStudioPalette

/**
 * iOS `DailyTakeHint`: shown while posting when the take will count toward today's streak.
 * Takes only count when the playable preset is shared with the post ([sharesPreset]).
 */
@Composable
fun DailyTakeHint(setup: SoundSetup?, sharesPreset: Boolean, modifier: Modifier = Modifier) {
    val discovery = rememberDiscovery() ?: return
    val store = discovery.daily
    // Read so the hint follows the day's sound as it loads or changes.
    val payload by store.payload.collectAsState()
    if (payload == null || !store.isTodaysSound(setup)) return
    val p = LocalStudioPalette.current
    val text = DailySoundText.takeHint(sharesPreset)
    Row(
        modifier.testTag("daily-take-hint").clearAndSetSemantics { contentDescription = text },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            if (sharesPreset) Icons.Filled.LocalFireDepartment else Icons.Outlined.LocalFireDepartment, null,
            tint = p.ink, modifier = Modifier.size(15.dp),
        )
        Text(text, color = p.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * The daily sound's effects that belong to the UI, composed at the root for its whole life
 * (iOS `ContentView`'s `.task(id: auth.userId)` and `.onReceive($themeLoan)`): the refresh on
 * account change, and the streak's hand theme loan. The refresh after a published post does not
 * need the UI; it runs for the life of the process (`DiscoveryServices.start`).
 */
@Composable
fun DailyRootEffects() {
    val discovery = rememberDiscovery() ?: return
    val services = LocalAppServices.current
    val daily = discovery.daily
    val userId by services.auth.userId.collectAsState()
    val authReady by discovery.authInitialized.collectAsState()

    // Until the saved session is restored, a null user is not "signed out" yet.
    LaunchedEffect(userId, authReady) {
        if (!authReady) return@LaunchedEffect
        if (userId == null) daily.clear()
        daily.refresh(viewer = userId, maxAgeSeconds = 30.0)
    }

    LaunchedEffect(discovery, services) {
        StreakThemeLoanCoordinator(
            daily = daily,
            memory = discovery.loanMemory,
            store = services.store,
            selectedTheme = { services.engine.selectedHandTheme.value },
            setTheme = services.engine::setHandTheme,
            elapsedMs = SystemClock::elapsedRealtime,
            wallClockMs = System::currentTimeMillis,
        ).run()
    }
}
