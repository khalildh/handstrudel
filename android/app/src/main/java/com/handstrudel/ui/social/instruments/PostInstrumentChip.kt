package com.handstrudel.ui.social.instruments

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.social.model.PostInstrumentSummary
import com.handstrudel.social.model.Video
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioIcons

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "Chip on posts"). iOS `PostInstrumentChip`.

/** The chip's texts, kept apart from the composable. */
object PostInstrumentChipText {
    /** iOS `accessibilityLabel`: "Instrument: <name>", plus ", made with AI". */
    fun label(summary: PostInstrumentSummary): String =
        "Instrument: ${summary.name}${if (summary.aiGenerated) ", made with AI" else ""}"

    /** iOS `accessibilityValue`: the credit, or nothing. */
    fun value(summary: PostInstrumentSummary, poster: String?): String = summary.credit(poster) ?: ""
}

/**
 * The instrument a take was played on, under the caption: name, "AI" and credit. [onMedia]:
 * the media accent on a dark capsule (the feed cell); else ink on the surface colour (the post
 * detail). Tap opens the instrument sheet.
 */
@Composable
fun PostInstrumentChip(video: Video, summary: PostInstrumentSummary, onMedia: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = LocalStudioPalette.current
    val ink = if (onMedia) p.mediaAccent else p.ink
    val credit = summary.credit(video.username)
    val label = PostInstrumentChipText.label(summary)
    val value = PostInstrumentChipText.value(summary, video.username)
    Box(
        modifier
            .heightIn(min = 44.dp)
            .clickable(onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = label
                stateDescription = value
                role = Role.Button
                onClick { onClick(); true }
            }
            .testTag("post-instrument-chip"),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            Modifier.clip(CircleShape)
                .background(if (onMedia) Color.Black.copy(alpha = 0.66f) else p.surface)
                .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                .padding(horizontal = 11.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(StudioIcons.CircleCircle, null, tint = ink, modifier = Modifier.size(14.dp))
            Text(summary.name, color = ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (summary.aiGenerated) {
                Text(
                    "AI", color = ink, fontSize = 11.sp, fontWeight = FontWeight.Black,
                    modifier = Modifier.border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape).padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
            if (credit != null) {
                Text(
                    credit, color = ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.alpha(0.75f),
                )
            }
            Icon(Icons.Filled.KeyboardArrowUp, null, tint = ink, modifier = Modifier.size(12.dp))
        }
    }
}
