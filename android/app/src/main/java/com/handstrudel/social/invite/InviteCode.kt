package com.handstrudel.social.invite

import com.handstrudel.social.model.PerformanceLink
import com.handstrudel.social.model.Video
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/**
 * iOS `InviteCode` (`Social/InviteRewards.swift`): invite codes and the links that carry them
 * (1.0.2 #113). Owner: growth. Pure JVM so it is unit-testable.
 */
object InviteCode {
    /** Matches the server: 8 characters from A–Z and 2–9, without lookalikes. */
    const val LENGTH = 8

    /** Uppercases and strips spaces, dashes and other separators. Null unless it's a full code. */
    fun normalize(raw: String?): String? {
        raw ?: return null
        val cleaned = raw.uppercase(Locale.ROOT).filter { it.code < 128 && it.isLetterOrDigit() }
        if (cleaned.length != LENGTH || !cleaned.all { it in 'A'..'Z' || it in '2'..'9' }) return null
        return cleaned
    }

    /** Typing-friendly version for the text field: uppercase, at most 8 ASCII letters or digits. */
    fun sanitizeTyping(raw: String): String =
        raw.uppercase(Locale.ROOT).filter { it.code < 128 && it.isLetterOrDigit() }.take(LENGTH)

    /** `https://handstrudel.com/invite?c=<CODE>` */
    fun url(code: String): String = "https://${PerformanceLink.WATCH_HOST}/invite?c=${encode(code)}"

    /** A post's watch link that also carries the poster's invite code. */
    fun watchUrl(video: Video, code: String?): String {
        code ?: return video.watchUrl
        return "${video.watchUrl}&invite=${encode(code)}"
    }

    /** [isInviteOnly] is true when the link has nothing else to open. */
    data class Parsed(val code: String, val isInviteOnly: Boolean)

    /**
     * The code in `https://handstrudel.com/invite?c=…`, a `/watch?v=…&invite=…` link, or
     * `handstrudel://invite/<code>`. Null for every other URL, and for a code that isn't one.
     */
    fun parse(url: String): Parsed? {
        val uri = try { URI(url) } catch (_: Exception) { return null }
        if (uri.scheme == "handstrudel" && uri.host == "invite") {
            // iOS `url.pathComponents.count == 2`: exactly one path segment (as `PerformanceLink` reads its own).
            val segments = (uri.rawPath ?: "").split('/').filter { it.isNotEmpty() }
            if (segments.size != 1) return null
            return normalize(decode(segments[0]))?.let { Parsed(it, isInviteOnly = true) }
        }
        if (uri.scheme != "https" || uri.host != PerformanceLink.WATCH_HOST || uri.rawUserInfo != null || uri.port != -1) return null
        fun item(name: String): String? = (uri.rawQuery ?: "").split('&').map { it.split('=', limit = 2) }
            .firstOrNull { decode(it[0]) == name }?.getOrNull(1)?.let(::decode)
        return when (uri.path) {
            "/invite", "/invite/" -> normalize(item("c"))?.let { Parsed(it, isInviteOnly = true) }
            "/watch", "/watch/" -> normalize(item("invite"))?.let { Parsed(it, isInviteOnly = false) }
            else -> null
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun decode(value: String): String = try { URLDecoder.decode(value, "UTF-8") } catch (_: Exception) { value }
}
