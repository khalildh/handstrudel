package com.handstrudel.social.listen

import com.handstrudel.common.UuidSerializer
import com.handstrudel.social.SocialConfig
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.math.roundToLong

// Listen (docs/listen.md, contract `shared/listen/contract.json`). Owner: Android Listen.
// Everything here is pure JVM so `ListenContractTest` can check it against the shared fixture.

/** One row of `public.listen_tracks` (contract `rpc.columns`). Only posted, public videos. */
@Serializable
data class ListenTrack(
    @Serializable(with = UuidSerializer::class) val id: UUID,
    @SerialName("user_id") @Serializable(with = UuidSerializer::class) val userId: UUID,
    val username: String,
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("avatar_key") val avatarKey: String? = null,
    @SerialName("video_key") val videoKey: String,
    @SerialName("thumb_key") val thumbKey: String? = null,
    val caption: String? = null,
    val instrument: String? = null,
    @SerialName("instrument_spec_name") val instrumentSpecName: String? = null,
    @SerialName("duration_s") val durationS: Double? = null,
    @SerialName("like_count") val likeCount: Int = 0,
    @SerialName("liked_by_me") val likedByMe: Boolean = false,
    /** Raw timestamptz string, sent back unchanged as the keyset cursor. */
    @SerialName("created_at") val createdAt: String,
) {
    /** Caption, else the instrument spec name, else the instrument, else "Performance" (spec 3.1). */
    val title: String
        get() = listOf(caption, instrumentSpecName, instrument).firstNotNullOfOrNull { it?.trim()?.takeIf(String::isNotEmpty) }
            ?: ListenStrings.FALLBACK_TITLE

    val handle: String get() = "@$username"

    /** "0:42", or null when the server has no duration. */
    val durationLabel: String? get() = durationS?.let(::formatListenTime)

    val audioUrl: String get() = SocialConfig.mediaUrl(videoKey)
    val thumbUrl: String? get() = thumbKey?.let(SocialConfig::mediaUrl)

    /** TalkBack row label (spec 3.7): "<title>, by @username, 0:42" plus ", Playing" / ", No sound". */
    fun rowLabel(playing: Boolean = false, noSound: Boolean = false): String = buildString {
        append(title).append(", by ").append(handle)
        durationLabel?.let { append(", ").append(it) }
        if (playing) append(", Playing")
        if (noSound) append(", ").append(ListenStrings.NO_SOUND)
    }
}

/** "m:ss" for a number of seconds, rounded to the nearest second (42.5 → "0:43"). */
fun formatListenTime(seconds: Double): String {
    val total = if (seconds.isFinite() && seconds > 0) (seconds + 1e-9).roundToLong() else 0L
    return "%d:%02d".format(total / 60, total % 60)
}

/** The list kinds (contract `rpc.modes`). [CREATOR] is a creator's tracks, newest first. */
enum class ListenMode(val raw: String, val title: String) {
    TOP("top", ListenStrings.MODE_TOP),
    LATEST("latest", ListenStrings.MODE_LATEST),
    FOLLOWING("following", ListenStrings.MODE_FOLLOWING),
    CREATOR("creator", "");

    companion object {
        /** The segmented control, in order. */
        val segments: List<ListenMode> = listOf(TOP, LATEST, FOLLOWING)
    }
}

/** Which list a set of tracks came from: a mode, plus the creator for [ListenMode.CREATOR]. */
data class ListenSource(val mode: ListenMode, val creator: UUID? = null) {
    init { require((mode == ListenMode.CREATOR) == (creator != null)) { "creator mode needs a creator, other modes none" } }
}

/**
 * The keyset cursor after [ListenTrack] (contract `rpc.cursor`): Top sends likes, created_at and
 * id; the other modes created_at and id. A partial cursor is a server error, so it is all or nothing.
 */
data class ListenCursor(val afterLikes: Int?, val afterCreatedAt: String, val afterId: UUID) {
    companion object {
        fun after(mode: ListenMode, last: ListenTrack): ListenCursor =
            ListenCursor(if (mode == ListenMode.TOP) last.likeCount else null, last.createdAt, last.id)
    }
}

/** The named parameters of `listen_tracks` (contract `rpc.params`). */
fun listenTrackParams(
    platform: String,
    appVersion: String,
    source: ListenSource,
    cursor: ListenCursor?,
    limit: Int,
): JsonObject = buildJsonObject {
    put("p_platform", platform)
    put("p_app_version", appVersion)
    put("p_mode", source.mode.raw)
    source.creator?.let { put("p_creator", it.toString().lowercase()) }
    if (cursor != null) {
        if (source.mode == ListenMode.TOP) put("p_after_likes", cursor.afterLikes ?: 0)
        put("p_after_created_at", cursor.afterCreatedAt)
        put("p_after_id", cursor.afterId.toString().lowercase())
    }
    put("p_limit", limit.coerceIn(LISTEN_LIMIT_MIN, LISTEN_LIMIT_MAX))
}

const val LISTEN_LIMIT_MIN = 1
const val LISTEN_LIMIT_MAX = 30

/** Appends [page] to [existing], dropping ids already listed (Top can repeat rows across pages). */
fun mergeListenPages(existing: List<ListenTrack>, page: List<ListenTrack>): List<ListenTrack> {
    val seen = existing.mapTo(HashSet()) { it.id }
    return existing + page.filter { seen.add(it.id) }
}

/** Why a Listen request failed. */
sealed class ListenError(message: String) : Exception(message) {
    /** `LISTEN_OFF`: the server switch is off for this platform and version. */
    data object Off : ListenError("LISTEN_OFF")
    /** `LISTEN_BAD_REQUEST`: a client bug; shown like a load error. */
    data object BadRequest : ListenError("LISTEN_BAD_REQUEST")
    /** Anything else (offline, 5xx). */
    class Failed(message: String) : ListenError(message)
    /** A write that changed nothing or failed ("Couldn't save. Try again."). */
    class SaveFailed(message: String = ListenStrings.SAVE_FAILED) : ListenError(message)
}

/** UI text, pinned by the contract's `strings` (`ListenContractTest`). Same on iOS. */
object ListenStrings {
    const val OPEN_BUTTON_LABEL = "Listen"
    const val TITLE = "Listen"
    const val CLOSE = "Close"
    const val MODE_TOP = "Top"
    const val MODE_LATEST = "Latest"
    const val MODE_FOLLOWING = "Following"
    const val FALLBACK_TITLE = "Performance"
    const val NO_SOUND = "No sound"
    const val EMPTY_TITLE = "Nothing to listen to yet"
    const val EMPTY_BODY = "Posts show up here as people share them."
    const val EMPTY_TOP_TITLE = "Nothing in Top this month"
    const val SEE_LATEST = "See Latest"
    const val FOLLOWING_NONE_BODY = "Follow creators to hear their new posts here."
    const val EMPTY_FOLLOWING_TITLE = "No tracks from people you follow yet"
    const val BROWSE_TOP = "Browse Top"
    const val SIGNED_OUT_FOLLOWING = "Sign in to hear people you follow."
    const val SIGN_IN = "Sign in"
    const val ERROR_TITLE = "Couldn't load tracks"
    const val ERROR_BODY = "Check your connection and try again."
    const val TRY_AGAIN = "Try again"
    const val PLAY_FAILED = "Couldn't play these tracks."
    const val OFF_TITLE = "Listen isn't available right now."
    const val CREATOR_EMPTY = "No tracks yet"
    const val CREATOR_EMPTY_OWN = "Your posts aren't in Listen"
    const val OPEN_SETTINGS = "Listen settings"
    const val FOLLOW = "Follow"
    const val FOLLOWING_BUTTON = "Following"
    const val PLAY = "Play"
    const val PAUSE = "Pause"
    const val NEXT = "Next track"
    const val PREVIOUS = "Previous track"
    const val OPEN_PLAYER_HINT = "Opens the player"
    const val VIEW_POST = "View post"
    const val LIKE = "Like"
    const val UNLIKE = "Unlike"
    const val PLAY_TRACKS = "Play tracks"
    const val POST_MENU_ITEM = "Listen"
    const val POST_TOGGLE = "Include this post in Listen"
    const val POST_PLAY_ALONG = "Play-alongs aren't included in Listen."
    const val POST_ACCOUNT_OFF = "Your posts aren't in Listen. Turn it on in Settings → Listen."
    const val SETTINGS_ROW = "Listen"
    const val SETTINGS_TITLE = "Listen"
    const val SETTINGS_TOGGLE = "Include my posts in Listen"
    const val SETTINGS_FOOTER = "Your public posts' audio is in Listen unless you turn this off. Play-alongs are never included. " +
        "To leave one post out, use Listen in that post's menu. Posts recorded in a jam include the other players' sound."
    const val SAVE_FAILED = "Couldn't save. Try again."
    /** The one-time "Your posts are in Listen" notice ([ListenIncludedNotice]). */
    const val NOTICE_TITLE = "Your posts are in Listen"
    const val NOTICE_BODY = "Listen plays the audio from public posts. You can turn this off for all your posts in " +
        "Settings → Listen, or for one post from its menu."
    const val NOTICE_SETTINGS = "Settings"
    const val NOTICE_OK = "OK"

    /** Contract id → string, for the fixture test. */
    val byId: Map<String, String> = linkedMapOf(
        "open_button_label" to OPEN_BUTTON_LABEL, "title" to TITLE, "close" to CLOSE,
        "mode_top" to MODE_TOP, "mode_latest" to MODE_LATEST, "mode_following" to MODE_FOLLOWING,
        "fallback_title" to FALLBACK_TITLE, "no_sound" to NO_SOUND,
        "empty_title" to EMPTY_TITLE, "empty_body" to EMPTY_BODY,
        "empty_top_title" to EMPTY_TOP_TITLE, "see_latest" to SEE_LATEST,
        "following_none_body" to FOLLOWING_NONE_BODY,
        "empty_following_title" to EMPTY_FOLLOWING_TITLE, "browse_top" to BROWSE_TOP,
        "signed_out_following" to SIGNED_OUT_FOLLOWING, "sign_in" to SIGN_IN,
        "error_title" to ERROR_TITLE, "error_body" to ERROR_BODY, "try_again" to TRY_AGAIN,
        "play_failed" to PLAY_FAILED, "off_title" to OFF_TITLE,
        "creator_empty" to CREATOR_EMPTY, "creator_empty_own" to CREATOR_EMPTY_OWN, "open_settings" to OPEN_SETTINGS,
        "follow" to FOLLOW, "following_button" to FOLLOWING_BUTTON,
        "play" to PLAY, "pause" to PAUSE, "next" to NEXT, "previous" to PREVIOUS, "open_player_hint" to OPEN_PLAYER_HINT,
        "view_post" to VIEW_POST, "like" to LIKE, "unlike" to UNLIKE, "play_tracks" to PLAY_TRACKS,
        "post_menu_item" to POST_MENU_ITEM, "post_toggle" to POST_TOGGLE,
        "post_play_along" to POST_PLAY_ALONG, "post_account_off" to POST_ACCOUNT_OFF,
        "settings_row" to SETTINGS_ROW, "settings_title" to SETTINGS_TITLE, "settings_toggle" to SETTINGS_TOGGLE,
        "settings_footer" to SETTINGS_FOOTER,
        "save_failed" to SAVE_FAILED,
        "notice_title" to NOTICE_TITLE, "notice_body" to NOTICE_BODY,
        "notice_settings" to NOTICE_SETTINGS, "notice_ok" to NOTICE_OK,
    )
}

/** Test tags (contract `accessibility_ids`), the same ids as iOS. */
object ListenTags {
    const val OPEN = "listen-open"
    const val OPTIONS_ITEM = "listen-options-item"
    const val CLOSE = "listen-close"
    fun mode(mode: ListenMode) = "listen-mode-${mode.raw}"
    fun row(id: UUID) = "listen-row-${id.toString().lowercase()}"
    const val MINI = "listen-mini"
    const val MINI_PLAY = "listen-mini-play"
    const val MINI_NEXT = "listen-mini-next"
    const val PLAYER = "listen-player"
    const val PLAYER_PLAY = "listen-player-play"
    const val PLAYER_NEXT = "listen-player-next"
    const val PLAYER_PREVIOUS = "listen-player-previous"
    const val PLAYER_SCRUBBER = "listen-player-scrubber"
    const val PLAYER_LIKE = "listen-player-like"
    const val PLAYER_VIEW_POST = "listen-player-view-post"
    const val CREATOR_FOLLOW = "listen-creator-follow"
    const val EMPTY = "listen-empty"
    const val ERROR = "listen-error"
    const val OFF = "listen-off"
    const val POST_ITEM = "listen-post-item"
    const val POST_TOGGLE = "listen-post-toggle"
    const val SETTINGS_ROW = "listen-settings-row"
    const val SETTINGS_TOGGLE = "listen-settings-toggle"
    const val PLAY_TRACKS = "profile-play-tracks"

    /** Every tag, with `<videoId>` for the row pattern (matches the contract list). */
    val all: List<String> = listOf(
        OPEN, OPTIONS_ITEM, CLOSE, mode(ListenMode.TOP), mode(ListenMode.LATEST), mode(ListenMode.FOLLOWING),
        "listen-row-<videoId>", MINI, MINI_PLAY, MINI_NEXT, PLAYER, PLAYER_PLAY, PLAYER_NEXT, PLAYER_PREVIOUS,
        PLAYER_SCRUBBER, PLAYER_LIKE, PLAYER_VIEW_POST, CREATOR_FOLLOW, EMPTY, ERROR, OFF, POST_ITEM, POST_TOGGLE,
        SETTINGS_ROW, SETTINGS_TOGGLE, PLAY_TRACKS,
    )
}

/** Client constants (contract `player`). */
object ListenPlayback {
    const val PREVIOUS_RESTART_THRESHOLD_S = 3.0
    const val MAX_CONSECUTIVE_FAILURES = 3
    const val LOAD_MORE_WITHIN_ROWS = 3
    const val SCRUBBER_STEP_S = 5.0
}
