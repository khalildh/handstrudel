package com.handstrudel.ui.capture
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.text.BasicTextField
import com.handstrudel.ui.theme.StudioIcons
import com.handstrudel.ui.theme.iosLight
import com.handstrudel.ui.theme.IosGrouped
import com.handstrudel.ui.theme.IosSwitch

import androidx.compose.foundation.layout.statusBarsPadding
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.handstrudel.capture.CaptureControllerImpl
import com.handstrudel.capture.graphemePrefix
import com.handstrudel.capture.drafts.DraftExport
import com.handstrudel.capture.drafts.MediaInfo
import com.handstrudel.capture.drafts.RecordingDraft
import com.handstrudel.capture.upload.InstrumentSharingOptions
import com.handstrudel.capture.upload.PostSharingOptions
import com.handstrudel.capture.upload.VideoUploader
import com.handstrudel.models.SoundSetup
import com.handstrudel.ui.slots.DiscoverySlots
import com.handstrudel.ui.slots.GrowthSlots
import com.handstrudel.ui.slots.SharingSlots
import com.handstrudel.ui.theme.LocalStudioPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** iOS `PostComposerView`: preview, caption, sharing toggles, then the upload. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PostComposerSheet(controller: CaptureControllerImpl, draft: RecordingDraft, clip: DraftExport, onDismiss: () -> Unit) {
    val palette = LocalStudioPalette.current
    val context = LocalContext.current
    val uploader = remember(draft.id) { controller.uploader(draft.id) }
    val phase by uploader.phase.collectAsState()
    val userId by controller.auth.userId.collectAsState()
    val drafts by controller.drafts.drafts.collectAsState()
    val stored = drafts.firstOrNull { it.id == draft.id }
    val submission = userId?.let { id -> stored?.postSubmission(id) }
    // 1.0.2 (#104, iOS `noteTrack`): the notes as they line up with the clip being posted, read from the stored draft.
    // Remembered per stored draft: building it trims, rescales and sorts up to 1200 captured notes, and this
    // composable recomposes on every caption keystroke. A saved trim replaces the stored draft, which refreshes it.
    val noteTrack = remember(stored) { stored?.postedNoteTrack }
    var caption by remember { mutableStateOf("") }
    var sharing by remember { mutableStateOf(PostSharingOptions()) }
    var commentsEnabled by remember { mutableStateOf(true) }
    // 1.0.2 (#116, iOS `postAsReply = true`): only matters for a take recorded as a reply.
    var postAsReply by remember { mutableStateOf(true) }
    // --- sharing (instrument) ---
    // 1.0.3 (#121, iOS `playedInstrument` and `sharing.shareInstrument` / `allowRemixes`): the
    // instrument file the take was played on, and whether it travels with the post.
    val playedInstrument = stored?.playedInstrument ?: draft.playedInstrument
    var instrumentSharing by remember { mutableStateOf(InstrumentSharingOptions()) }
    // --- end sharing (instrument) ---
    var hasAudio by remember { mutableStateOf<Boolean?>(null) }
    val busy = phase == VideoUploader.Phase.Preparing || phase is VideoUploader.Phase.Uploading || phase == VideoUploader.Phase.Checking
    val credit = draft.backingCredit
    val checkingAudio = credit == null && hasAudio == null
    val locked = busy || submission != null
    val busyNow = androidx.compose.runtime.rememberUpdatedState(busy)

    val player = remember(clip) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(clip.file)))
            prepare()
            play()
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    com.handstrudel.capture.HoldVideoDecoders()
    LaunchedEffect(clip) {
        if (credit == null) hasAudio = withContext(Dispatchers.IO) { MediaInfo.hasAudioTrack(clip.file) }
    }

    // The state remembers its first lambda, so read busy through rememberUpdatedState (iOS: interactiveDismissDisabled(uploader.isBusy)).
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !busyNow.value })
    val sheetScope = androidx.compose.runtime.rememberCoroutineScope()
    ModalBottomSheet(
        modifier = Modifier.statusBarsPadding(),
        onDismissRequest = { if (!busyNow.value) onDismiss() },
        sheetState = sheetState,
        // Material's own Back path hides the sheet without asking confirmValueChange, and its API 33+ callback keeps
        // the first onDismissRequest. Handle Back ourselves (BackHandler below) so it does nothing while posting.
        properties = androidx.compose.material3.ModalBottomSheetProperties(shouldDismissOnBackPress = false),
        // iOS: the composer sets no background, so the sheet shows the system elevated colour.
        containerColor = IosGrouped.background(iosLight()),
        dragHandle = null,
    ) {
        androidx.activity.compose.BackHandler(enabled = !busy) {
            sheetScope.launch { sheetState.hide() }.invokeOnCompletion { if (!busyNow.value) onDismiss() }
        }
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.95f).testTag("post-composer")) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TextButton(onClick = onDismiss, enabled = !busy) {
                        Text(if (submission == null) "Cancel" else "Done", color = if (busy) palette.ink.copy(alpha = 0.3f) else palette.accent, fontSize = 17.sp, fontWeight = FontWeight.Normal)
                    }
                }
                Text("New post", fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = palette.ink)
                Box(Modifier.weight(1f))
            }
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AndroidView(
                    factory = {
                        // TextureView layout so the scrolling sheet clips the video.
                        (android.view.LayoutInflater.from(it).inflate(com.handstrudel.R.layout.capture_draft_player, null) as PlayerView)
                            .apply { useController = true; this.player = player }
                    },
                    modifier = Modifier.height(360.dp).fillMaxWidth(0.55f).clip(RoundedCornerShape(14.dp)).background(Color.Black),
                )
                // iOS: `TextField(axis: .vertical)` with 12 pt padding on white 8 % in a 10 pt rounded rectangle.
                val secondary = IosGrouped.secondaryLabel(iosLight())
                BasicTextField(
                    value = caption,
                    onValueChange = { caption = it.graphemePrefix(150) },
                    enabled = !locked,
                    minLines = 1, maxLines = 3,
                    textStyle = androidx.compose.ui.text.TextStyle(color = if (locked) palette.muted else palette.ink, fontSize = 17.sp),
                    cursorBrush = SolidColor(palette.accent),
                    modifier = Modifier.fillMaxWidth().testTag("post-caption"),
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.08f)).padding(12.dp)) {
                            if (caption.isEmpty()) Text("Say something about it…", color = palette.ink.copy(alpha = 0.3f), fontSize = 17.sp)
                            inner()
                        }
                    },
                )
                // iOS `Label(instrument, systemImage: "music.note")` at `.footnote`, centred in the stack.
                draft.instrument?.let {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(StudioIcons.MusicNote, null, tint = secondary, modifier = Modifier.size(16.dp))
                        Text(it, fontSize = 13.sp, color = secondary)
                    }
                }
                val sound = draft.soundSetup
                if (sound != null && sound.isValid) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SwitchRow("Share playable preset", sharing.sharePlayablePreset, !locked, "post-share-preset") {
                            sharing = sharing.copy(sharePlayablePreset = it)
                        }
                        Text(sharing.presetCaption(sound, noteTrack),
                            fontSize = 12.sp, color = secondary)
                    }
                }
                // 1.0.2 slots, in the iOS order; both render nothing until their owner fills them
                // (discovery: the daily-sound hint; growth: "Reply to @user"). Do not move.
                DiscoverySlots.DailyTakeHint(draft.soundSetup, sharing.sharePlayablePreset)
                GrowthSlots.PostAsReplyToggle(draft.replyTo, postAsReply, !locked) { postAsReply = it }
                // 1.0.3 slot (sharing): "Share instrument: <name>" and "Allow remixes"; renders
                // nothing when the take has no instrument file. Do not move.
                SharingSlots.ComposerInstrumentToggles(playedInstrument, instrumentSharing, enabled = !locked) { instrumentSharing = it }
                SwitchRow("Allow comments", commentsEnabled, !locked, "post-allow-comments") { commentsEnabled = it }
                when {
                    credit != null -> Row(Modifier.testTag("post-credit"), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(StudioIcons.Waveform, null, tint = secondary, modifier = Modifier.size(18.dp))
                        Text("Inspired by @${credit.username}", fontSize = 15.sp, color = secondary)
                    }
                    PostSharingOptions.canShareBacking(hasAudio == true, credit) -> {
                        SwitchRow("Allow others to play along", sharing.allowPlayAlong, !locked, "post-allow-play-along") {
                            sharing = sharing.copy(allowPlayAlong = it)
                        }
                        Text("When on, anyone can reuse this clip's audio, including any voice, as a credited backing loop.",
                            fontSize = 12.sp, color = secondary)
                    }
                    else -> Text(if (checkingAudio) "Checking for play-along audio…" else "Play-along audio isn't available for this take.",
                        fontSize = 12.sp, color = secondary)
                }
                UploadStatus(phase)
                Button(
                    onClick = {
                        if (userId == null || (submission == null && checkingAudio)) return@Button
                        controller.post(
                            draft, clip, caption,
                            soundSetup = sharing.sharedPreset(draft.soundSetup),
                            commentsEnabled = commentsEnabled,
                            backingEnabled = sharing.sharesBacking(hasAudio == true, credit),
                            replyTo = draft.replyTo.takeIf { postAsReply },
                            noteTrack = sharing.sharedNotes(noteTrack, draft.soundSetup),
                            // sharing (instrument)
                            playedInstrument = instrumentSharing.sharedInstrument(playedInstrument),
                            allowRemixes = instrumentSharing.allowRemixes,
                            onLeave = onDismiss,
                        )
                    },
                    enabled = !busy && userId != null && !(submission == null && checkingAudio) && !(submission != null && !submission.isPending),
                    // iOS `.borderedProminent` tinted with the accent: white headline, 13 pt corners, 66 pt tall.
                    shape = RoundedCornerShape(13.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = Color.White,
                        disabledContainerColor = Color(0xFF767680).copy(alpha = 0.32f), disabledContentColor = palette.ink.copy(alpha = 0.3f)),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 66.dp).testTag("post-publicly"),
                ) {
                    Text(
                        when {
                            busy -> "Posting…"
                            submission == null -> "Post publicly"
                            submission.isPending -> "Check post status"
                            else -> "Posted"
                        },
                        fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                    )
                }
                Text("We check your video and thumbnail before they appear publicly.", fontSize = 12.sp, color = IosGrouped.secondaryLabel(iosLight()))
            }
        }
    }
}

@Composable
private fun UploadStatus(phase: VideoUploader.Phase) {
    val palette = LocalStudioPalette.current
    val modifier = Modifier.fillMaxWidth().testTag("post-status")
    when (phase) {
        VideoUploader.Phase.Preparing -> Spinner("Preparing video…")
        // iOS `ProgressView(value:) { Text("Uploading…") }`: the label over a 4 pt rounded bar,
        // system-fill track and tint fill, with no M3 gap or stop dot.
        is VideoUploader.Phase.Uploading -> Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Uploading…", color = palette.ink, fontSize = 17.sp)
            val fraction = phase.fraction.toFloat().coerceIn(0f, 1f)
            Box(
                Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(IosSystemFill)
                    .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }
                    .testTag("post-upload-progress"),
            ) {
                Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(palette.accent))
            }
        }
        VideoUploader.Phase.Checking -> Spinner("Submitting video…")
        is VideoUploader.Phase.Pending -> Text(phase.message, fontSize = 13.sp, color = palette.muted, modifier = modifier)
        is VideoUploader.Phase.Failed -> Text(phase.message, fontSize = 13.sp, color = Color.Red, modifier = modifier)
        else -> Unit
    }
}

/** iOS dark `systemFill` (rgba 120 120 128 / 0.36), the track of a `ProgressView` bar. */
private val IosSystemFill = Color(0x5C787880)

@Composable
private fun Spinner(label: String) {
    val palette = LocalStudioPalette.current
    // iOS `ProgressView(label)`: the spinner above its label, centred.
    Column(Modifier.testTag("post-status"), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = IosGrouped.secondaryLabel(iosLight()))
        Text(label, color = IosGrouped.secondaryLabel(iosLight()), fontSize = 17.sp)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    val palette = LocalStudioPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 15.sp, color = palette.ink, modifier = Modifier.weight(1f))
        IosSwitch(checked, onChange, enabled = enabled, modifier = Modifier.testTag(tag))
    }
}
