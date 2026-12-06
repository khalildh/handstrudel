package com.handstrudel.ui.social.instruments

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.capture.upload.InstrumentSharingOptions
import com.handstrudel.instruments.PostedInstrument
import com.handstrudel.ui.theme.IosSwitch
import com.handstrudel.ui.theme.LocalStudioPalette

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "Recording and posting" step 2). iOS
// `PostComposerView`, the `if let playedInstrument` block.

/**
 * "Share instrument: <name>" and, while it is on, "Allow remixes", with the caption under them.
 * Nothing when the take has no instrument file. Both switches are disabled while the uploader
 * is busy or a submission exists ([enabled] false).
 */
@Composable
fun ComposerInstrumentToggles(
    played: PostedInstrument?,
    options: InstrumentSharingOptions,
    enabled: Boolean,
    onChange: (InstrumentSharingOptions) -> Unit,
) {
    played ?: return
    val p = LocalStudioPalette.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SwitchLine(InstrumentSharingOptions.shareLabel(played), options.shareInstrument, enabled, "share-post-instrument") {
            onChange(options.copy(shareInstrument = it))
        }
        if (options.shareInstrument) {
            SwitchLine(InstrumentSharingOptions.ALLOW_REMIXES_LABEL, options.allowRemixes, enabled, "allow-instrument-remixes") {
                onChange(options.copy(allowRemixes = it))
            }
        }
        Text(options.caption, color = p.muted, fontSize = 12.sp)
    }
}

@Composable
private fun SwitchLine(label: String, checked: Boolean, enabled: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    val p = LocalStudioPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 15.sp, color = p.ink, modifier = Modifier.weight(1f))
        IosSwitch(checked, onChange, enabled = enabled, modifier = Modifier.testTag(tag))
    }
}
