package com.handstrudel.social.listen

import com.handstrudel.app.PrefsStore
import kotlinx.coroutines.CancellationException
import java.util.UUID

// Listen is opt-out (owner decision 2026-12-07, contract `consent`): a creator's public posts are
// in Listen unless the creator turns it off for all their posts (Settings → Listen) or for one
// post (its menu). Play-alongs are never included. Pure JVM so unit tests can check it.

/** The client's copy of the contract's `consent.track_when`. The server is the authority. */
object ListenConsent {
    /** `listen_preferences.include_posts` when the creator has no row (contract `consent.account_no_row`). */
    const val ACCOUNT_DEFAULT = true

    /** `videos.listen_excluded` default (contract `consent.post_default`). */
    const val POST_DEFAULT_EXCLUDED = false

    /**
     * Whether a post is a Listen track as far as the creator's choices go: `coalesce(include_posts,
     * true) and not listen_excluded and not is_play_along`. [includePosts] is null when the creator
     * has no `listen_preferences` row. Visibility rules (public, screened, not deleted…) are the server's.
     */
    fun isTrack(includePosts: Boolean?, listenExcluded: Boolean, isPlayAlong: Boolean): Boolean =
        (includePosts ?: ACCOUNT_DEFAULT) && !listenExcluded && !isPlayAlong

    /** What the owner post sheet shows (spec 3.2). */
    enum class PostSheet { PLAY_ALONG, ACCOUNT_OFF, TOGGLE }

    /** Play-alongs say they are never included; with the account off it points to settings; else the toggle. */
    fun postSheet(post: ListenPostState, accountOn: Boolean): PostSheet = when {
        post.isPlayAlong -> PostSheet.PLAY_ALONG
        !accountOn -> PostSheet.ACCOUNT_OFF
        else -> PostSheet.TOGGLE
    }
}

/**
 * The one-time "Your posts are in Listen" notice (contract `notice`). Each signed-in creator with
 * at least one public post is told once, on this device, the first time Listen is on for them.
 * Remembered per user id in [PrefsStore] (SharedPreferences), set when the notice is shown.
 */
object ListenIncludedNotice {
    const val KEY_PREFIX = "listenIncludedNoticeShown."

    fun key(user: UUID): String = KEY_PREFIX + user.toString().lowercase()

    fun wasShown(store: PrefsStore, user: UUID): Boolean = store.getString(key(user)) == "true"

    fun markShown(store: PrefsStore, user: UUID) = store.putString(key(user), "true")

    /**
     * The rule (contract `notice.show_when`): Listen on, signed in, at least one post (a failed
     * probe, null, is not "yes"), not shown to this user yet, and not over capture or recording.
     */
    fun shouldShow(enabled: Boolean, user: UUID?, hasPosts: Boolean?, shownForUser: Boolean, capturing: Boolean): Boolean =
        enabled && user != null && hasPosts == true && !shownForUser && !capturing

    /**
     * Asks [hasPosts] only when the notice could still show. When it returns true the notice is
     * marked shown for [user], so the caller must present it right away. [stillCalm] is read again
     * after the probe, so a screen that stopped being calm meanwhile does not show it.
     */
    suspend fun check(
        enabled: Boolean,
        user: UUID?,
        capturing: Boolean,
        store: PrefsStore,
        hasPosts: suspend (UUID) -> Boolean?,
        stillCalm: () -> Boolean = { true },
    ): Boolean {
        if (!enabled || user == null || capturing || wasShown(store, user)) return false
        val posts = try { hasPosts(user) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        if (!shouldShow(enabled, user, posts, wasShown(store, user), capturing = !stillCalm())) return false
        markShown(store, user)
        return true
    }
}
