package com.handstrudel.ui.slots

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.handstrudel.app.SharedPrefsStore
import com.handstrudel.remote.RemoteContent
import com.handstrudel.remote.RemoteKeys
import com.handstrudel.ui.remote.UpdateBanner
import com.handstrudel.ui.remote.UpdateGateCopy
import com.handstrudel.ui.remote.UpdateRequiredView
import com.handstrudel.ui.remote.bannerVersion
import com.handstrudel.ui.remote.findActivity
import com.handstrudel.ui.remote.openPlayListing
import com.handstrudel.ui.remote.showsBlocker

/**
 * The place in the app root where remote config's update gate appears (1.0.3 #114, seam G of
 * docs/android-1.0.3-parity.md 3.8). Owner: remote. The signature is frozen: the caller
 * (`ui/HandStrudelApp.kt`) is already in place and must not move.
 */
object RemoteSlots {
    /**
     * iOS `.remoteUpdates(showsBanner:)`. Last child of the root box, so it draws over
     * everything: refreshes remote config and the instrument catalogue on first composition and
     * on every return to the foreground (each throttled to once every 15 minutes), shows the
     * "update recommended" banner (only while [showsBanner], which is false during a session)
     * and the "update required" blocker.
     */
    @Composable
    fun UpdateGate(showsBanner: Boolean) {
        val context = LocalContext.current
        val values by RemoteKeys.values.collectAsState()
        val prefs = remember(context) { SharedPrefsStore(context.applicationContext) }
        var dismissed by remember { mutableStateOf(prefs.getString(UpdateGateCopy.DISMISSED_VERSION_KEY)) }

        // iOS `.task { await refresh() }`. The fetch runs in the process scope, not this
        // composition's, so disposing the composition mid-fetch does not cancel it (iOS's fetch
        // is an unstructured Task too).
        LaunchedEffect(Unit) { RemoteContent.requestRefresh() }

        // iOS `.onChange(of: scenePhase)` to `.active`: every return to the foreground. The
        // observer is told the current state while it is being added; that is the first
        // composition, already covered above, so it is skipped.
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            var attached = false
            val observer = LifecycleEventObserver { _, event ->
                if (attached && event == Lifecycle.Event.ON_START) RemoteContent.requestRefresh()
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            attached = true
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        val bannerFor = bannerVersion(values, dismissed, showsBanner)
        if (bannerFor != null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                UpdateBanner(
                    message = values.updateMessage,
                    onUpdate = { openPlayListing(context) },
                    onDismiss = {
                        dismissed = bannerFor
                        prefs.putString(UpdateGateCopy.DISMISSED_VERSION_KEY, bannerFor)
                    },
                    modifier = Modifier.statusBarsPadding().padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
            }
        }

        if (showsBlocker(values)) {
            // A dialog window, so it also covers sheets and dialogs that are open. Back never
            // closes it: it sends the app to the background.
            Dialog(
                onDismissRequest = { context.findActivity()?.moveTaskToBack(true) },
                properties = DialogProperties(
                    dismissOnBackPress = true,
                    dismissOnClickOutside = false,
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false,
                ),
            ) {
                UpdateRequiredView(message = values.updateMessage, onUpdate = { openPlayListing(context) })
            }
        }
    }
}
