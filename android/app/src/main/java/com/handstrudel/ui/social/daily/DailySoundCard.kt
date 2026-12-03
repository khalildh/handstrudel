package com.handstrudel.ui.social.daily

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.app.Funnel
import com.handstrudel.app.LocalAppServices
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.daily.DailySound
import com.handstrudel.social.daily.DailySoundPayload
import com.handstrudel.social.daily.DailySoundStore
import com.handstrudel.social.daily.DailySoundText
import com.handstrudel.social.daily.DailyStreak
import com.handstrudel.social.data.ProfileImageStore
import com.handstrudel.social.model.Video
import com.handstrudel.ui.nav.Destination
import com.handstrudel.ui.nav.LocalAppNavigator
import com.handstrudel.ui.social.ProfileImage
import com.handstrudel.ui.social.feed.CreatorVideoSheet
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.social.feed.start
import com.handstrudel.ui.social.sound.rememberDiscovery
import com.handstrudel.ui.social.sound.rememberSoundLocked
import com.handstrudel.ui.studio.common.StudioActionButton
import com.handstrudel.ui.studio.common.StudioSettingsPanel
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioFonts
import com.handstrudel.ui.theme.StudioIcons
import kotlinx.coroutines.delay

/**
 * The tap on "Play today's sound" / "Unlock & play today's sound": counted as
 * `daily_sound_opened`, then started.
 */
internal fun playTodaysSound(setup: SoundSetup, onStart: (PerformanceStart) -> Unit) {
    Funnel.dailySoundOpened()
    onStart(PerformanceStart.Preset(setup))
}

/**
 * iOS `DailySoundCard`: "Today's sound" at the top of the Music home — the featured sound and
 * its creator, a countdown to the 00:00 UTC rollover, today's takes and the player's streak.
 * Shows nothing while social is unconfigured or the server has no sound for today.
 */
@Composable
fun DailySoundCard(modifier: Modifier = Modifier) {
    val discovery = rememberDiscovery() ?: return
    val services = LocalAppServices.current
    val navigator = LocalAppNavigator.current
    val store = discovery.daily
    val userId by services.auth.userId.collectAsState()
    val authReady by discovery.authInitialized.collectAsState()
    val payload by store.payload.collectAsState()
    var watching by remember { mutableStateOf<Video?>(null) }

    // The root effects load it at launch and on sign-in; this refreshes when the card reappears.
    LaunchedEffect(userId, authReady) { if (authReady) store.refresh(viewer = userId, maxAgeSeconds = 5.0) }

    val today = payload
    val sound = today?.sound
    if (today != null && sound != null) {
        val timeLeft = rememberTimeLeft(store, today)
        // The day rolled over with the card on screen: fetch the new sound.
        val ended = timeLeft == 0.0
        LaunchedEffect(ended) { if (ended) store.refresh(viewer = userId) }
        val locked = rememberSoundLocked(sound.setup)
        Card(
            today, sound, timeLeft, locked, modifier,
            onPlay = { setup -> playTodaysSound(setup) { navigator.start(it) } },
            onWatch = { watching = it },
            onSignIn = { navigator.select(Destination.Account) },
        )
    }

    watching?.let { video ->
        val takes = payload?.takes.orEmpty()
        key(video.id) {
            CreatorVideoSheet(
                video,
                onDismiss = { watching = null },
                // iOS closes the post first, then opens the sound or the play-along.
                onStart = { watching = null; navigator.start(it) },
                playlist = if (takes.any { it.id == video.id }) takes else emptyList(),
            )
        }
    }
}

/**
 * `store.timeLeft`, read again every 30 s (iOS `TimelineView(.periodic(from: .now, by: 30))`)
 * and whenever a new payload arrives.
 */
@Composable
private fun rememberTimeLeft(store: DailySoundStore, payload: DailySoundPayload): Double? =
    produceState(store.timeLeft, store, payload) {
        while (true) {
            value = store.timeLeft
            delay(30_000)
        }
    }.value

@Composable
private fun Card(
    payload: DailySoundPayload,
    sound: DailySound,
    timeLeft: Double?,
    locked: Boolean,
    modifier: Modifier,
    onPlay: (SoundSetup) -> Unit,
    onWatch: (Video) -> Unit,
    onSignIn: () -> Unit,
) {
    val p = LocalStudioPalette.current
    StudioSettingsPanel(modifier.testTag("daily-sound-card")) {
        val glow = listOf(p.glow.copy(alpha = 0.35f), p.surface.copy(alpha = 0f))
        Column(
            // iOS: a gradient from the top trailing corner to the centre, behind the content.
            Modifier.fillMaxWidth().drawBehind {
                drawRect(Brush.linearGradient(glow, start = Offset(size.width, 0f), end = Offset(size.width / 2, size.height / 2)))
            }.padding(17.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Header(timeLeft)
            Details(sound, onWatch)
            val setup = sound.setup
            if (setup != null) {
                StudioActionButton(Modifier.testTag("daily-play-sound"), onClick = { onPlay(setup) }) {
                    Spacer(Modifier.weight(1f))
                    Icon(if (locked) Icons.Filled.LockOpen else Icons.Filled.PlayArrow, null, tint = p.onAccent, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(DailySoundText.playButton(locked), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = p.onAccent)
                    Spacer(Modifier.weight(1f))
                }
            } else {
                Text(DailySoundText.UPDATE_APP, fontSize = 13.sp, color = p.muted)
            }
            Takes(payload, onWatch)
            Box(Modifier.fillMaxWidth().height(1.dp).background(p.border))
            DailyStreakSummary(payload.streak, timeLeft, onSignIn)
        }
    }
}

@Composable
private fun Header(timeLeft: Double?) {
    val p = LocalStudioPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Outlined.WbSunny, null, tint = p.accent, modifier = Modifier.size(13.dp))
            Text(
                DailySoundText.EYEBROW, color = p.accent, fontSize = 11.sp, fontFamily = StudioFonts.Mono,
                fontWeight = FontWeight.SemiBold, letterSpacing = 1.6.sp,
            )
        }
        if (timeLeft != null) {
            Text(
                DailySoundText.countdown(timeLeft), color = p.muted, fontSize = 12.sp, fontFamily = StudioFonts.Mono,
                modifier = Modifier.padding(start = 8.dp).testTag("daily-time-left"),
            )
        }
    }
}

@Composable
private fun Details(sound: DailySound, onWatch: (Video) -> Unit) {
    val p = LocalStudioPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            sound.displayTitle, color = p.ink, fontSize = 28.sp, lineHeight = 34.sp, fontFamily = StudioFonts.Serif,
            modifier = Modifier.semantics { heading() }.testTag("daily-sound-title"),
        )
        sound.setup?.let { Text(it.presetDetails, color = p.muted, fontSize = 12.sp, fontFamily = StudioFonts.Mono) }
        val video = sound.video
        val username = video?.username
        if (video != null && username != null) {
            Row(
                // The tag goes first: a tag placed after `clearAndSetSemantics` is cleared with the children.
                Modifier.testTag("daily-sound-creator").heightIn(min = 32.dp).clickable(role = Role.Button) { onWatch(video) }
                    .clearAndSetSemantics { contentDescription = "Watch @$username's performance" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text("by @$username", color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Icon(StudioIcons.PlayRectangle, null, tint = p.ink, modifier = Modifier.size(14.dp))
            }
        }
        val note = sound.note
        if (!note.isNullOrEmpty()) Text(note, color = p.ink.copy(alpha = 0.85f), fontSize = 15.sp)
    }
}

@Composable
private fun Takes(payload: DailySoundPayload, onWatch: (Video) -> Unit) {
    val p = LocalStudioPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(
            DailySoundText.takeCount(payload.takeCount), fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            color = if (payload.takeCount == 0) p.muted else p.ink, modifier = Modifier.testTag("daily-take-count"),
        )
        if (payload.takes.isNotEmpty()) {
            Row(Modifier.testTag("daily-takes"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                payload.takes.take(4).forEach { take -> DailyTakeThumbnail(take) { onWatch(take) } }
            }
        }
    }
}

/** iOS `DailyTakeThumbnail`. */
@Composable
private fun DailyTakeThumbnail(video: Video, open: () -> Unit) {
    val p = LocalStudioPalette.current
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.size(width = 58.dp, height = 82.dp).clip(shape).background(p.background).border(1.dp, p.border, shape)
            .clickable(role = Role.Button, onClick = open)
            .clearAndSetSemantics { contentDescription = "Take by @${video.username ?: "creator"}" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(StudioIcons.PlayRectangle, null, tint = p.muted)
        ProfileImage(ProfileImageStore.Resource(video.thumbUrl, ProfileImageStore.Kind.THUMBNAIL), Modifier.fillMaxSize())
        Text(
            "@${video.username.orEmpty()}", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.SemiBold,
            fontFamily = StudioFonts.Mono, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.33f), Offset.Zero, blurRadius = 4f)),
            modifier = Modifier.align(Alignment.BottomStart).padding(4.dp),
        )
    }
}

/** iOS `DailyStreakSummary`: current and best streak, the week's freeze, badges and the theme loan. */
@Composable
fun DailyStreakSummary(streak: DailyStreak?, timeLeft: Double?, onSignIn: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalStudioPalette.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(9.dp)) {
        if (streak != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconLine(
                        Icons.Filled.LocalFireDepartment, DailySoundText.streakTitle(streak.current),
                        tint = if (streak.current > 0) p.accent else p.muted, color = p.ink,
                        fontSize = 17, fontWeight = FontWeight.SemiBold, mono = true, tag = "daily-streak-current",
                    )
                    Text(
                        DailySoundText.best(streak.best), color = p.muted, fontSize = 12.sp, fontFamily = StudioFonts.Mono,
                        modifier = Modifier.testTag("daily-streak-best"),
                    )
                }
                DailyBadgeRow(streak.badges)
            }
            Text(
                DailySoundText.statusLine(streak, timeLeft), fontSize = 15.sp,
                color = if (streak.postedToday) p.accent else p.ink, modifier = Modifier.testTag("daily-streak-status"),
            )
            val freeze = if (streak.freezeCovering.isEmpty()) p.muted else p.ink
            IconLine(Icons.Filled.AcUnit, DailySoundText.freezeLine(streak), tint = freeze, color = freeze, fontSize = 12, tag = "daily-streak-freeze")
            val grant = streak.themeGrant
            val theme = grant?.theme
            val next = streak.nextMilestone
            if (grant != null && theme != null) {
                val loan = DailySoundText.themeLoan(theme, grant.expiresAt)
                IconLine(
                    Icons.Filled.AutoAwesome, "${theme.emoji} $loan", tint = p.accent, color = p.accent, fontSize = 12,
                    fontWeight = FontWeight.SemiBold, spoken = "7-day reward: $loan", tag = "daily-theme-loan",
                )
            } else if (next != null) {
                Text(DailySoundText.milestoneLine(next, streak.current), color = p.muted, fontSize = 12.sp)
            }
        } else {
            IconLine(Icons.Outlined.LocalFireDepartment, DailySoundText.START_STREAK, tint = p.ink, color = p.ink, fontSize = 15)
            Text(
                DailySoundText.SIGN_IN, color = p.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.heightIn(min = 32.dp).clickable(role = Role.Button, onClick = onSignIn)
                    .padding(vertical = 6.dp).testTag("daily-streak-sign-in"),
            )
        }
    }
}

/** A SwiftUI `Label`: an icon and a line of text, read by TalkBack as one element saying [spoken]. */
@Composable
private fun IconLine(
    icon: ImageVector,
    text: String,
    tint: Color,
    color: Color,
    fontSize: Int,
    fontWeight: FontWeight = FontWeight.Normal,
    mono: Boolean = false,
    spoken: String = text,
    tag: String? = null,
) {
    Row(
        (if (tag != null) Modifier.testTag(tag) else Modifier).clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size((fontSize + 2).dp))
        Text(text, color = color, fontSize = fontSize.sp, fontWeight = fontWeight, fontFamily = if (mono) StudioFonts.Mono else null)
    }
}

/** iOS `DailyBadgeRow`: the 3, 7 and 30-day badges; earned ones are lit. */
@Composable
fun DailyBadgeRow(badges: List<Int>, modifier: Modifier = Modifier, showsUnearned: Boolean = true) {
    val p = LocalStudioPalette.current
    val capsule = RoundedCornerShape(50)
    Row(
        modifier.testTag("daily-streak-badges").clearAndSetSemantics { contentDescription = DailySoundText.badgesLabel(badges) },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        DailyStreak.MILESTONES.filter { showsUnearned || it in badges }.forEach { milestone ->
            val earned = milestone in badges
            Box(
                Modifier.widthIn(min = 28.dp).heightIn(min = 20.dp).clip(capsule)
                    .background(if (earned) p.accent else p.background.copy(alpha = 0.6f))
                    .border(1.dp, if (earned) Color.Transparent else p.border, capsule)
                    .padding(horizontal = 3.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "$milestone", color = if (earned) p.onAccent else p.muted, fontSize = 11.sp,
                    fontFamily = StudioFonts.Mono, fontWeight = FontWeight.Bold, maxLines = 1,
                )
            }
        }
    }
}
