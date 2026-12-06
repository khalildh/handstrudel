package com.handstrudel.aisong

import java.net.URI
import java.util.Locale

/**
 * The rules for playing an AI song version in the provider's embed player (docs/ai-songs.md 4.5,
 * 15.10): which links are trusted, and where the player's web view may go. Pure JVM, so every rule
 * is unit-tested; `SunoEmbedPlayer` only applies them.
 *
 * Suno does not let apps stream or download its songs, so an `"embed"` version is played by
 * loading `https://suno.com/embed/<clip id>` (Suno's own player; the song is public on Suno) in a
 * web view inside the app. The player never sends people out to Suno's app or site.
 */
object AISongEmbed {
    /** The only host the player loads. */
    const val HOST = "suno.com"

    private val CLIP_ID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val EMBED = Regex("https://suno\\.com/embed/(${CLIP_ID.pattern})")
    private val SONG = Regex("https://suno\\.com/song/(${CLIP_ID.pattern})")

    /**
     * The clip id of an embed player link, or null when [url] is not exactly
     * `https://suno.com/embed/<uuid>`: no other scheme, host, port, user info, path, query or
     * fragment. Anything else is never loaded.
     */
    fun clipId(url: String?): String? = url?.let { EMBED.matchEntire(it)?.groupValues?.get(1)?.lowercase(Locale.ROOT) }

    fun isEmbedUrl(url: String?): Boolean = clipId(url) != null

    /** A song's public page, `https://suno.com/song/<uuid>` exactly: the only link Share sends. */
    fun isSongUrl(url: String?): Boolean = url != null && SONG.matchEntire(url) != null

    /**
     * A cover image the app may show: `https` on `suno.ai` or `suno.com` (or a subdomain of either,
     * such as `cdn2.suno.ai`), default port, no user info, query or fragment (4.5, 6.7).
     */
    fun isCoverUrl(url: String?): Boolean {
        val uri = parse(url) ?: return false
        if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port != -1) return false
        if (uri.rawQuery != null || uri.rawFragment != null) return false
        if (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return listOf("suno.ai", "suno.com").any { host == it || host.endsWith(".$it") }
    }

    /** What the player does with a navigation its web view is about to make. */
    enum class Navigation { ALLOW, BLOCK }

    /**
     * The player's navigation policy (FINDINGS "Client playback": block top-level navigation away
     * from the embed). In the main frame only the embed of the same clip may load (a reload, or the
     * same page with a fragment); every other page, a tapped Suno logo or song link included, is
     * blocked and nothing opens outside the app. Frames inside the embed (Suno's own subresources)
     * may load `https` pages only; `http`, `intent:`, `javascript:`, `data:`, `file:` and every
     * other scheme are blocked everywhere.
     */
    fun navigation(embedUrl: String, requestUrl: String?, isMainFrame: Boolean): Navigation {
        val clip = clipId(embedUrl) ?: return Navigation.BLOCK
        val target = requestUrl ?: return Navigation.BLOCK
        if (isMainFrame) {
            val withoutFragment = target.substringBefore('#')
            return if (clipId(withoutFragment) == clip) Navigation.ALLOW else Navigation.BLOCK
        }
        val uri = parse(target) ?: return Navigation.BLOCK
        return if (uri.scheme?.lowercase(Locale.ROOT) == "https" && !uri.host.isNullOrEmpty()) Navigation.ALLOW else Navigation.BLOCK
    }

    /** How the player shows an HTTP error on the embed page itself. */
    enum class HttpFailure {
        /** Worth trying again: the card says to check the connection and offers Try again. */
        RETRY,

        /** The clip is not there for us (private, deleted or unpublished): shown as unavailable, no retry. */
        GONE,
    }

    /**
     * The main-frame HTTP status [status] as the player shows it, or null when it is not an error.
     * 408 and 429 (and every 5xx) may pass, so they can be retried; any other 4xx is final.
     */
    fun httpFailure(status: Int): HttpFailure? = when {
        status < 400 -> null
        status in 400..499 && status != 408 && status != 429 -> HttpFailure.GONE
        else -> HttpFailure.RETRY
    }

    /** Pauses every audio and video element of the player's page (the app leaving it, another player starting, or closing). */
    const val PAUSE_SCRIPT =
        "(function(){try{document.querySelectorAll('audio,video').forEach(function(m){try{m.pause()}catch(e){}})}catch(e){}})();"

    private fun parse(url: String?): URI? = url?.let { runCatching { URI(it) }.getOrNull() }
}
