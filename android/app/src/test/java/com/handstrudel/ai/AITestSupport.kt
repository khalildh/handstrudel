package com.handstrudel.ai

import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.social.instruments.MyInstrument
import com.handstrudel.social.instruments.MyInstrumentsApi
import com.handstrudel.support.SharedFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.UUID

/**
 * The fake function's instrument (docs/android-1.0.3-parity.md 2.5): the `input` of
 * `shared/instruments/fixtures/valid-scale-wheel.json`, read from the repo, with an `ai.` id,
 * `"ai_generated": true`, a name of its own and a field this app doesn't know.
 */
object AIFixtures {
    const val ID = "ai.0123456789ab"

    val scaleWheelInput: JsonObject by lazy {
        Json.parseToJsonElement(SharedFiles.file("shared/instruments/fixtures/valid-scale-wheel.json").readText())
            .jsonObject.getValue("input").jsonObject
    }

    fun instrument(id: String = ID, name: String = "Glow Wheel", vararg extra: Pair<String, JsonElement>): JsonObject =
        JsonObject(
            scaleWheelInput + mapOf(
                "id" to JsonPrimitive(id),
                "name" to JsonPrimitive(name),
                "ai_generated" to JsonPrimitive(true),
                "future_field" to buildJsonObject { put("kept", true) },
            ) + extra,
        )

    /** A 200 body as the function sends it. */
    fun response(
        instrument: JsonElement = instrument(),
        status: String = "ok",
        suggestion: String = "null",
        remaining: Int? = 4,
    ): String =
        """{"instrument":$instrument,"suggested_music":$suggestion,"status":"$status","ai_generated":true,""" +
            """"seed_id":"builtin.scale-wheel","attempts":1,"latency_ms":1200""" +
            (remaining?.let { ""","quota":{"used":1,"limit":5,"remaining":$it}""" } ?: "") + "}"

    fun generated(
        instrument: JsonObject = instrument(),
        status: String = "ok",
        suggestion: String = "null",
        remaining: Int? = 4,
    ): GeneratedInstrument = AIInstrumentClient.decode(response(instrument, status, suggestion, remaining), 200)
}

/**
 * A fake `MyInstrumentsApi` with an "account": [sync] pushes device items to [account] and
 * pulls what the account holds, or fails with [syncFailure].
 */
class FakeMyInstruments(
    val account: MutableMap<UUID, MyInstrument> = linkedMapOf(),
    var limit: Int = 500,
    var syncFailure: String? = null,
) : MyInstrumentsApi {
    override val items = MutableStateFlow<List<MyInstrument>>(emptyList())
    override val syncError = MutableStateFlow<String?>(null)
    val updates = mutableListOf<Pair<UUID, InstrumentDocument>>()
    var syncs = 0

    override fun addCreated(document: InstrumentDocument): Result<MyInstrument> {
        if (items.value.size >= limit) return Result.failure(IllegalStateException("You have $limit instruments. Delete some to keep more."))
        val now = Instant.now()
        val item = MyInstrument(UUID.randomUUID(), document, MyInstrument.Kind.CREATED, createdAt = now, updatedAt = now)
        items.value = listOf(item) + items.value
        return Result.success(item)
    }

    override fun update(id: UUID, document: InstrumentDocument) {
        updates += id to document
        items.value = items.value.map { if (it.id == id && it.isEditable) it.copy(document = document) else it }
    }

    override suspend fun sync() {
        syncs += 1
        syncFailure?.let { syncError.value = it; return }
        syncError.value = null
        items.value.forEach { account[it.id] = it }
        items.value = account.values.sortedByDescending { it.createdAt }
    }

    fun add(item: MyInstrument) { items.value = listOf(item) + items.value }
}
