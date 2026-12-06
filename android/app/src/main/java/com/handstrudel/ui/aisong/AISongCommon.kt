package com.handstrudel.ui.aisong

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.aisong.AISongText
import com.handstrudel.ui.social.SocialMaterialTheme
import com.handstrudel.ui.theme.LocalStudioPalette

/** A page of an AI songs sheet: scrolls, 20 dp padding, at most 520 dp wide (2.8). */
@Composable
internal fun AISongPage(tag: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)
                .then(if (tag != null) Modifier.testTag(tag) else Modifier),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}

/** A surface card, radius 16 (iOS `StudioThemePicker` cards). */
@Composable
internal fun AISongCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalStudioPalette.current
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(palette.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
internal fun SecondaryText(text: String, modifier: Modifier = Modifier) {
    Text(text, color = LocalStudioPalette.current.muted, fontSize = 15.sp, modifier = modifier)
}

@Composable
internal fun BodyText(text: String, modifier: Modifier = Modifier) {
    Text(text, color = LocalStudioPalette.current.ink, fontSize = 17.sp, modifier = modifier)
}

/** Inline text that TalkBack announces when it appears or changes (2.17). */
@Composable
internal fun AnnouncedText(text: String, modifier: Modifier = Modifier, error: Boolean = false) {
    val palette = LocalStudioPalette.current
    Text(
        text, color = if (error) palette.ink else palette.muted, fontSize = 15.sp,
        fontWeight = if (error) FontWeight.SemiBold else FontWeight.Normal,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
internal fun SpinnerLine(text: String) {
    val palette = LocalStudioPalette.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.accent)
        AnnouncedText(text)
    }
}

/** The small "PLUS" capsule on the draft button (2.3); the app's badge views are not reused. */
@Composable
internal fun PlusCapsule() {
    val palette = LocalStudioPalette.current
    Text(
        AISongText.PLUS_BADGE, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = palette.accent, maxLines = 1,
        modifier = Modifier.clip(CircleShape).background(palette.accent.copy(alpha = 0.10f)).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** An alert titled "AI song" (or [title]) with one OK button. */
@Composable
internal fun AISongAlert(message: String, title: String = AISongText.ALERT_TITLE, onDismiss: () -> Unit) {
    SocialMaterialTheme {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = { Text(message, modifier = Modifier.testTag("ai-song-alert")) },
            confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("OK") } },
        )
    }
}

/** A confirmation with a destructive action. */
@Composable
internal fun AISongConfirm(title: String, message: String?, action: String, tag: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val palette = LocalStudioPalette.current
    SocialMaterialTheme {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = message?.let { { Text(it) } },
            confirmButton = {
                TextButton(onClick = { onDismiss(); onConfirm() }, modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) {
                    Text(action, color = palette.recording)
                }
            },
            dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(AISongText.CANCEL) } },
        )
    }
}

internal fun showToast(context: Context, text: String) {
    Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show()
}

/** Opens an `https` link in the system browser (2.6). */
internal fun openHttps(context: Context, url: String) {
    if (!url.lowercase().startsWith("https://")) return
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
