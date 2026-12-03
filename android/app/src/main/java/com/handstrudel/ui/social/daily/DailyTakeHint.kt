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
import com.handstrudel.capture.PostEvents
import com.handstrudel.models.SoundSetup
import com.handstrudel.models.handTheme
import com.handstrudel.social.daily.DailySoundText
import com.handstrudel.social.daily.StreakThemeLoanRules
import com.handstrudel.ui.social.sound.rememberDiscovery
import com.handstrudel.ui.theme.LocalStudioPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine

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
 * The daily sound's app-wide effects, composed at the root for the whole life of the UI
 * (iOS `ContentView`'s `.task(id: auth.userId)` and `.onReceive($themeLoan)`): the refresh on
 * account change and after a post, and the streak's hand theme loan.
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

    // A published post may be today's take; the server counted it, so read the streak again.
    LaunchedEffect(daily) {
        PostEvents.published.collect { daily.refresh(viewer = services.auth.userId.value) }
    }

    LaunchedEffect(discovery, services) {
        /** The loan on [endedThemeId] is over: leave that theme unless the player owns it. */
        fun fallBack(endedThemeId: String?) {
            // TODO(store): expose "the customer's entitlements were loaded at least once" on
            // StoreGate/StoreState. When a loan ended while the app was closed, this check can run
            // at launch before the store knows what is owned, and a player who owns the lent theme
            // would be moved off it once.
            val selected = handTheme(services.engine.selectedHandTheme.value)
            StreakThemeLoanRules.fallback(selected, endedThemeId) { theme ->
                services.store.isThemeUnlocked(theme.id, theme.isPremium, theme.packId)
            }?.let(services.engine::setHandTheme)
        }
        combine(daily.themeLoan, daily.themeLoanResolved, ::Pair).collectLatest { (loan, resolved) ->
            services.store.setStreakThemeLoan(loan)
            // Before the first load a null loan only means nobody asked the server yet.
            if (!resolved) return@collectLatest
            fallBack(discovery.loanMemory.update(loan?.themeId))
            if (loan != null) {
                // The week runs out with the app open (the loan is timed on the uptime clock).
                while (true) {
                    val left = loan.expiresAtElapsedMs - SystemClock.elapsedRealtime()
                    if (left <= 0) break
                    delay(minOf(left, 60_000L))
                }
                fallBack(discovery.loanMemory.update(null))
            }
        }
    }
}
