package com.handstrudel.ui.store

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.store.Entitlements
import com.handstrudel.store.StoreOffer
import com.handstrudel.store.lockBadgeText
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioFonts

/** The two iOS lock pill styles. */
enum class ProBadgeStyle {
    /** Picker rows (iOS `StartOverlayView.ProBadge`): accent ink on a 10 % accent capsule. */
    ROW,
    /** Card corner overlay (iOS `ControlSheetView` tiles): small heavy ink on a translucent capsule. */
    CORNER,
}

/**
 * The badge on a locked item: `PRO` for music, `PLUS` for the camera filters and hand themes
 * that come with HandStrudel+ ([lockBadgeText] decides from [packId]; no pack id means Pro).
 */
@Composable
fun ProBadge(modifier: Modifier = Modifier, style: ProBadgeStyle = ProBadgeStyle.ROW, packId: String? = null) {
    val palette = LocalStudioPalette.current
    val text = lockBadgeText(packId)
    val isPlus = packId != null && Entitlements.offer(packId) == StoreOffer.PLUS
    when (style) {
        ProBadgeStyle.ROW -> Text(
            text,
            fontSize = 11.sp,
            fontFamily = StudioFonts.Mono,
            fontWeight = FontWeight.SemiBold,
            color = palette.accent,
            modifier = modifier
                .background(palette.accent.copy(alpha = 0.10f), CircleShape)
                .padding(horizontal = 8.dp, vertical = 3.dp),
        )
        // iOS draws the corner `PLUS` (filter and theme tiles) a little smaller than the corner `PRO`.
        ProBadgeStyle.CORNER -> if (isPlus) {
            Text(
                text,
                fontSize = 7.sp,
                fontFamily = StudioFonts.Rounded,
                fontWeight = FontWeight.Bold,
                color = palette.ink.copy(alpha = 0.8f),
                modifier = modifier
                    .padding(4.dp)
                    .background(palette.ink.copy(alpha = 0.15f), CircleShape)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        } else {
            Text(
                text,
                fontSize = 8.sp,
                fontWeight = FontWeight.Black,
                color = palette.ink.copy(alpha = 0.8f),
                modifier = modifier
                    .padding(5.dp)
                    .background(palette.surface.copy(alpha = 0.75f), CircleShape)
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}
