package com.handstrudel.social

import androidx.compose.runtime.Composable
import com.handstrudel.social.model.Video
import com.handstrudel.ui.nav.LocalAppNavigator
import com.handstrudel.ui.social.SocialMaterialTheme
import com.handstrudel.ui.social.account.AccountTab as AccountScreen
import com.handstrudel.ui.social.auth.SignInSheet as SignInScreen
import com.handstrudel.ui.social.comments.CommentsSheet as CommentsScreen
import com.handstrudel.ui.social.feed.CreatorVideoSheet as CreatorVideoScreen
import com.handstrudel.ui.social.feed.FeedTab as FeedScreen
import com.handstrudel.ui.social.feed.start
import java.util.UUID

/**
 * Social UI entry points used by shell and capture. Owner: social (WS5).
 * Composables get services from `LocalAppServices` / `LocalAppNavigator`; the
 * Supabase-backed services come from [SocialServices] (created on first use).
 * When social is unconfigured they render nothing (shell shows its placeholder).
 */
object SocialEntryPoints {

    /**
     * The Feed tab. Always composed while social is configured (so playback can preload);
     * [isActive] is true when it is the visible tab with no session running. The feed
     * draws shell's tab bar over video via [tabBar] (`overVideo = true`).
     */
    @Composable
    fun FeedTab(isActive: Boolean, onFullscreenChanged: (Boolean) -> Unit, tabBar: @Composable (overVideo: Boolean) -> Unit) {
        SocialMaterialTheme { FeedScreen(isActive, onFullscreenChanged, tabBar) }
    }

    /** The Account tab (profile, settings, sign-in). */
    @Composable
    fun AccountTab() = SocialMaterialTheme { AccountScreen() }

    /**
     * A single post (deep link `watch`, "view post"). Play this sound / Play along (and, in
     * 1.0.2, Learn to play / Reply with a take) hand off to Music. [challenged]: opened from a
     * "Challenge a friend" link (iOS `CreatorVideoView(challenged: true)`, which has no play-along).
     */
    @Composable
    fun CreatorVideoSheet(video: Video, onDismiss: () -> Unit, challenged: Boolean = false) {
        val navigator = LocalAppNavigator.current
        SocialMaterialTheme {
            CreatorVideoScreen(
                video, onDismiss = onDismiss,
                onStart = { onDismiss(); navigator.start(it) },
                allowsPlayAlong = !challenged,
                allowsSharing = video.hidden != true,
                challenged = challenged,
            )
        }
    }

    /** Comments for a post (deep link `comments`). Blocking the creator closes it (iOS `ContentView`). */
    @Composable
    fun CommentsSheet(video: Video, onDismiss: () -> Unit) = SocialMaterialTheme {
        CommentsScreen(video, onDismiss, onBlock = { author -> if (author == video.userId) onDismiss() })
    }

    /** Sign-in / profile setup; capture shows it from the post composer. */
    @Composable
    fun SignInSheet(onDismiss: () -> Unit) = SocialMaterialTheme { SignInScreen(onDismiss) }

    /**
     * One post, or null if missing/hidden/unavailable. Request failures also return null
     * (capture's play-along and upload checks rely on that); use [loadVideo] to tell
     * "gone" from "couldn't reach the server".
     */
    suspend fun fetchVideo(id: UUID): Video? =
        SocialServices.current?.feed?.let { runCatching { it.video(id) }.getOrNull() }

    /**
     * iOS `FeedService.video(id:)`: one post, or null if it is missing or hidden. Throws when
     * the request fails (offline, server error), so deep links can say "Couldn't open this link".
     */
    suspend fun loadVideo(id: UUID): Video? = SocialServices.current?.feed?.video(id)
}
