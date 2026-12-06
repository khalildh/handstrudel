package com.handstrudel.ui.social.instruments

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.app.LocalAppServices
import com.handstrudel.ui.theme.StudioIcons

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "Stage chip"). iOS `StageInstrumentChip`.

/** The stage chip's spoken texts. */
object StageInstrumentChipText {
    fun label(name: String) = "Instrument: $name"
    fun value(soundName: String) = "Sound: $soundName"
}

/**
 * Which instrument file the stage is playing, in the top bar: shown while the engine has a
 * custom instrument. [modifier] (the stage's end padding) applies only when something is drawn.
 */
@Composable
fun StageInstrumentChip(modifier: Modifier = Modifier) {
    val engine = LocalAppServices.current.engine
    val instrument by engine.customInstrument.collectAsState()
    val current = instrument ?: return
    val sound by engine.selectedSoundFontInstrument.collectAsState()
    Row(
        modifier
            .widthIn(max = 180.dp)
            .background(Color.Black.copy(alpha = 0.5f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .clearAndSetSemantics {
                contentDescription = StageInstrumentChipText.label(current.name)
                stateDescription = StageInstrumentChipText.value(sound.name)
            }
            .testTag("stage-instrument"),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(StudioIcons.CircleCircle, null, tint = Color.White, modifier = Modifier.size(14.dp))
        Text(current.name, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
