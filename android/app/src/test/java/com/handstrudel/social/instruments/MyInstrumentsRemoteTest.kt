package com.handstrudel.social.instruments

import com.handstrudel.social.data.PostgrestException
import com.handstrudel.social.fakeRest
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

/** The `my_instruments` requests (docs/android-1.0.3-parity.md 1.4; iOS `MyInstrumentsRemote.live`). */
class MyInstrumentsRemoteTest {
    private val id = UUID.fromString("ABCDEF00-1111-2222-3333-444455556666")
    private val post = UUID.fromString("3F2B8C1E-4A5D-4E6F-9A0B-1C2D3E4F5A6B")
    private val document = InstrumentSamples.generated()

    @Test fun fetchReadsTheAccountsNewestFirst() = runTest {
        val (rest, seen) = fakeRest(token = "jwt") {
            200 to """[{"id":"$id","spec":${document.json},"kind":"saved","source_video_id":"$post",
                       "created_at":"2026-11-23T10:00:00.123456+00:00","updated_at":"2026-11-24T10:00:00+00:00"}]"""
        }
        val rows = SupabaseMyInstrumentsRemote(rest).fetch()
        val request = seen.single()
        assertEquals("GET", request.method)
        assertEquals("/my_instruments", request.path)
        assertEquals("id,spec,kind,source_video_id,created_at,updated_at", request.query("select"))
        assertEquals("created_at.desc.nullslast", request.query("order"))
        assertEquals("500", request.query("limit"))
        assertEquals("Bearer jwt", request.raw.headers["Authorization"])
        val row = rows.single()
        assertEquals(id, row.id)
        assertEquals(document.json, row.spec)
        assertEquals("saved", row.kind)
        assertEquals(post, row.sourceVideoId)
        assertEquals(Instant.parse("2026-11-23T10:00:00.123456Z"), row.createdAtInstant)
        assertEquals(Instant.parse("2026-11-24T10:00:00Z"), row.updatedAtInstant)
    }

    @Test fun insertSendsTheFourColumns() = runTest {
        val (rest, seen) = fakeRest { 201 to "" }
        val result = SupabaseMyInstrumentsRemote(rest).insert(MyInstrumentsRemote.Row(id, document.json, "remixed", post))
        assertEquals(MyInstrumentsRemote.InsertResult.UPLOADED, result)
        val request = seen.single()
        assertEquals("POST", request.method)
        assertEquals("/my_instruments", request.path)
        assertEquals("return=minimal", request.raw.headers["Prefer"])
        val body = Json.parseToJsonElement(request.body!!).jsonObject
        assertEquals(setOf("id", "spec", "kind", "source_video_id"), body.keys)
        assertEquals(JsonPrimitive("abcdef00-1111-2222-3333-444455556666"), body["id"])
        assertEquals(document.json, body["spec"])
        assertEquals(JsonPrimitive("remixed"), body["kind"])
        assertEquals(JsonPrimitive("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b"), body["source_video_id"])

        // No source post: the column is left out; the dates are always the server's.
        val (plain, plainSeen) = fakeRest { 201 to "" }
        SupabaseMyInstrumentsRemote(plain).insert(MyInstrumentsRemote.Row(id, document.json, "created", null, "x", "y"))
        assertEquals(setOf("id", "spec", "kind"), Json.parseToJsonElement(plainSeen.single().body!!).jsonObject.keys)
    }

    @Test fun refusedAndDuplicateInsertsAreOutcomesNotFailures() = runTest {
        val (refusing, _) = fakeRest { 403 to """{"code":"42501","message":"new row violates row-level security policy"}""" }
        assertEquals(MyInstrumentsRemote.InsertResult.REFUSED, SupabaseMyInstrumentsRemote(refusing).insert(MyInstrumentsRemote.Row(id, document.json, "saved", post)))
        val (duplicate, _) = fakeRest { 409 to """{"code":"23505","message":"duplicate key value"}""" }
        assertEquals(MyInstrumentsRemote.InsertResult.DUPLICATE, SupabaseMyInstrumentsRemote(duplicate).insert(MyInstrumentsRemote.Row(id, document.json, "saved", post)))
        val (full, _) = fakeRest { 400 to """{"code":"54000","message":"INSTRUMENT_LIMIT"}""" }
        val error = runCatching { SupabaseMyInstrumentsRemote(full).insert(MyInstrumentsRemote.Row(id, document.json, "created")) }.exceptionOrNull()
        assertTrue("Any other failure fails the sync.", error is PostgrestException)
    }

    @Test fun updateSendsOnlyTheSpec() = runTest {
        val (rest, seen) = fakeRest { 204 to "" }
        SupabaseMyInstrumentsRemote(rest).update(id, document.json)
        val request = seen.single()
        assertEquals("PATCH", request.method)
        assertEquals("/my_instruments", request.path)
        assertEquals("eq.abcdef00-1111-2222-3333-444455556666", request.query("id"))
        val body = Json.parseToJsonElement(request.body!!).jsonObject
        assertEquals(setOf("spec"), body.keys)
        assertEquals(document.json, body["spec"])
    }

    @Test fun deleteNamesTheRow() = runTest {
        val (rest, seen) = fakeRest { 204 to "" }
        SupabaseMyInstrumentsRemote(rest).delete(id)
        val request = seen.single()
        assertEquals("DELETE", request.method)
        assertEquals("/my_instruments", request.path)
        assertEquals("eq.abcdef00-1111-2222-3333-444455556666", request.query("id"))
        assertNull(request.body)
        assertFalse(request.raw.headers.containsKey("Content-Type"))
    }
}
