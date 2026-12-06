package com.handstrudel.social.instruments

import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentLoadException
import com.handstrudel.social.data.PostgrestException
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.data.SocialException
import com.handstrudel.social.data.SupabaseRest
import com.handstrudel.social.model.InstrumentChainLink
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "Backend contract"). iOS `FeedService.instrument(for:)`
// and `instrumentChain(for:)` in `Social/PostInstruments.swift`.

/** Reads a post's instrument file and its remix chain, as the viewer. */
class PostInstrumentService(private val rest: SupabaseRest) {
    /**
     * A post's instrument file, read when a viewer plays, saves or remixes it, and validated by
     * the loader before anything uses it:
     * `GET rest/v1/videos?select=instrument_spec&id=eq.<uuid>&limit=1`.
     *
     * Throws [SocialException] ([NO_LONGER_AVAILABLE]) for a missing row or a null spec, and
     * [InstrumentLoadException] (the document's text) for a file the loader refuses.
     */
    suspend fun instrument(videoId: UUID): InstrumentDocument {
        val body = rest.from("videos").select("instrument_spec").eq("id", videoId).limit(1).execute().body
        val rows = RestJson.parseToJsonElement(body) as? JsonArray
            ?: throw SocialException("Unexpected response.")
        val json = (rows.firstOrNull() as? JsonObject)?.get("instrument_spec")
        if (json == null || json is JsonNull) throw SocialException(NO_LONGER_AVAILABLE)
        return InstrumentDocument.fromJson(json)
    }

    /** `POST rest/v1/rpc/instrument_remix_chain` `{"target_video": "<uuid>"}`: the post first, then each source. */
    suspend fun chain(videoId: UUID): List<InstrumentChainLink> {
        val body = rest.rpc("instrument_remix_chain", buildJsonObject { put("target_video", videoId.toString().lowercase()) })
        return RestJson.decodeFromString(ListSerializer(InstrumentChainLink.serializer()), body)
    }

    companion object {
        const val NO_LONGER_AVAILABLE = "This post's instrument is no longer available."

        /**
         * The one text here that is not iOS's. iOS shows `error.localizedDescription`, which for a
         * lost connection is the system's text; an Android exception's message is written for
         * developers, so every failure that is not the app's own or the server's gets this.
         */
        const val LOAD_FAILED = "Couldn't load this instrument. Check your connection and try again."

        /** The text to show for a failed load; null for a cancellation. */
        fun message(error: Throwable): String? = when (error) {
            is CancellationException -> null
            is SocialException -> error.message
            is InstrumentLoadException -> error.message
            is PostgrestException -> error.message
            is MyInstrumentsException -> error.message
            else -> LOAD_FAILED
        }
    }
}
