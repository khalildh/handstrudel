package com.handstrudel.ui.aisong

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.handstrudel.aisong.AISongEmbed
import com.handstrudel.aisong.AISongText

/** The player's background: Suno's embed is dark, so the card never flashes white while it loads. */
private val EmbedBackground = Color(0xFF121212)
private val EmbedInk = Color(0xFFEDEDED)
private val EmbedMuted = Color(0xFFA0A0A0)

private enum class EmbedPhase { LOADING, READY, FAILED }

/**
 * Suno's own player for one AI song version (docs/ai-songs.md 4.5, 15.10), inside the app.
 *
 * - Loads only `https://suno.com/embed/<clip id>` ([AISongEmbed.isEmbedUrl]); anything else shows
 *   [AISongText.VERSION_UNAVAILABLE] and no web view is made.
 * - JavaScript and DOM storage on (the player needs them); media waits for the player's own tap
 *   (`mediaPlaybackRequiresUserGesture`); no file or content access, no extra windows, no
 *   JavaScript interface, no mixed content.
 * - Navigation follows [AISongEmbed.navigation]: the main frame never leaves the embed and nothing
 *   opens outside the app.
 * - Loading, failure (with Try again, which builds a fresh web view) and a dead renderer are shown
 *   in the card.
 * - Media is paused when the app goes to the background, and the web view is paused and destroyed
 *   when it leaves the composition (the screen closes, or the version stops being playable).
 */
@Composable
internal fun SunoEmbedPlayer(embedUrl: String, versionN: Int, modifier: Modifier = Modifier) {
    val description = AISongText.embedDescription(versionN)
    val shape = RoundedCornerShape(12.dp)
    val box = modifier.fillMaxWidth().height(EMBED_HEIGHT).clip(shape).background(EmbedBackground)
        .testTag("ai-song-version-$versionN-embed")
    if (!AISongEmbed.isEmbedUrl(embedUrl)) {
        Box(box.padding(16.dp), contentAlignment = Alignment.Center) {
            Text(AISongText.VERSION_UNAVAILABLE, color = EmbedMuted, fontSize = 15.sp, textAlign = TextAlign.Center)
        }
        return
    }
    var phase by remember(embedUrl) { mutableStateOf(EmbedPhase.LOADING) }
    var attempt by remember(embedUrl) { mutableIntStateOf(0) }
    Box(box.semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        if (phase != EmbedPhase.FAILED) {
            // A fresh web view per attempt: a failed or crashed one is never reused.
            key(embedUrl, attempt) {
                EmbedWebView(embedUrl, description, onPhase = { phase = it })
            }
        }
        when (phase) {
            EmbedPhase.LOADING -> Column(
                Modifier.fillMaxSize().background(EmbedBackground),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = EmbedInk)
                Text(AISongText.EMBED_LOADING, color = EmbedMuted, fontSize = 13.sp)
            }
            EmbedPhase.FAILED -> Column(
                Modifier.fillMaxSize().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    AISongText.EMBED_FAILED, color = EmbedInk, fontSize = 15.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                TextButton(
                    onClick = { phase = EmbedPhase.LOADING; attempt++ },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("ai-song-version-$versionN-embed-retry"),
                ) { Text(AISongText.TRY_AGAIN, color = EmbedInk, fontSize = 15.sp) }
            }
            EmbedPhase.READY -> Unit
        }
    }
}

private val EMBED_HEIGHT = 160.dp

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun EmbedWebView(embedUrl: String, description: String, onPhase: (EmbedPhase) -> Unit) {
    val report by rememberUpdatedState(onPhase)
    val holder = remember { arrayOfNulls<WebView>(1) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Nothing plays with the app in the background: there is no notification or control for it.
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            val view = holder[0] ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_STOP -> pauseEmbed(view)
                // onPause/onResume are per web view; never pauseTimers(), which is process-wide
                // and would stop the instrument's own web view.
                Lifecycle.Event.ON_START -> view.onResume()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            makeEmbedWebView(context, embedUrl, description) { phase -> report(phase) }.also {
                holder[0] = it
                it.loadUrl(embedUrl)
            }
        },
        onRelease = { view ->
            holder[0] = null
            releaseEmbed(view)
        },
    )
}

@SuppressLint("SetJavaScriptEnabled")
private fun makeEmbedWebView(context: Context, embedUrl: String, description: String, onPhase: (EmbedPhase) -> Unit): WebView {
    val view = WebView(context)
    view.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    view.setBackgroundColor(EmbedBackground.toArgb())
    view.contentDescription = description
    view.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        mediaPlaybackRequiresUserGesture = true
        allowFileAccess = false
        allowContentAccess = false
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        setGeolocationEnabled(false)
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    }
    view.webViewClient = EmbedClient(embedUrl, onPhase)
    return view
}

/** Applies [AISongEmbed.navigation] and reports the page's phase. Silent once [released]. */
private class EmbedClient(private val embedUrl: String, private val onPhase: (EmbedPhase) -> Unit) : WebViewClient() {
    var released = false
    private var failed = false

    private fun phase(next: EmbedPhase) {
        if (released) return
        if (next == EmbedPhase.FAILED) failed = true
        if (failed && next != EmbedPhase.FAILED) return
        onPhase(next)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        AISongEmbed.navigation(embedUrl, request.url?.toString(), request.isForMainFrame) == AISongEmbed.Navigation.BLOCK

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        phase(EmbedPhase.LOADING)
    }

    override fun onPageFinished(view: WebView, url: String?) {
        phase(EmbedPhase.READY)
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) phase(EmbedPhase.FAILED)
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
        if (request.isForMainFrame && errorResponse.statusCode >= 400) phase(EmbedPhase.FAILED)
    }

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        handler.cancel()
        if (error.url?.substringBefore('#') == embedUrl) phase(EmbedPhase.FAILED)
    }

    /** The renderer died: this web view is unusable, so the card shows the failure and Try again makes a new one. */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        phase(EmbedPhase.FAILED)
        return true
    }
}

private fun pauseEmbed(view: WebView) {
    runCatching { view.evaluateJavascript(AISongEmbed.PAUSE_SCRIPT, null) }
    runCatching { view.onPause() }
}

private fun releaseEmbed(view: WebView) {
    (view.webViewClient as? EmbedClient)?.released = true
    pauseEmbed(view)
    runCatching { view.stopLoading() }
    (view.parent as? ViewGroup)?.removeView(view)
    runCatching { view.destroy() }
}
