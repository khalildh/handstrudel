package com.handstrudel.ui.social.moderation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.HowToReg
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.handstrudel.R
import com.handstrudel.capture.HoldVideoDecoders
import com.handstrudel.social.moderation.ModerationAction
import com.handstrudel.social.moderation.ModerationDetailModel
import com.handstrudel.social.moderation.ModerationItem
import com.handstrudel.social.moderation.ModerationMedia
import com.handstrudel.social.moderation.ModerationReport
import com.handstrudel.social.moderation.ModerationService
import com.handstrudel.social.moderation.ModerationText
import com.handstrudel.ui.social.ProfileActionButton
import com.handstrudel.ui.social.relativeTime
import com.handstrudel.ui.studio.common.StudioSettingsDivider
import com.handstrudel.ui.studio.common.StudioSettingsPanel
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioFonts
import com.handstrudel.ui.theme.StudioIcons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * iOS `ModerationDetailView` (`Social/ModerationView.swift`): one reported post or comment, the
 * reports on it and the admin actions (1.0.2 #119). Owner: growth. Drawn inside
 * `ModerationScreen`'s dialog; the rules are in `ModerationDetailModel`.
 */
@Composable
internal fun ColumnScope.ModerationDetailScreen(
    service: ModerationService,
    item: ModerationItem,
    media: ModerationMedia?,
    /** Runs the actions: one that started is not cancelled by leaving the screen. */
    actionScope: CoroutineScope,
    onChange: suspend () -> Unit,
    onBack: () -> Unit,
) {
    val p = LocalStudioPalette.current
    val model = remember(item.id) { ModerationDetailModel(service, item, media, onChange) }
    val state by model.state.collectAsState()
    LaunchedEffect(model) { model.load() }

    ModerationBar(title = state.item.detailTitle, leading = { ModerationBackButton(onBack) })
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 650.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (model.showsPlayer) ModerationPlayer(model.playerUrl)
            StudioSettingsPanel {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(state.item.bodyLabel, color = p.accent, fontFamily = StudioFonts.Mono, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                    SelectionContainer {
                        Text(
                            state.item.bodyText, color = if (state.item.body.isEmpty()) p.muted else p.ink,
                            fontSize = 20.sp, lineHeight = 26.sp, fontFamily = StudioFonts.Serif,
                        )
                    }
                }
            }
            StudioSettingsPanel {
                ModerationFactRow("Author", state.item.authorFact, Icons.Outlined.Person)
                StudioSettingsDivider()
                ModerationFactRow(
                    "State", state.item.state.title,
                    if (state.item.state.isHidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    Modifier.testTag("moderation-state"),
                )
                StudioSettingsDivider()
                ModerationFactRow("Reports", state.item.reportsFact, StudioIcons.Flag)
                StudioSettingsDivider()
                ModerationFactRow("Posted", ModerationText.abbreviatedDateTime(state.item.createdAtInstant), Icons.Outlined.CalendarToday)
            }
            ModerationReports(state.reports)
            ModerationActions(state, onNote = model::setNote, onAsk = model::ask)
        }
    }

    state.pending?.let { action ->
        // iOS `confirmationDialog`: the title, what the action does, the action and Cancel.
        AlertDialog(
            onDismissRequest = model::cancel,
            title = { Text(action.confirmTitle(state.item)) },
            text = { Text(action.confirmMessage) },
            confirmButton = {
                TextButton(
                    onClick = { model.confirm()?.let { confirmed -> actionScope.launch { model.run(confirmed) } } },
                    modifier = Modifier.testTag("moderation-confirm"),
                ) { Text(action.confirmButton, color = if (action.isDestructive) p.recording else p.accent) }
            },
            dismissButton = { TextButton(onClick = model::cancel) { Text("Cancel") } },
        )
    }
    state.error?.let { message ->
        AlertDialog(
            onDismissRequest = model::dismissError,
            title = { Text(ModerationText.FAILURE_TITLE) },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = model::dismissError) { Text(ModerationText.OK) } },
        )
    }
}

/**
 * The post's clip with the standard transport controls (iOS `VideoPlayer`), or "Preview
 * unavailable" when there is nothing this account may play. 9:16, at most 460 dp tall.
 */
@Composable
private fun ModerationPlayer(url: String?) {
    val p = LocalStudioPalette.current
    val shape = RoundedCornerShape(21.dp)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier.heightIn(max = 460.dp).aspectRatio(9f / 16f).clip(shape).border(1.dp, p.border, shape).testTag("moderation-player"),
            contentAlignment = Alignment.Center,
        ) {
            if (url != null) {
                val context = LocalContext.current
                val player = remember(url) {
                    ExoPlayer.Builder(context).build().apply {
                        setMediaItem(MediaItem.fromUri(url))
                        prepare()
                    }
                }
                // The feed gives up its pre-warmed decoders while this screen has its own player.
                HoldVideoDecoders()
                val lifecycle = LocalLifecycleOwner.current.lifecycle
                DisposableEffect(player, lifecycle) {
                    val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) player.pause() }
                    lifecycle.addObserver(observer)
                    onDispose {
                        lifecycle.removeObserver(observer)
                        player.release()
                    }
                }
                AndroidView(
                    factory = {
                        // The TextureView layout, so the scrolling page and the rounded corners clip the video.
                        (android.view.LayoutInflater.from(it).inflate(R.layout.capture_draft_player, null) as PlayerView)
                            .apply { useController = true; this.player = player }
                    },
                    onRelease = { it.player = null },
                    modifier = Modifier.fillMaxSize().background(Color.Black),
                )
            } else {
                Column(
                    Modifier.fillMaxSize().background(p.surface),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                ) {
                    Icon(Icons.Outlined.VisibilityOff, null, tint = p.muted, modifier = Modifier.size(26.dp))
                    Text(ModerationText.PREVIEW_UNAVAILABLE, color = p.muted, fontSize = 15.sp)
                }
            }
        }
    }
}

/** iOS `ModerationFactRow`: a read-only settings row (icon tile, title, value) in the studio card style. */
@Composable
private fun ModerationFactRow(title: String, value: String, icon: ImageVector, modifier: Modifier = Modifier) {
    val p = LocalStudioPalette.current
    Row(
        modifier.fillMaxWidth().heightIn(min = 54.dp).semantics(mergeDescendants = true) {}.padding(horizontal = 15.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(Modifier.size(32.dp).clip(RoundedCornerShape(9.dp)).background(p.accent.copy(alpha = 0.09f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = p.accent, modifier = Modifier.size(17.dp))
        }
        Text(title, color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(
            value, color = p.muted, fontSize = 15.sp, fontFamily = StudioFonts.Mono, textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ModerationReports(reports: List<ModerationReport>) {
    val p = LocalStudioPalette.current
    StudioSettingsPanel {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(ModerationText.REPORTS, color = p.ink, fontSize = 20.sp, fontFamily = StudioFonts.Serif, modifier = Modifier.semantics { heading() })
            if (reports.isEmpty()) Text(ModerationText.NO_REPORTS, color = p.muted, fontSize = 15.sp)
            for (report in reports) {
                Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("moderation-report")) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(report.reasonTitle, color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(report.reporter, color = p.muted, fontSize = 12.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(relativeTime(report.createdAtInstant), color = p.muted, fontSize = 12.sp)
                        if (report.isReviewed) Text(ModerationText.REVIEWED, color = p.muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun ModerationActions(
    state: ModerationDetailModel.State,
    onNote: (String) -> Unit,
    onAsk: (ModerationAction) -> Unit,
) {
    val p = LocalStudioPalette.current
    val item = state.item
    val enabled = !state.working
    StudioSettingsPanel {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(ModerationText.ACTIONS, color = p.ink, fontSize = 20.sp, fontFamily = StudioFonts.Serif, modifier = Modifier.semantics { heading() })
            val field = RoundedCornerShape(11.dp)
            BasicTextField(
                value = state.note,
                onValueChange = onNote,
                enabled = enabled,
                minLines = 1, maxLines = 3,
                textStyle = TextStyle(color = p.ink, fontSize = 17.sp),
                cursorBrush = SolidColor(p.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().clip(field).background(p.background).border(1.dp, p.border, field)
                    .semantics { contentDescription = ModerationText.NOTE_PLACEHOLDER }.testTag("moderation-note"),
                decorationBox = { inner ->
                    Box(Modifier.padding(10.dp)) {
                        if (state.note.isEmpty()) Text(ModerationText.NOTE_PLACEHOLDER, color = p.muted, fontSize = 17.sp)
                        inner()
                    }
                },
            )
            state.done?.let { done ->
                Row(Modifier.testTag("moderation-done"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Filled.CheckCircle, null, tint = p.accent, modifier = Modifier.size(18.dp))
                    Text(done, color = p.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            for (action in item.actions) {
                ProfileActionButton(
                    action.title(item),
                    onClick = { onAsk(action) },
                    modifier = Modifier.fillMaxWidth().testTag("moderation-${action.raw}"),
                    primary = action == ModerationAction.HIDE,
                    enabled = enabled && item.isEnabled(action),
                    icon = action.icon,
                )
            }
            if (item.showsUnbanHint) Text(ModerationText.UNBAN_HINT, color = p.muted, fontSize = 12.sp)
        }
    }
}

/** The SF Symbols of the iOS buttons: eye, eye.slash, checkmark, person badges. */
private val ModerationAction.icon: ImageVector
    get() = when (this) {
        ModerationAction.RESTORE -> Icons.Outlined.Visibility
        ModerationAction.HIDE -> Icons.Outlined.VisibilityOff
        ModerationAction.DISMISS -> StudioIcons.Checkmark
        ModerationAction.UNBAN -> Icons.Outlined.HowToReg
        ModerationAction.BAN -> Icons.Outlined.PersonOff
    }
