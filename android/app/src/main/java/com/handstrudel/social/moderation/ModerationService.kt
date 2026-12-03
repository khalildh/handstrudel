package com.handstrudel.social.moderation

import com.handstrudel.social.data.PostgrestException
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.data.SupabaseRest
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID

/** A moderation call failed; [message] is what the "Couldn't moderate" alert shows. */
class ModerationException(override val message: String) : Exception(message)

/**
 * iOS `ModerationService` (`Social/ModerationService.swift`): admin-only moderation RPCs
 * (1.0.2 #119). Owner: growth. The database refuses every call from a non-admin; the app only
 * decides whether to show the entry point.
 */
class ModerationService(private val rest: SupabaseRest) {
    /** Whether the signed-in account is a moderator; any failure counts as "no". */
    suspend fun isModerator(): Boolean = try {
        RestJson.decodeFromString<Boolean>(rest.rpc("is_moderator", JsonObject(emptyMap())))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    suspend fun queue(filter: ModerationFilter, sort: ModerationSort, offset: Int = 0): List<ModerationItem> {
        val params = buildJsonObject {
            put("queue_filter", filter.raw)
            put("sort_by", sort.raw)
            put("page_size", PAGE_SIZE)
            put("page_offset", offset)
        }
        return RestJson.decodeFromString(rest.rpc("moderation_queue", params))
    }

    suspend fun reports(item: ModerationItem): List<ModerationReport> {
        val params = buildJsonObject {
            put("target_kind", item.kind.raw)
            put("target_id", item.targetId.lower())
        }
        return RestJson.decodeFromString(rest.rpc("moderation_item_reports", params))
    }

    suspend fun log(offset: Int = 0): List<ModerationLogEntry> {
        val params = buildJsonObject {
            put("page_size", PAGE_SIZE)
            put("page_offset", offset)
        }
        return RestJson.decodeFromString(rest.rpc("moderation_log", params))
    }

    /** Runs [action]; throws [ModerationException] with the text to show when it fails. */
    suspend fun perform(action: ModerationAction, item: ModerationItem, note: String) {
        try {
            rest.rpc(action.rpc, params(action, item, note))
        } catch (e: CancellationException) {
            throw e
        } catch (e: PostgrestException) {
            throw ModerationException(message(e.message))
        } catch (_: Exception) {
            // iOS shows the system's own text for a transport error; the generic line says the same.
            throw ModerationException(message(null))
        }
    }

    /**
     * Signed URLs for [videos] (at most 50 distinct ids per call); empty for an empty list.
     * Throws when the function refuses (403 "Moderators only.") or fails.
     */
    suspend fun media(videos: List<UUID>): Map<UUID, ModerationMedia> {
        val body = mediaBody(videos) ?: return emptyMap()
        val response = rest.function("moderation-media", body.toString().toByteArray())
        if (response.status !in 200..299) throw PostgrestException.from(response)
        return RestJson.decodeFromString<MediaResponse>(response.body).media.mapNotNull { (key, value) ->
            runCatching { UUID.fromString(key) }.getOrNull()?.let { it to value }
        }.toMap()
    }

    @Serializable
    private data class MediaResponse(val media: Map<String, ModerationMedia> = emptyMap())

    companion object {
        const val PAGE_SIZE = 50
        const val MEDIA_LIMIT = 50

        /** A trimmed note, or null when there is nothing to record. */
        fun trimmedNote(note: String): String? = note.trim().ifEmpty { null }

        /** The RPC arguments of [action]; `note` is left out when empty. */
        fun params(action: ModerationAction, item: ModerationItem, note: String): JsonObject = buildJsonObject {
            if (action.targetsUser) {
                put("target_user", item.authorId.lower())
            } else {
                put("target_kind", item.kind.raw)
                put("target_id", item.targetId.lower())
            }
            trimmedNote(note)?.let { put("note", it) }
        }

        /** `{"videoIds": [...]}` for `moderation-media`: distinct ids, at most 50; null for none. */
        fun mediaBody(videos: List<UUID>): JsonObject? {
            if (videos.isEmpty()) return null
            val ids = videos.distinct().take(MEDIA_LIMIT).map { JsonPrimitive(it.lower()) }
            return JsonObject(mapOf("videoIds" to JsonArray(ids)))
        }

        /** The server's error code (a PostgREST `message`) as something a moderator can act on. */
        fun message(code: String?): String = when (code) {
            "NOT_ADMIN" -> "This account isn't a moderator."
            "AUTHOR_BANNED" -> "The author is banned. Unban them to bring their posts back."
            "CANNOT_BAN_ADMIN" -> "Moderators can't be banned."
            "NOT_BANNED" -> "This account isn't banned."
            "MODERATION_TARGET_NOT_FOUND" -> "This item was deleted."
            else -> "Couldn't complete that. Check your connection and try again."
        }

        private fun UUID.lower(): String = toString().lowercase(Locale.ROOT)
    }
}
