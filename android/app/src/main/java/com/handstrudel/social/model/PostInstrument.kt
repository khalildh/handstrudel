package com.handstrudel.social.model

import com.handstrudel.common.UuidSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * iOS `InstrumentChainLink`: one step of an instrument's remix chain, from
 * `rpc/instrument_remix_chain`. Depth 0 is the post itself, then each source in turn (at most 50).
 */
@Serializable
data class InstrumentChainLink(
    val depth: Int,
    @SerialName("video_id") @Serializable(with = UuidSerializer::class) val videoId: UUID,
    val username: String? = null,
    @SerialName("instrument_name") val instrumentName: String? = null,
    @SerialName("instrument_kind") val instrumentKind: String? = null,
) {
    /** iOS `kind`: `own`, `copy` or `remix`; null when the row does not say. */
    val kind: PostInstrumentSummary.Kind? get() = PostInstrumentSummary.Kind.entries.firstOrNull { it.raw == instrumentKind }
}

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "Chip on posts", 3.7). Complete from the
// 1.0.3 seams commit. `Video.postInstrument` builds it from the row's instrument columns.

/**
 * iOS `PostInstrumentSummary` (`Social/PostInstruments.swift`): what a feed row says about the
 * instrument a post was played on. The file itself is fetched on demand
 * (`get_video_instrument`), never with the feed.
 */
data class PostInstrumentSummary(
    val name: String,
    val kind: Kind,
    val remixesAllowed: Boolean = true,
    val aiGenerated: Boolean = false,
    /** Null when the source is gone, hidden or blocked; credit is then left out, never moved. */
    val sourceVideoId: UUID? = null,
    val sourceUsername: String? = null,
    val remixCount: Int? = null,
) {
    enum class Kind(val raw: String) {
        /** The poster made it. */
        OWN("own"),
        /** Played unchanged from another post ([sourceVideoId] made it). */
        COPY("copy"),
        /** An edited copy of [sourceVideoId]'s instrument. */
        REMIX("remix");

        companion object {
            /** iOS `(try? row.decode(Kind.self, …)) ?? .copy`: anything unknown or missing is a copy. */
            fun from(raw: String?): Kind = entries.firstOrNull { it.raw == raw } ?: COPY
        }
    }

    /** "Instrument by @creator" (or "Remix by @poster"), when the creator can be shown. */
    fun credit(poster: String?): String? = when (kind) {
        Kind.OWN -> poster?.let { "Instrument by @$it" }
        Kind.COPY -> sourceUsername?.let { "Instrument by @$it" }
        Kind.REMIX -> poster?.let { "Remix by @$it" }
    }

    val remixLine: String?
        get() = if (kind == Kind.REMIX && sourceUsername != null) "Remix of @$sourceUsername's instrument" else null

    val remixCountLine: String?
        get() {
            val count = remixCount ?: return null
            if (count <= 0) return null
            return if (count == 1) "1 remix" else "$count remixes"
        }

    companion object {
        /**
         * iOS `init(from:)` over a feed row's columns: absent unless `has_instrument` is true;
         * a missing name is "Instrument"; a row that doesn't say is not remixable and not AI.
         */
        fun fromColumns(
            hasInstrument: Boolean?,
            name: String?,
            kind: String?,
            remixesAllowed: Boolean?,
            aiGenerated: Boolean?,
            sourceVideoId: UUID?,
            sourceUsername: String?,
            remixCount: Int?,
        ): PostInstrumentSummary? {
            if (hasInstrument != true) return null
            return PostInstrumentSummary(
                name = name ?: "Instrument",
                kind = Kind.from(kind),
                remixesAllowed = remixesAllowed ?: false,
                aiGenerated = aiGenerated ?: false,
                sourceVideoId = sourceVideoId,
                sourceUsername = sourceUsername,
                remixCount = remixCount,
            )
        }
    }
}
