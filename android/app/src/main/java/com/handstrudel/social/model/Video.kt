package com.handstrudel.social.model

import com.handstrudel.common.JsonPresenceSerializer
import com.handstrudel.common.UuidSerializer
import com.handstrudel.models.SoundSetup
import com.handstrudel.models.SoundSetupJson
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.KeepGeneratedSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.booleanOrNull
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

/**
 * iOS `Video` (`Social/SocialModels.swift`): a `videos` row, or a `feed_videos` /
 * `following_videos` / `saved_videos` … view row with the joined fields. Owner: social.
 *
 * Decoding is lenient like iOS: an undecodable or invalid `sound_setup` becomes
 * null instead of failing the row. Timestamps are kept as the raw server strings
 * (iOS keeps `rawCreatedAt` for feed cursors); use [createdAtInstant] for math.
 * The 1.0.3 instrument columns are lenient the same way: a wrong-typed one drops only the
 * instrument summary, never the row (iOS `postInstrument = try? PostInstrumentSummary(from:)`;
 * see [VideoSerializer]).
 * Decode with a `Json { ignoreUnknownKeys = true }` instance.
 */
@OptIn(ExperimentalSerializationApi::class)
@KeepGeneratedSerializer
@Serializable(with = VideoSerializer::class)
data class Video(
    @Serializable(with = UuidSerializer::class) val id: UUID,
    @SerialName("user_id") @Serializable(with = UuidSerializer::class) val userId: UUID,
    @SerialName("video_key") val videoKey: String,
    @SerialName("thumb_key") val thumbKey: String,
    val caption: String,
    val instrument: String? = null,
    val mode: String? = null,
    @SerialName("duration_s") val durationS: Double? = null,
    val width: Int? = null,
    val height: Int? = null,
    @SerialName("like_count") val likeCount: Int,
    @SerialName("view_count") val viewCount: Int? = null,
    val hidden: Boolean? = null,
    /** Raw timestamptz string (also the feed cursor, iOS `feedCursorTimestamp`). */
    @SerialName("created_at") val createdAt: String,
    // Joined in the feed views only.
    val username: String? = null,
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("avatar_key") val avatarKey: String? = null,
    @SerialName("liked_by_me") val likedByMe: Boolean? = null,
    @SerialName("sound_setup") @Serializable(with = LenientSoundSetupSerializer::class)
    val soundSetup: SoundSetup? = null,
    @SerialName("comments_enabled") val commentsEnabled: Boolean? = null,
    @SerialName("comment_count") val commentCount: Int? = null,
    @SerialName("backing_enabled") val backingEnabled: Boolean? = null,
    @SerialName("source_video_id") @Serializable(with = UuidSerializer::class) val sourceVideoId: UUID? = null,
    @SerialName("source_username") val sourceUsername: String? = null,
    @SerialName("saved_at") val savedAt: String? = null,
    @SerialName("activity_at") val activityAt: String? = null,
    @SerialName("reposted_by") val repostedBy: String? = null,
    @SerialName("reposted_by_id") @Serializable(with = UuidSerializer::class) val repostedById: UUID? = null,
    // 1.0.2 (#104, #116). All optional: older rows and views simply don't have them.
    /** Whether the post saved its notes for "Learn to play" (null when the source didn't say). Use [hasNotes]. */
    @SerialName("has_note_track") val hasNoteTrack: Boolean? = null,
    /**
     * Rows read straight from `videos` carry the track itself instead of the flag: true when
     * `note_track` holds a value, false when it is JSON null, null when the key is absent.
     * The track is never kept here. Use [hasNotes].
     */
    @SerialName("note_track") @Serializable(with = JsonPresenceSerializer::class) val noteTrackPresent: Boolean? = null,
    /** The visible post this take answers ("Reply to @handle"). */
    @SerialName("reply_to_id") @Serializable(with = UuidSerializer::class) val replyToId: UUID? = null,
    @SerialName("reply_to_username") val replyToUsername: String? = null,
    /** How many visible takes answer this one. */
    @SerialName("reply_count") val replyCount: Int? = null,
    // 1.0.3 (#121): the instrument the post was played on, as the feed views describe it. The
    // file itself is fetched on demand (`get_video_instrument`). Read them through [postInstrument].
    @SerialName("has_instrument") val hasInstrument: Boolean? = null,
    @SerialName("instrument_spec_name") val instrumentSpecName: String? = null,
    /** `own` | `copy` | `remix`; anything else reads as a copy. */
    @SerialName("instrument_kind") val instrumentKind: String? = null,
    @SerialName("instrument_remixes_allowed") val instrumentRemixesAllowed: Boolean? = null,
    @SerialName("instrument_ai_generated") val instrumentAiGenerated: Boolean? = null,
    @SerialName("instrument_source_id") @Serializable(with = UuidSerializer::class) val instrumentSourceId: UUID? = null,
    @SerialName("instrument_source_username") val instrumentSourceUsername: String? = null,
    @SerialName("instrument_remix_count") val instrumentRemixCount: Int? = null,
) {
    /** iOS `postInstrument`: null unless the row says `has_instrument: true`. Owner: sharing (`PostInstrument.kt`). */
    val postInstrument: PostInstrumentSummary?
        get() = PostInstrumentSummary.fromColumns(
            hasInstrument, instrumentSpecName, instrumentKind, instrumentRemixesAllowed, instrumentAiGenerated,
            instrumentSourceId, instrumentSourceUsername, instrumentRemixCount,
        )

    /** iOS `hasNoteTrack == true`: the flag when the row has it, else whether the row carries a track. */
    val hasNotes: Boolean get() = hasNoteTrack ?: (noteTrackPresent == true)

    val createdAtInstant: Instant? get() = parseTimestamp(createdAt)
    val savedAtInstant: Instant? get() = savedAt?.let(::parseTimestamp)

    /** iOS `watchURL`. Media URLs (`videoURL`/`thumbURL`) come from social's `SocialConfig.mediaURL`. */
    val watchUrl: String get() = "https://handstrudel.com/watch?v=${id.toString().lowercase()}"

    /** iOS `videoURL` / `thumbURL`. */
    val videoUrl: String get() = com.handstrudel.social.SocialConfig.mediaUrl(videoKey)
    val thumbUrl: String get() = com.handstrudel.social.SocialConfig.mediaUrl(thumbKey)

    /** iOS `feedCursorTimestamp`: the exact server string. */
    val feedCursorTimestamp: String get() = createdAt

    companion object {
        fun parseTimestamp(raw: String): Instant? =
            runCatching { OffsetDateTime.parse(raw).toInstant() }.getOrNull()
                ?: runCatching { Instant.parse(raw) }.getOrNull()
    }
}

/**
 * [Video]'s serializer: the generated one, after [PostInstrumentColumns.sanitize] has made a
 * row with a wrong-typed instrument column read like a row without an instrument, as iOS does.
 */
@OptIn(ExperimentalSerializationApi::class)
object VideoSerializer : JsonTransformingSerializer<Video>(Video.generatedSerializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement = PostInstrumentColumns.sanitize(element)
}

/**
 * The eight instrument columns of a feed row, checked the way iOS `PostInstrumentSummary.init(from:)`
 * decodes them. iOS wraps that decode in `try?`, so a value of the wrong type in any column but
 * `instrument_kind` leaves the post without an instrument; a wrong `instrument_kind` reads as a
 * copy. On Android the columns are typed fields of [Video], where a wrong type would fail the
 * whole row; this removes the offending columns first instead. Null and absent are always fine
 * (`decodeIfPresent`).
 */
internal object PostInstrumentColumns {
    const val HAS = "has_instrument"
    const val NAME = "instrument_spec_name"
    const val KIND = "instrument_kind"
    const val REMIXES_ALLOWED = "instrument_remixes_allowed"
    const val AI_GENERATED = "instrument_ai_generated"
    const val SOURCE_ID = "instrument_source_id"
    const val SOURCE_USERNAME = "instrument_source_username"
    const val REMIX_COUNT = "instrument_remix_count"
    val ALL = listOf(HAS, NAME, KIND, REMIXES_ALLOWED, AI_GENERATED, SOURCE_ID, SOURCE_USERNAME, REMIX_COUNT)

    /** Swift's `UUID(uuidString:)` form: 8-4-4-4-12 hex digits, either case. */
    private val UUID_FORM = Regex("^[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}$")

    fun sanitize(element: JsonElement): JsonElement {
        if (element !is JsonObject || ALL.none { it in element }) return element
        fun ok(key: String, check: (JsonPrimitive) -> Boolean): Boolean {
            val value = element[key] ?: return true
            if (value is JsonNull) return true
            return value is JsonPrimitive && check(value)
        }
        val isString = { p: JsonPrimitive -> p.isString }
        val isBool = { p: JsonPrimitive -> !p.isString && p.booleanOrNull != null }
        val readable = ok(HAS, isBool) && ok(NAME, isString) && ok(REMIXES_ALLOWED, isBool) &&
            ok(AI_GENERATED, isBool) && ok(SOURCE_ID) { it.isString && UUID_FORM.matches(it.content) } &&
            ok(SOURCE_USERNAME, isString) && ok(REMIX_COUNT) { !it.isString && it.content.toIntOrNull() != null }
        return when {
            !readable -> JsonObject(element - ALL.toSet())
            !ok(KIND, isString) -> JsonObject(element - KIND)
            else -> element
        }
    }
}

/** `sound_setup` → [SoundSetup.decodeValidOrNull]; never throws. */
object LenientSoundSetupSerializer : KSerializer<SoundSetup?> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("handstrudel.LenientSoundSetup")

    override fun serialize(encoder: Encoder, value: SoundSetup?) {
        val json = encoder as JsonEncoder
        json.encodeJsonElement(value?.let { SoundSetupJson.encodeToJsonElement(SoundSetup.serializer(), it) } ?: JsonNull)
    }

    override fun deserialize(decoder: Decoder): SoundSetup? {
        val element = (decoder as JsonDecoder).decodeJsonElement()
        return if (element is JsonNull) null else SoundSetup.decodeValidOrNull(element)
    }
}
