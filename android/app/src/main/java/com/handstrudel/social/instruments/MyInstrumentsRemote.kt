package com.handstrudel.social.instruments

import com.handstrudel.common.UuidSerializer
import com.handstrudel.social.data.PostgrestException
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.data.SupabaseRest
import com.handstrudel.social.model.Video
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.UUID

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "My instruments"). iOS `MyInstrumentsRemote`
// in `Social/MyInstruments.swift`.

/**
 * The account's instruments (`public.my_instruments`). Reads and writes go through the
 * signed-in client, so row-level security applies: a player only ever sees their own rows, and
 * saving or remixing a post's instrument needs its creator's "Allow remixes".
 */
interface MyInstrumentsRemote {
    /** A row as the server sends it, and (without the dates) as the app inserts it. */
    @Serializable
    data class Row(
        @Serializable(with = UuidSerializer::class) val id: UUID,
        val spec: JsonElement,
        val kind: String,
        @SerialName("source_video_id") @Serializable(with = UuidSerializer::class) val sourceVideoId: UUID? = null,
        @SerialName("created_at") val createdAt: String? = null,
        @SerialName("updated_at") val updatedAt: String? = null,
    ) {
        val createdAtInstant: Instant? get() = createdAt?.let(Video::parseTimestamp)
        val updatedAtInstant: Instant? get() = updatedAt?.let(Video::parseTimestamp)
    }

    /** Insert outcomes the store handles (iOS `InsertError`); any other failure throws. */
    enum class InsertResult {
        /** Stored. */
        UPLOADED,
        /** Already there (`23505`): treated as uploaded. */
        DUPLICATE,
        /** Row-level security said no (`42501`), for example the creator turned remixes off since. */
        REFUSED,
    }

    suspend fun fetch(): List<Row>
    suspend fun insert(row: Row): InsertResult
    suspend fun update(id: UUID, spec: JsonElement)
    suspend fun delete(id: UUID)
}

/** The live remote over [SupabaseRest], with the user's token. */
class SupabaseMyInstrumentsRemote(private val rest: SupabaseRest) : MyInstrumentsRemote {
    override suspend fun fetch(): List<MyInstrumentsRemote.Row> {
        val body = rest.from(TABLE).select("id, spec, kind, source_video_id, created_at, updated_at")
            .order("created_at", ascending = false).limit(MyInstrumentsStore.LIMIT).execute().body
        return RestJson.decodeFromString(ListSerializer(MyInstrumentsRemote.Row.serializer()), body)
    }

    override suspend fun insert(row: MyInstrumentsRemote.Row): MyInstrumentsRemote.InsertResult {
        return try {
            rest.from(TABLE).insert(insertBody(row)).execute()
            MyInstrumentsRemote.InsertResult.UPLOADED
        } catch (e: PostgrestException) {
            when (e.code) {
                "42501" -> MyInstrumentsRemote.InsertResult.REFUSED
                "23505" -> MyInstrumentsRemote.InsertResult.DUPLICATE
                else -> throw e
            }
        }
    }

    override suspend fun update(id: UUID, spec: JsonElement) {
        rest.from(TABLE).update(buildJsonObject { put("spec", spec) }).eq("id", id).execute()
    }

    override suspend fun delete(id: UUID) {
        rest.from(TABLE).delete().eq("id", id).execute()
    }

    companion object {
        const val TABLE = "my_instruments"

        /** iOS inserts `Row(id:spec:kind:sourceVideoID:)`: the dates are left to the server, a nil source is omitted. */
        internal fun insertBody(row: MyInstrumentsRemote.Row): JsonObject = buildJsonObject {
            put("id", row.id.toString().lowercase())
            put("spec", row.spec)
            put("kind", row.kind)
            row.sourceVideoId?.let { put("source_video_id", it.toString().lowercase()) }
        }
    }
}
