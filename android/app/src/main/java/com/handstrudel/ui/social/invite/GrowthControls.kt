package com.handstrudel.ui.social.invite

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.ui.theme.IosGrouped
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.iosLight

/**
 * SwiftUI `Picker(...).pickerStyle(.segmented)`: a grey track with the selected segment raised.
 * Used by growth's sign-up entry ("Invite code" / "@username") and the moderation filter.
 * Put the iOS accessibility identifier on [modifier].
 */
@Composable
internal fun <T> SegmentedPicker(
    options: List<T>,
    selected: T,
    title: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val p = LocalStudioPalette.current
    val light = iosLight()
    val track = RoundedCornerShape(9.dp)
    Row(
        modifier.fillMaxWidth().height(32.dp).clip(track).background(IosGrouped.searchFill(light)).padding(2.dp).selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (option in options) {
            val isSelected = option == selected
            val segment = RoundedCornerShape(7.dp)
            Box(
                Modifier.weight(1f).height(28.dp)
                    .then(if (isSelected) Modifier.shadow(1.dp, segment).background(if (light) Color.White else Color(0xFF636366), segment) else Modifier)
                    .clip(segment)
                    .selectable(selected = isSelected, enabled = enabled, role = Role.Tab, onClick = { onSelect(option) }),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    title(option), color = p.ink, fontSize = 13.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
