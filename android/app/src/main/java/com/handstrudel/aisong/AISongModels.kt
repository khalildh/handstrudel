package com.handstrudel.aisong

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * The client side of the AI songs contract, version 1 (docs/ai-songs.md section 4). Pure JVM.
 *
 * Every answer is decoded by hand from a [JsonObject] so the decoding rules of 4.2 (required
 * keys, "available but incomplete reads as not available", key-by-key copy fallbacks) are
 * explicit and unit-tested against `supabase/functions/_shared/ai-songs/contract-v1.json`.
 * Unknown keys are ignored everywhere.
 */
object AISongContract {
    const val VERSION = 1
    const val FUNCTION = "ai-songs"
    const val STATUS_RPC = "ai_song_status"
    const val ACCEPT_RPC = "ai_song_accept_terms"
    const val WITHDRAW_RPC = "ai_song_withdraw_consent"
    const val PLATFORM = "android"

    /** Lenient JSON for answers (unknown keys ignored). */
    val json: Json = Json { ignoreUnknownKeys = true; isLenient = false }
}

/** The source formats of 3.2. Anything else means "not available". */
enum class AISongFormat(val wire: String, val contentType: String, val ext: String) {
    WAV("wav", "audio/wav", "wav"),
    M4A("m4a", "audio/mp4", "m4a");

    companion object {
        fun of(wire: String?): AISongFormat? = entries.firstOrNull { it.wire == wire }
    }
}

data class AISongSourceSpec(
    val format: AISongFormat,
    val contentType: String,
    val minSeconds: Double,
    val maxSeconds: Double,
    val maxBytes: Long,
)

data class AISongConsentLink(val label: String, val url: String) {
    /** Only `https` links are opened (2.6). */
    val isOpenable: Boolean get() = url.lowercase(Locale.ROOT).startsWith("https://")
}

data class AISongConsent(
    val version: Int,
    val accepted: Boolean,
    val acceptedAt: Instant?,
    val title: String,
    val body: List<String>,
    val agree: String,
    val links: List<AISongConsentLink>,
) {
    companion object {
        const val DEFAULT_TITLE = "Before you make an AI song"
        const val DEFAULT_AGREE = "I'm 18 or older. Send my takes to Suno"
    }
}

/** 4.2: decodes only with `limit`, `used`, `remaining` and `resets_at` all present. */
data class AISongAllowance(val limit: Int, val used: Int, val remaining: Int, val resetsAt: Instant)

data class AISongActiveJob(val id: UUID, val sourceId: UUID?, val createdAt: Instant?)

data class AISongPreset(val id: String, val label: String)

data class AISongStyleSpec(val textMin: Int, val textMax: Int, val presets: List<AISongPreset>)

/**
 * The last successful answer of `ai_song_status` (4.2). [available] already folds in the
 * decoding rule "available, but a required part does not decode → not available".
 */
data class AISongStatus(
    val contract: Int,
    val available: Boolean,
    val signedIn: Boolean,
    val library: Boolean,
    val requiresPlus: Boolean = true,
    /**
     * 4.2 (15.12): the free AI songs this account can still make without HandStrudel+. 0 when
     * missing, null or not a non-negative integer (a signed-out answer, an older server).
     */
    val freeRemaining: Int = 0,
    /**
     * Whether the answer carried a usable `free_remaining` (as iOS `freeRemainingKnown`), so the
     * app can tell "you've used your free AI song" from a server that does not say (2.7).
     */
    val freeRemainingKnown: Boolean = false,
    /** 4.2 (15.12): display only, never gated on (2.7). False when missing or not a boolean. */
    val plusActive: Boolean = false,
    val consent: AISongConsent? = null,
    val allowance: AISongAllowance? = null,
    val dailyCapacityFull: Boolean = false,
    val dailyResetsAt: Instant? = null,
    val activeJob: AISongActiveJob? = null,
    val vocals: Boolean = false,
    val save: Boolean = false,
    val share: Boolean = false,
    val source: AISongSourceSpec? = null,
    val style: AISongStyleSpec? = null,
    val copy: AISongCopy = AISongCopy(),
    val pollSeconds: Int = DEFAULT_POLL_SECONDS,
) {
    companion object {
        const val DEFAULT_POLL_SECONDS = 5

        /** Null is "no answer" (2.2): the body is not JSON, or a required key is missing. */
        fun decode(body: String): AISongStatus? {
            val obj = runCatching { AISongContract.json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
            return decode(obj)
        }

        fun decode(obj: JsonObject): AISongStatus? {
            val contract = obj.int("contract") ?: return null
            val available = obj.bool("available") ?: return null
            val signedIn = obj.bool("signed_in") ?: return null
            val library = obj.bool("library") ?: return null
            val source = obj.obj("source")?.let(::decodeSource)
            val consent = obj.obj("consent")?.let(::decodeConsent)
            val allowance = obj.obj("allowance")?.let(::decodeAllowance)
            val style = obj.obj("style")?.let(::decodeStyle)
            val capacity = obj.string("daily_capacity")
            val capacityKnown = capacity == "open" || capacity == "full"
            val complete = source != null && (!signedIn || (consent != null && allowance != null && style != null && capacityKnown))
            return AISongStatus(
                contract = contract,
                available = available && contract == AISongContract.VERSION && complete,
                signedIn = signedIn,
                library = library,
                requiresPlus = obj.bool("requires_plus") ?: true,
                freeRemaining = decodeFreeRemaining(obj) ?: 0,
                freeRemainingKnown = decodeFreeRemaining(obj) != null,
                plusActive = obj.bool("plus_active") ?: false,
                consent = consent,
                allowance = allowance,
                dailyCapacityFull = capacity == "full",
                dailyResetsAt = obj.instant("daily_resets_at"),
                activeJob = obj.obj("active_job")?.let(::decodeActiveJob),
                vocals = obj.bool("vocals") ?: false,
                save = obj.bool("save") ?: false,
                share = obj.bool("share") ?: false,
                source = source,
                style = style,
                copy = AISongCopy.from(obj.obj("copy")),
                pollSeconds = obj.int("poll_seconds") ?: DEFAULT_POLL_SECONDS,
            )
        }

        /**
         * `free_remaining` (4.2): a JSON number that is a non-negative integer (1.0 counts as 1),
         * else null. A string, boolean, fraction, negative number, object or array is null, like
         * a missing key, and reads as 0. The cases are the shared table
         * `supabase/functions/_shared/ai-songs/status-lenient-cases.json`, for iOS too.
         */
        internal fun decodeFreeRemaining(obj: JsonObject): Int? = obj.int("free_remaining")?.takeIf { it >= 0 }

        private fun decodeSource(o: JsonObject): AISongSourceSpec? {
            val format = AISongFormat.of(o.string("format")) ?: return null
            return AISongSourceSpec(
                format = format,
                contentType = o.string("content_type") ?: format.contentType,
                minSeconds = o.double("min_seconds") ?: return null,
                maxSeconds = o.double("max_seconds") ?: return null,
                maxBytes = o.long("max_bytes") ?: return null,
            )
        }

        /**
         * 4.2: `version`, `accepted` and a `body` array of strings with at least one non-blank
         * paragraph are required (without text there is nothing to agree to); a missing or blank
         * `title` or `agree` uses its default. The same rules as iOS `AISongConsent`.
         */
        private fun decodeConsent(o: JsonObject): AISongConsent? {
            val bodyArray = o["body"] as? JsonArray ?: return null
            val body = bodyArray.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null }
            if (body.none { it.isNotBlank() }) return null
            return AISongConsent(
                version = o.int("version") ?: return null,
                accepted = o.bool("accepted") ?: return null,
                acceptedAt = o.instant("accepted_at"),
                title = o.string("title")?.takeIf { it.isNotBlank() } ?: AISongConsent.DEFAULT_TITLE,
                body = body,
                agree = o.string("agree")?.takeIf { it.isNotBlank() } ?: AISongConsent.DEFAULT_AGREE,
                links = (o["links"] as? JsonArray)?.mapNotNull { link ->
                    val l = link as? JsonObject ?: return@mapNotNull null
                    AISongConsentLink(l.string("label") ?: return@mapNotNull null, l.string("url") ?: return@mapNotNull null)
                } ?: emptyList(),
            )
        }

        private fun decodeAllowance(o: JsonObject): AISongAllowance? {
            return AISongAllowance(
                limit = o.int("limit") ?: return null,
                used = o.int("used") ?: return null,
                remaining = o.int("remaining") ?: return null,
                resetsAt = o.instant("resets_at") ?: return null,
            )
        }

        private fun decodeStyle(o: JsonObject): AISongStyleSpec? {
            return AISongStyleSpec(
                textMin = o.int("text_min") ?: AISongStyleRule.DEFAULT_MIN,
                textMax = o.int("text_max") ?: AISongStyleRule.DEFAULT_MAX,
                presets = (o["presets"] as? JsonArray)?.mapNotNull { p ->
                    val preset = p as? JsonObject ?: return@mapNotNull null
                    AISongPreset(preset.string("id") ?: return@mapNotNull null, preset.string("label") ?: return@mapNotNull null)
                } ?: return null,
            )
        }

        private fun decodeActiveJob(o: JsonObject): AISongActiveJob? {
            return AISongActiveJob(
                id = o.uuid("id") ?: return null,
                sourceId = o.uuid("source_id"),
                createdAt = o.instant("created_at"),
            )
        }
    }
}

/**
 * The strings of 2.1 that name or credit the provider. Each one falls back to its default when
 * the server's key is missing or empty.
 */
data class AISongCopy(
    val label: String = LABEL,
    val shareText: String = SHARE_TEXT,
    val fileSuffix: String = FILE_SUFFIX,
    val buttonNote: String = BUTTON_NOTE,
    val sendNote: String = SEND_NOTE,
    val createNote: String = CREATE_NOTE,
    val vocalsNote: String = VOCALS_NOTE,
    val waitingNote: String = WAITING_NOTE,
    val rightsNote: String = RIGHTS_NOTE,
    val plusNote: String = PLUS_NOTE,
) {
    /**
     * `plus_note` with `{limit}` replaced; with no known limit, each sentence holding `{limit}`
     * is left out (2.1).
     */
    fun plusNote(limit: Int?): String =
        if (limit != null) plusNote.replace("{limit}", limit.toString()) else withoutLimitSentence(plusNote)

    companion object {
        const val LABEL = "AI-generated · Made with Suno"
        const val SHARE_TEXT = "AI-generated song made with HandStrudel and Suno."
        const val FILE_SUFFIX = "Made with Suno"
        const val BUTTON_NOTE = "AI-generated with Suno"
        const val SEND_NOTE = "Sends this take's sound to Suno."
        const val CREATE_NOTE = "Suno makes a new AI version inspired by your take. It can sound different from what you played. It usually takes a few minutes and comes back as one or two versions."
        const val VOCALS_NOTE = "Off makes an instrumental. On, the AI version can include sung vocals."
        const val WAITING_NOTE = "Suno is working on it. This usually takes a few minutes."
        const val RIGHTS_NOTE = "For personal use. AI songs are generated by Suno and can differ from what you played."
        const val PLUS_NOTE = "Make up to {limit} AI songs a month, inspired by your takes. A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro."

        /** The three strings a `fake` job uses instead of [AISongCopy] (2.1). */
        const val FAKE_LABEL = "AI-generated · Test song (not made by Suno)"
        const val FAKE_SHARE_TEXT = "Test song from HandStrudel."
        const val FAKE_FILE_SUFFIX = "test"

        /**
         * Drops each sentence holding `{limit}`: from just after the previous ". " (or the start)
         * to just after the next ". " (or the end). The same as iOS `AISongText.withoutLimitSentence`.
         */
        fun withoutLimitSentence(text: String): String {
            var result = text
            while (true) {
                val marker = result.indexOf("{limit}")
                if (marker < 0) return result
                val previous = if (marker == 0) -1 else result.lastIndexOf(". ", marker - 1)
                val start = if (previous < 0) 0 else previous + 2
                val next = result.indexOf(". ", marker + "{limit}".length)
                val end = if (next < 0) result.length else next + 2
                result = (result.substring(0, start) + result.substring(end)).trim()
            }
        }

        fun from(o: JsonObject?): AISongCopy {
            fun pick(key: String, default: String) = o?.string(key)?.takeIf { it.isNotBlank() } ?: default
            return AISongCopy(
                label = pick("label", LABEL),
                shareText = pick("share_text", SHARE_TEXT),
                fileSuffix = pick("file_suffix", FILE_SUFFIX),
                buttonNote = pick("button_note", BUTTON_NOTE),
                sendNote = pick("send_note", SEND_NOTE),
                createNote = pick("create_note", CREATE_NOTE),
                vocalsNote = pick("vocals_note", VOCALS_NOTE),
                waitingNote = pick("waiting_note", WAITING_NOTE),
                rightsNote = pick("rights_note", RIGHTS_NOTE),
                plusNote = pick("plus_note", PLUS_NOTE),
            )
        }
    }
}

/** Job states of 4.8. An unknown value is read as [FAILED] (4.1). */
enum class AISongJobStatus(val wire: String) {
    AWAITING_UPLOAD("awaiting_upload"),
    QUEUED("queued"),
    GENERATING("generating"),
    READY("ready"),
    FAILED("failed");

    /** Queued or generating: being made, cannot be deleted, is polled. */
    val isActive: Boolean get() = this == QUEUED || this == GENERATING

    companion object {
        fun of(wire: String?): AISongJobStatus = entries.firstOrNull { it.wire == wire } ?: FAILED
    }
}

data class AISongJobStyle(val preset: String?, val label: String, val text: String?)

data class AISongJobSource(val kind: String, val id: UUID?, val seconds: Double?)

/**
 * How a version plays (4.5, `versions[].playback`, additive in 1.0.3). [AUDIO]: the file at `url`,
 * as in 1.0.2 (also when an older server sends no `playback`). [EMBED]: no file; the provider's
 * embed player at `embed_url`. [UNKNOWN]: a kind this app does not know, shown as unavailable.
 */
enum class AISongPlaybackKind { AUDIO, EMBED, UNKNOWN }

data class AISongVersion(
    val n: Int,
    val contentType: String,
    val ext: String,
    val bytes: Long?,
    val seconds: Double?,
    val reported: Boolean,
    val url: String?,
    val urlExpiresAt: Instant?,
    val playback: AISongPlaybackKind = AISongPlaybackKind.AUDIO,
    /** `https://suno.com/embed/<clip id>` exactly ([AISongEmbed.isEmbedUrl]), else null. */
    val embedUrl: String? = null,
    val clipId: String? = null,
    /** The provider's title and style tags, for display; blank reads as null. */
    val title: String? = null,
    val style: String? = null,
    /** The song's public page (`https://suno.com/song/<clip id>`), for Share only. */
    val songUrl: String? = null,
    /** The provider's cover image ([AISongEmbed.isCoverUrl]), else null. */
    val coverImageUrl: String? = null,
) {
    val isEmbed: Boolean get() = playback == AISongPlaybackKind.EMBED

    /** An embed version that can be played here: not reported, with a trusted player link. */
    val playsInEmbed: Boolean get() = isEmbed && !reported && embedUrl != null

    /**
     * A version this app cannot play: an unknown playback kind, or an embed without a usable
     * player link. Reported versions are not counted (they show the reported text instead).
     */
    val isUnavailable: Boolean get() = !reported && (playback == AISongPlaybackKind.UNKNOWN || (isEmbed && embedUrl == null))

    companion object {
        /**
         * 4.5: `playback` missing or null is a 1.0.2 answer, so [AISongPlaybackKind.AUDIO];
         * an object with `kind` `"audio"` or `"embed"` is that kind; anything else (an unknown or
         * missing kind, or `playback` that is not an object) is [AISongPlaybackKind.UNKNOWN].
         */
        fun playbackKind(playback: JsonElement?): AISongPlaybackKind {
            if (playback == null || playback is JsonNull) return AISongPlaybackKind.AUDIO
            val kind = (playback as? JsonObject)?.string("kind")
            return when (kind) {
                "audio" -> AISongPlaybackKind.AUDIO
                "embed" -> AISongPlaybackKind.EMBED
                else -> AISongPlaybackKind.UNKNOWN
            }
        }

        /** One version of a job, or null without a whole `n` (4.2: the rest are kept). */
        fun decode(version: JsonObject): AISongVersion? {
            val n = version.int("n") ?: return null
            val contentType = version.string("content_type") ?: DEFAULT_CONTENT_TYPE
            val playback = playbackKind(version["playback"])
            val reported = version.bool("reported") ?: false
            val embed = playback == AISongPlaybackKind.EMBED
            return AISongVersion(
                n = n,
                contentType = contentType,
                ext = fileExtension(version.string("ext"), contentType),
                bytes = version.long("bytes"),
                seconds = version.double("seconds"),
                reported = reported,
                // An embed has no file: a `url` sent with one is never used.
                url = if (embed) null else version.string("url"),
                urlExpiresAt = if (embed) null else version.instant("url_expires_at"),
                playback = playback,
                embedUrl = if (embed && !reported) version.obj("playback")?.string("embed_url")?.takeIf(AISongEmbed::isEmbedUrl) else null,
                clipId = version.string("clip_id")?.takeIf { it.isNotBlank() },
                title = version.string("title")?.trim()?.takeIf { it.isNotEmpty() },
                style = version.string("style")?.trim()?.takeIf { it.isNotEmpty() },
                songUrl = if (reported) null else version.string("song_url")?.takeIf(AISongEmbed::isSongUrl),
                coverImageUrl = version.string("cover_image_url")?.takeIf(AISongEmbed::isCoverUrl),
            )
        }

        /** The content type of a version that has none (the same default as iOS). */
        const val DEFAULT_CONTENT_TYPE = "application/octet-stream"

        /**
         * The extension of saved, shared and cached files (2.1): `ext` keeping only ASCII letters
         * and digits; when that is empty it follows `content_type`, else `bin`.
         */
        fun fileExtension(ext: String?, contentType: String): String {
            val clean = (ext ?: "").filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
            if (clean.isNotEmpty()) return clean
            return when (contentType.substringBefore(';').trim().lowercase(Locale.ROOT)) {
                "audio/mpeg" -> "mp3"
                "audio/wav" -> "wav"
                "audio/mp4" -> "m4a"
                else -> "bin"
            }
        }
    }
}

/** The job object of 4.5. */
data class AISongJob(
    val id: UUID,
    val status: AISongJobStatus,
    val failure: String?,
    val provider: String,
    val createdAt: Instant?,
    val finishedAt: Instant?,
    val style: AISongJobStyle,
    val instrumental: Boolean,
    val source: AISongJobSource?,
    val versions: List<AISongVersion>,
) {
    val isFake: Boolean get() = provider == "fake"

    /** The library row's artwork: the first version's cover that is not reported, if any (2.12, 4.5). */
    val coverImageUrl: String? get() = versions.firstOrNull { !it.reported && it.coverImageUrl != null }?.coverImageUrl

    companion object {
        fun decode(o: JsonObject): AISongJob? {
            val style = o.obj("style")
            val source = o.obj("source")
            return AISongJob(
                id = o.uuid("id") ?: return null,
                status = AISongJobStatus.of(o.string("status")),
                failure = o.string("failure"),
                provider = o.string("provider") ?: "suno",
                createdAt = o.instant("created_at"),
                finishedAt = o.instant("finished_at"),
                style = AISongJobStyle(
                    preset = style?.string("preset"),
                    label = style?.string("label") ?: AISongText.STYLE_OWN,
                    text = style?.string("text"),
                ),
                instrumental = o.bool("instrumental") ?: true,
                source = source?.let { AISongJobSource(it.string("kind") ?: "draft", it.uuid("id"), it.double("seconds")) },
                versions = (o["versions"] as? JsonArray)?.mapNotNull { v ->
                    (v as? JsonObject)?.let(AISongVersion::decode)
                }?.sortedBy { it.n } ?: emptyList(),
            )
        }
    }
}

/** `upload` of a `create` answer (4.6, 4.7). */
data class AISongUpload(val method: String, val url: String, val headers: Map<String, String>, val expiresAt: Instant?)

data class AISongCreateResult(val job: AISongJob, val upload: AISongUpload?) {
    companion object {
        fun decode(o: JsonObject): AISongCreateResult? {
            val job = o.obj("job")?.let(AISongJob::decode) ?: return null
            val upload = o.obj("upload")?.let { u ->
                AISongUpload(
                    method = u.string("method") ?: "PUT",
                    url = u.string("url") ?: return@let null,
                    // 4.2: a header whose value is not a string (JsonNull is a JsonPrimitive
                    // too) or is blank is left out.
                    headers = (u["headers"] as? JsonObject)?.mapNotNull { (k, v) ->
                        (v as? JsonPrimitive)?.takeIf { it.isString }?.content
                            ?.takeIf { it.isNotBlank() }?.let { k to it }
                    }?.toMap() ?: emptyMap(),
                    expiresAt = u.instant("expires_at"),
                )
            }
            return AISongCreateResult(job, upload)
        }
    }
}

data class AISongPage(val jobs: List<AISongJob>, val next: String?) {
    companion object {
        fun decode(o: JsonObject): AISongPage? {
            return AISongPage(
                jobs = (o["jobs"] as? JsonArray ?: return null).mapNotNull { (it as? JsonObject)?.let(AISongJob::decode) },
                next = o.string("next"),
            )
        }
    }
}

/** The link both pushes carry (section 0); routed only when it is exactly this. */
object AISongLink {
    const val URL = "handstrudel://ai-songs"
    fun isLink(url: String?): Boolean = url == URL

    /** What `AISongServices` installs as `LinkHooks.aiSongs`: [open] for exactly [URL], else false. */
    fun hook(open: () -> Unit): (String) -> Boolean = { url ->
        if (isLink(url)) {
            open()
            true
        } else {
            false
        }
    }
}

// ---- JSON helpers -------------------------------------------------------------------------

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.prim(key: String): JsonPrimitive? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }

internal fun JsonObject.string(key: String): String? = prim(key)?.takeIf { it.isString }?.content

internal fun JsonObject.bool(key: String): Boolean? = prim(key)?.takeIf { !it.isString }?.booleanOrNull

internal fun JsonObject.int(key: String): Int? = prim(key)?.takeIf { !it.isString }?.let { it.intOrNull ?: it.doubleOrNull?.takeIf { d -> d % 1.0 == 0.0 }?.toInt() }

internal fun JsonObject.long(key: String): Long? = prim(key)?.takeIf { !it.isString }?.let { it.longOrNull ?: it.doubleOrNull?.takeIf { d -> d % 1.0 == 0.0 }?.toLong() }

internal fun JsonObject.double(key: String): Double? = prim(key)?.takeIf { !it.isString }?.doubleOrNull

internal fun JsonObject.instant(key: String): Instant? = string(key)?.let { runCatching { Instant.parse(it) }.getOrNull() }

internal fun JsonObject.uuid(key: String): UUID? = string(key)?.let { runCatching { UUID.fromString(it) }.getOrNull() }

/** Lowercase id, as the server compares them (4.1). */
internal fun UUID.wire(): String = toString().lowercase(Locale.ROOT)

internal fun JsonElement?.asObject(): JsonObject? = this as? JsonObject
