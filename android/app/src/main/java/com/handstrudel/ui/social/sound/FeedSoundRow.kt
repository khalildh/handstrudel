package com.handstrudel.ui.social.sound

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.app.LocalAppServices
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.data.DiscoveryServices
import com.handstrudel.social.model.Video
import com.handstrudel.social.sound.SoundPageText
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioIcons

/** Discovery's services; null while social is unconfigured (the features then show nothing). */
@Composable
fun rememberDiscovery(): DiscoveryServices? {
    val context = LocalContext.current
    return remember { DiscoveryServices.getOrNull(context) }
}

/**
 * iOS `\.isSoundLocked`: whether [setup] needs something the viewer hasn't unlocked (#105).
 * Recomputed when the store's state changes, so the badge clears right after a purchase.
 */
@Composable
fun rememberSoundLocked(setup: SoundSetup?): Boolean {
    val store = LocalAppServices.current.store
    val state by store.state.collectAsState()
    return remember(setup, state) { setup != null && store.isLocked(setup) }
}

/** iOS `ProSoundBadge`: marks a shared sound that needs HandStrudel Pro. */
@Composable
fun ProSoundBadge(modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(50)).background(Color(0xFFFFCC00).copy(alpha = 0.9f))
            .padding(horizontal = 7.dp, vertical = 3.dp)
            .semantics(mergeDescendants = true) { contentDescription = "Pro sound" }.testTag("pro-sound-badge"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Lock, null, tint = Color.Black, modifier = Modifier.size(11.dp))
        Spacer(Modifier.width(4.dp))
        Text("Pro sound", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/**
 * iOS `FeedSoundRow`: the sound chip on a feed post — instrument, key and, once a sound has
 * company, its take count. Opens the sound page.
 */
@Composable
fun FeedSoundRow(video: Video, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = LocalStudioPalette.current
    val discovery = rememberDiscovery()
    val counts = discovery?.takeCounts?.counts?.collectAsState()?.value
    LaunchedEffect(video.id, discovery) { discovery?.takeCounts?.request(video.id) }
    val text = SoundPageText.row(
        title = video.soundSetup?.instrumentName ?: video.instrument ?: "Sound",
        keyAndScale = video.soundSetup?.keyAndScale,
        takes = counts?.get(video.id),
    )
    val capsule = RoundedCornerShape(50)
    val interaction = remember { MutableInteractionSource() }
    // iOS `.frame(minHeight: 44).contentShape(Rectangle())`: the row is 44 high and all of it
    // opens the sound page; the capsule inside keeps the geometry of the 1.0.1 sound button.
    Box(
        modifier.heightIn(min = 44.dp)
            // iOS hint: "Opens the sound page". The press shows on the capsule, not on the frame.
            .clickable(
                interactionSource = interaction, indication = null,
                onClickLabel = "open the sound page", role = Role.Button, onClick = onClick,
            )
            .semantics(mergeDescendants = true) { contentDescription = "Sound: $text" }
            .testTag("feed-sound-options"),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            Modifier.heightIn(min = 34.dp).clip(capsule).background(Color.Black.copy(alpha = 0.66f))
                .border(1.dp, Color.White.copy(alpha = 0.18f), capsule)
                .indication(interaction, LocalIndication.current)
                .padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(StudioIcons.Waveform, null, tint = p.mediaAccent, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
            Text(text, color = p.mediaAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Filled.KeyboardArrowUp, null, tint = p.mediaAccent, modifier = Modifier.size(12.dp))
        }
    }
}
