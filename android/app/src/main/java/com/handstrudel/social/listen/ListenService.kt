package com.handstrudel.social.listen

import com.handstrudel.common.UuidSerializer
import com.handstrudel.social.data.PostgrestException
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.data.SupabaseRest
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/** What the post sheet needs to know about one of the creator's posts (spec 3.2). */
data class ListenPostState(val excluded: Boolean, val isPlayAlong: Boolean)

/** The Listen backend calls (spec 5.2 "Service"). A fake implements it in tests. */
interface ListenServicing {
    /** One page of `listen_tracks`. Throws [ListenError]. */
    suspend fun tracks(source: ListenSource, cursor: ListenCursor?, limit: Int): List<ListenTrack>

    /**
     * The caller's `listen_preferences.include_posts`. Listen is opt-out (docs/listen.md, contract
     * `consent.account_no_row`): no row means true, the creator's public posts are in Listen.
     */
    suspend fun includePosts(user: UUID): Boolean

    /** Whether [user] has at least one public post (the one-time notice); null when the probe failed. */
    suspend fun hasAnyPosts(user: UUID): Boolean?

    /** Upserts `listen_preferences` with `{include_posts}` only (never `user_id`). */
    suspend fun setIncludePosts(include: Boolean)

    /** `listen_excluded` and `is_play_along` of the caller's post, or null when it is gone. */
    suspend fun postState(video: UUID): ListenPostState?

    /** PATCHes `videos.listen_excluded`. Throws [ListenError.SaveFailed] when no row changed. */
    suspend fun setPostExcluded(video: UUID, excluded: Boolean)

    /** Whether [user] follows anyone (the limit-1 probe for the Following empty state). */
    suspend fun hasFollows(user: UUID): Boolean
}

/** The live service over PostgREST. `p_app_version` is this build's version name. */
class LiveListenService(
    private val rest: SupabaseRest,
    private val appVersion: String,
    private val platform: String = PLATFORM,
) : ListenServicing {

    override suspend fun tracks(source: ListenSource, cursor: ListenCursor?, limit: Int): List<ListenTrack> {
        val body = try {
            rest.rpc("listen_tracks", listenTrackParams(platform, appVersion, source, cursor, limit))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw mapError(e)
        }
        return try {
            RestJson.decodeFromString<List<ListenTrack>>(body)
        } catch (e: Exception) {
            throw ListenError.Failed("Unexpected response.")
        }
    }

    @Serializable private data class PreferenceRow(@SerialName("include_posts") val includePosts: Boolean = true)

    override suspend fun includePosts(user: UUID): Boolean =
        rest.from("listen_preferences").select("include_posts").eq("user_id", user).limit(1)
            .decodeList<PreferenceRow>().firstOrNull()?.includePosts ?: ListenConsent.ACCOUNT_DEFAULT

    override suspend fun hasAnyPosts(user: UUID): Boolean? = try {
        rest.from("feed_videos").select("id").eq("user_id", user).limit(1).decodeList<IdRow>().isNotEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    override suspend fun setIncludePosts(include: Boolean) {
        rest.from("listen_preferences").upsert(buildJsonObject { put("include_posts", include) }, onConflict = "user_id").execute()
    }

    @Serializable private data class PostRow(
        @SerialName("listen_excluded") val listenExcluded: Boolean = false,
        @SerialName("is_play_along") val isPlayAlong: Boolean = false,
    )

    override suspend fun postState(video: UUID): ListenPostState? =
        rest.from("videos").select("listen_excluded,is_play_along").eq("id", video).limit(1)
            .decodeList<PostRow>().firstOrNull()?.let { ListenPostState(it.listenExcluded, it.isPlayAlong) }

    @Serializable private data class IdRow(@Serializable(with = UuidSerializer::class) val id: UUID)

    override suspend fun setPostExcluded(video: UUID, excluded: Boolean) {
        val changed = try {
            rest.from("videos").select("id").eq("id", video)
                .update(buildJsonObject { put("listen_excluded", excluded) }, returnRepresentation = true)
                .decodeList<IdRow>()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ListenError.SaveFailed()
        }
        // Another user's post (or a deleted one) matches no row under the owner policy.
        if (changed.isEmpty()) throw ListenError.SaveFailed()
    }

    @Serializable private data class FollowRow(@SerialName("followee_id") @Serializable(with = UuidSerializer::class) val followeeId: UUID)

    override suspend fun hasFollows(user: UUID): Boolean =
        rest.from("follows").select("followee_id").eq("follower_id", user).limit(1).decodeList<FollowRow>().isNotEmpty()

    companion object {
        const val PLATFORM = "android"

        /** `LISTEN_OFF` → [ListenError.Off], `LISTEN_BAD_REQUEST` → [ListenError.BadRequest], else [ListenError.Failed]. */
        fun mapError(e: Throwable): ListenError = when {
            e is ListenError -> e
            e is PostgrestException && e.message.contains("LISTEN_OFF") -> ListenError.Off
            e is PostgrestException && e.message.contains("LISTEN_BAD_REQUEST") -> ListenError.BadRequest
            else -> ListenError.Failed(e.message ?: "Request failed.")
        }
    }
}
