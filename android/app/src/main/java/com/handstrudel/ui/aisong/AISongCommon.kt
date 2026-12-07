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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.handstrudel.R
import com.handstrudel.aisong.AISongPlusGate
import com.handstrudel.aisong.AISongStatus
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

/**
 * A page title (2.17): a heading, announced once when the page appears, so the switch from the
 * create page to the job page and from waiting to ready or failed is heard. A live region on a
 * node that is newly composed is not reliably announced, so this announces on entry instead.
 */
@Composable
internal fun AISongPageTitle(text: String, modifier: Modifier = Modifier) {
    val palette = LocalStudioPalette.current
    val view = LocalView.current
    LaunchedEffect(text) {
        @Suppress("DEPRECATION") // still the way to post an announcement from a view; no replacement below API 36
        view.announceForAccessibility(text)
    }
    Text(text, color = palette.ink, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = modifier.semantics { heading() })
}

/**
 * A link that opens the system browser (2.6, 2.13, 2.17): a 48 dp target whose label says that
 * it opens the browser. Used by the consent page and the privacy page alike.
 */
@Composable
internal fun AISongBrowserLink(label: String, onOpen: () -> Unit) {
    val palette = LocalStudioPalette.current
    TextButton(
        onClick = onOpen,
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$label, link, opens in your browser" },
    ) { Text(label, color = palette.accent, fontSize = 17.sp) }
}

@Composable
internal fun SpinnerLine(text: String) {
    val palette = LocalStudioPalette.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.accent)
        AnnouncedText(text)
    }
}

/**
 * The small "PLUS" capsule on the draft button (2.3); the app's badge views are not reused.
 * TalkBack reads "Needs HandStrudel+" (with the button's title, as one element).
 */
@Composable
internal fun PlusCapsule() {
    val palette = LocalStudioPalette.current
    val description = stringResource(R.string.ai_song_plus_capsule_description)
    Text(
        stringResource(R.string.ai_song_plus_capsule), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = palette.accent, maxLines = 1,
        modifier = Modifier.clip(CircleShape).background(palette.accent.copy(alpha = 0.10f)).padding(horizontal = 8.dp, vertical = 3.dp)
            .testTag("draft-ai-song-plus").semantics { contentDescription = description },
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

/**
 * The allowance line of 2.8, or what replaces it under the HandStrudel+ rule (2.7, 15.13):
 * "1 free AI song" with "After this one, AI songs come with HandStrudel+." while a free AI song
 * is left and the device has no HandStrudel+; once it is used, "You've used your free AI song.
 * HandStrudel+ includes 5 AI songs a month." Nothing when there is no allowance to show.
 */
@Composable
internal fun AllowanceOrFreeLine(status: AISongStatus, hasPlus: Boolean, modifier: Modifier = Modifier) {
    val palette = LocalStudioPalette.current
    when (AISongPlusGate.gate(status, hasPlus)) {
        AISongPlusGate.Gate.FREE -> {
            val count = status.freeRemaining
            val label = pluralStringResource(R.plurals.ai_song_free_label, count, count)
            val after = pluralStringResource(R.plurals.ai_song_free_after, count)
            // One element for TalkBack: "1 free AI song. After this one, …".
            Column(
                modifier.testTag("ai-song-free-note").semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(label, color = palette.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(after, color = palette.muted, fontSize = 15.sp)
            }
        }
        AISongPlusGate.Gate.PLUS_NEEDED -> SecondaryText(
            stringResource(R.string.ai_song_plus_free_used, AISongPlusGate.memberLimit(status)),
            modifier.testTag("ai-song-plus-needed"),
        )
        AISongPlusGate.Gate.NOT_REQUIRED, AISongPlusGate.Gate.MEMBER ->
            status.allowance?.let { SecondaryText(AISongText.allowanceLine(it), modifier.testTag("ai-song-allowance")) }
    }
}
