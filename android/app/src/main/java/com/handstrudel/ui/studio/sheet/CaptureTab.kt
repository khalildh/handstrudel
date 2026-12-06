package com.handstrudel.ui.studio.sheet
import com.handstrudel.ui.theme.StudioIcons

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.app.LocalAppServices
import com.handstrudel.store.lockBadgeText
import com.handstrudel.ui.capture.CaptureEntryPoints
import com.handstrudel.ui.studio.common.PaywallHost
import com.handstrudel.ui.studio.common.SectionHeader
import com.handstrudel.ui.studio.common.StudioPaddedPanel
import com.handstrudel.ui.studio.visual.CAMERA_FILTERS
import com.handstrudel.ui.studio.visual.HAND_THEMES

/** iOS ControlSheet `.capture`: recording settings (capture's), filters, hand themes. */
@Composable
internal fun CaptureTab(paywall: PaywallHost) {
    LocalAppServices.current.store.state.collectAsState().value
    StudioPaddedPanel { CaptureEntryPoints.RecordingSettingsSection() }
    StudioPaddedPanel { FiltersSection(paywall) }
    StudioPaddedPanel { HandThemesSection(paywall) }
}

/** iOS `filterSection`. */
@Composable
internal fun FiltersSection(paywall: PaywallHost) {
    val engine = LocalAppServices.current.engine
    val selected by engine.selectedFilter.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("FILTERS", StudioIcons.CameraFilters)
        TileGrid(CAMERA_FILTERS, columns = 4) { filter ->
            val locked = filter.isPremium && paywall.isLocked(filter.packId)
            EmojiTile(
                emoji = filter.emoji, label = filter.name, selected = selected == filter.id, locked = locked,
                compact = true, emojiSize = 18.sp, modifier = Modifier.testTag("filter-${filter.id}"),
                // 1.0.2: premium filters come with HandStrudel+, so the capsule reads PLUS (store decides).
                badge = lockBadgeText(filter.packId),
            ) {
                if (locked) filter.packId?.let(paywall::open) else engine.setFilter(filter.id)
            }
        }
    }
}

/** iOS `handThemeSection`. */
@Composable
internal fun HandThemesSection(paywall: PaywallHost) {
    val engine = LocalAppServices.current.engine
    val selected by engine.selectedHandTheme.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeader("HAND THEME", StudioIcons.HandRaised)
        TileGrid(HAND_THEMES, columns = 4) { theme ->
            // 1.0.2 (iOS `!storeManager.isUnlocked(theme:)`): free, its pack unlocked, or on loan from a posting streak.
            val locked = paywall.isThemeLocked(theme.id, theme.isPremium, theme.packId)
            val isSelected = selected == theme.id
            EmojiTile(
                emoji = theme.emoji, label = theme.name, selected = isSelected, locked = locked,
                compact = true, emojiSize = 18.sp,
                modifier = Modifier.testTag("hand-theme-${theme.id}").semantics {
                    stateDescription = handThemeLockState(locked)
                    this.selected = isSelected
                },
                badge = lockBadgeText(theme.packId),
            ) {
                if (locked) theme.packId?.let(paywall::open) else engine.setHandTheme(theme.id)
            }
        }
    }
}

/** iOS `.accessibilityValue(locked ? "Locked" : "Unlocked")` on a hand theme tile. */
internal fun handThemeLockState(locked: Boolean): String = if (locked) "Locked" else "Unlocked"
