package com.handstrudel.social

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The two `SupabaseRest.Query` additions of 1.0.2 (`ilike`, `upsert`), against the request
 * shape supabase-swift sends. The file is frozen after the seams commit.
 */
class SupabaseRestQueryTest {
    @Test fun ilikeSendsThePatternAsAFilter() = runBlocking {
        val (rest, seen) = fakeRest { 200 to "[]" }
        rest.from("public_creators").select("id,username").ilike("username", "mak%").limit(8).execute()
        val request = seen.single()
        assertEquals("GET", request.method)
        assertEquals("/public_creators", request.path)
        assertEquals("ilike.mak%", request.query("username"))
        assertEquals("id,username", request.query("select"))
        assertEquals("8", request.query("limit"))
    }

    @Test fun upsertPostsWithTheConflictTargetAndMergesDuplicates() = runBlocking {
        val (rest, seen) = fakeRest(token = "jwt") { 201 to "" }
        val row = buildJsonObject { put("user_id", "11111111-aaaa-1111-1111-111111111111"); put("likes", false) }
        rest.from("notification_preferences").upsert(row, onConflict = "user_id").execute()
        val request = seen.single()
        assertEquals("POST", request.method)
        assertEquals("/notification_preferences", request.path)
        assertEquals("user_id", request.query("on_conflict"))
        assertEquals("resolution=merge-duplicates,return=minimal", request.raw.headers["Prefer"])
        assertEquals(row.toString(), request.body)
        assertEquals("Bearer jwt", request.raw.headers["Authorization"])
    }

    @Test fun upsertCanReturnTheRowAndPlainInsertIsUnchanged() = runBlocking {
        val (rest, seen) = fakeRest { 200 to "[]" }
        val row = buildJsonObject { put("id", 1) }
        rest.from("t").upsert(row, onConflict = "id", returnMinimal = false).execute()
        assertEquals("resolution=merge-duplicates,return=representation", seen.last().raw.headers["Prefer"])

        rest.from("t").insert(row).execute()
        assertEquals("return=minimal", seen.last().raw.headers["Prefer"])
        assertNull(seen.last().query("on_conflict"))
    }
}
