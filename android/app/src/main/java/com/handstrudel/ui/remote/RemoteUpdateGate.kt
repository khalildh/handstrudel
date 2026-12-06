package com.handstrudel.ui.remote

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.ui.theme.LocalStudioPalette

// Owner: remote (docs/android-1.0.3-parity.md 1.3 "Update gate"). Port of `UpdateBanner` and
// `UpdateRequiredView` in iOS `Views/RemoteUpdateGate.swift`. Texts and decisions live in
// `UpdateGateLogic.kt`; `RemoteSlots.UpdateGate` places these.

/** The Play listing package (the store app). */
private const val PLAY_STORE_PACKAGE = "com.android.vending"

/** `market://details?id=<package>` for the installed package (docs/android-1.0.3-parity.md 0.2). */
internal fun playMarketUrl(packageName: String) = "market://details?id=$packageName"

/** The browser fallback when Google Play is not installed. */
internal fun playListingUrl(packageName: String) = "https://play.google.com/store/apps/details?id=$packageName"

/**
 * Opens this app's Google Play listing (iOS opens `update.app_store_url`): the Play app, or the
 * web listing in a browser on a device without it.
 */
fun openPlayListing(context: Context) {
    val packageName = context.packageName
    val market = Intent(Intent.ACTION_VIEW, Uri.parse(playMarketUrl(packageName)))
        .setPackage(PLAY_STORE_PACKAGE)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(market)
    } catch (e: ActivityNotFoundException) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(playListingUrl(packageName))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

internal fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

/** iOS `UpdateBanner`: soft prompt, a newer version is recommended. */
@Composable
internal fun UpdateBanner(message: String?, onUpdate: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalStudioPalette.current
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier
            .fillMaxWidth()
            .shadow(8.dp, shape, ambientColor = Color.Black.copy(alpha = 0.15f), spotColor = Color.Black.copy(alpha = 0.15f))
            .clip(shape)
            .background(palette.surface)
            .testTag("update-banner")
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Filled.Download, contentDescription = null, tint = palette.accent, modifier = Modifier.size(28.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(UpdateGateCopy.BANNER_TITLE, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = palette.ink)
            Text(UpdateGateCopy.bannerMessage(message), fontSize = 13.sp, color = palette.muted)
        }
        Spacer(Modifier.size(4.dp))
        Button(
            onClick = onUpdate,
            colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
            contentPadding = ButtonDefaults.TextButtonContentPadding,
            modifier = Modifier.heightIn(min = 32.dp).testTag("update-banner-open"),
        ) {
            Text(UpdateGateCopy.BANNER_BUTTON, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier
                .size(32.dp)
                .semantics { contentDescription = UpdateGateCopy.BANNER_DISMISS }
                .testTag("update-banner-dismiss"),
        ) {
            Icon(Icons.Filled.Close, contentDescription = null, tint = palette.muted, modifier = Modifier.size(16.dp))
        }
    }
}

/**
 * iOS `UpdateRequiredView`: hard block, this version is no longer supported. Opaque, fills the
 * screen and swallows every touch so nothing below can be used.
 */
@Composable
internal fun UpdateRequiredView(message: String?, onUpdate: () -> Unit) {
    val palette = LocalStudioPalette.current
    Box(
        Modifier
            .fillMaxSize()
            .background(palette.background)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            }
            .testTag("update-required"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.safeDrawingPadding().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(Icons.Filled.Download, contentDescription = null, tint = palette.accent, modifier = Modifier.size(56.dp))
            Text(UpdateGateCopy.BLOCKER_TITLE, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = palette.ink)
            Text(UpdateGateCopy.blockerMessage(message), fontSize = 17.sp, color = palette.muted, textAlign = TextAlign.Center)
            Button(
                onClick = onUpdate,
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().heightIn(min = 50.dp).testTag("update-required-open"),
            ) {
                Text(UpdateGateCopy.BLOCKER_BUTTON, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
