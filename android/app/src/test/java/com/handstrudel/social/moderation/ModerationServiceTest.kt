package com.handstrudel.social.moderation

import com.handstrudel.social.SeenRequest
import com.handstrudel.social.data.PostgrestException
import com.handstrudel.social.fakeRest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.UUID

/**
 * The admin RPCs and the `moderation-media` function as the server sees them (1.0.2 #119; iOS
 * `ModerationService`, `ModerationAccess`). Owner: growth.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModerationServiceTest {
    private fun SeenRequest.json(): JsonObject = Json.parseToJsonElement(body!!).jsonObject
    private fun JsonObject.string(name: String): String? = get(name)?.jsonPrimitive?.content

    // ---- is_moderator ----

    @Test fun theModeratorCheckIsAnRpcWithoutArguments() = runTest {
        val (rest, seen) = fakeRest { 200 to "true" }
        assertTrue(ModerationService(rest).isModerator())
        val request = seen.single()
        assertEquals("POST", request.method)
        assertEquals("/rpc/is_moderator", request.path)
        assertEquals(0, request.json().size)
    }

    @Test fun anyoneElseIsNotAModerator() = runTest {
        assertFalse(ModerationService(fakeRest { 200 to "false" }.first).isModerator())
        // A refusal, a broken answer and a dead connection all count as "no".
        assertFalse(ModerationService(fakeRest { 401 to """{"message":"JWT expired"}""" }.first).isModerator())
        assertFalse(ModerationService(fakeRest { 200 to "null" }.first).isModerator())
        assertFalse(ModerationService(fakeRest { throw IOException("offline") }.first).isModerator())
    }

    // ---- Queue, reports, log ----

    @Test fun theQueueAsksForOnePageOfTheFilterAndSort() = runTest {
        val (rest, seen) = fakeRest { 200 to "[${queueRow()}]" }
        val items = ModerationService(rest).queue(ModerationFilter.HIDDEN, ModerationSort.MOST, offset = 100)
        assertEquals(listOf(MOD_TARGET), items.map { it.targetId })

        val request = seen.single()
        assertEquals("/rpc/moderation_queue", request.path)
        val body = request.json()
        assertEquals(setOf("queue_filter", "sort_by", "page_size", "page_offset"), body.keys)
        assertEquals("hidden", body.string("queue_filter"))
        assertEquals("most", body.string("sort_by"))
        assertEquals(50, body["page_size"]!!.jsonPrimitive.int)
        assertEquals(100, body["page_offset"]!!.jsonPrimitive.int)
        assertEquals(50, ModerationService.PAGE_SIZE)
    }

    @Test fun theFirstQueuePageStartsAtZero() = runTest {
        val (rest, seen) = fakeRest { 200 to "[]" }
        assertTrue(ModerationService(rest).queue(ModerationFilter.OPEN, ModerationSort.NEWEST).isEmpty())
        val body = seen.single().json()
        assertEquals("open", body.string("queue_filter"))
        assertEquals("newest", body.string("sort_by"))
        assertEquals(0, body["page_offset"]!!.jsonPrimitive.int)
    }

    @Test fun aRefusedQueueThrows() = runTest {
        val (rest, _) = fakeRest { 403 to """{"code":"42501","message":"NOT_ADMIN"}""" }
        try {
            ModerationService(rest).queue(ModerationFilter.OPEN, ModerationSort.NEWEST)
            fail("a non-admin can't read the queue")
        } catch (e: PostgrestException) {
            assertEquals("NOT_ADMIN", e.message)
        }
    }

    @Test fun reportsAreReadForOneTarget() = runTest {
        val (rest, seen) = fakeRest { 200 to "[$REPORT_OPEN,$REPORT_REVIEWED]" }
        val reports = ModerationService(rest).reports(queueItem(kind = "comment"))
        assertEquals(listOf("spam", "hate speech"), reports.map { it.reason })

        val request = seen.single()
        assertEquals("/rpc/moderation_item_reports", request.path)
        val body = request.json()
        assertEquals(setOf("target_kind", "target_id"), body.keys)
        assertEquals("comment", body.string("target_kind"))
        assertEquals("aaaaaaaa-0000-4000-8000-000000000001", body.string("target_id"))
    }

    @Test fun theLogIsReadInPages() = runTest {
        val (rest, seen) = fakeRest { 200 to logPage(2) }
        val service = ModerationService(rest)
        assertEquals(listOf(1L, 2L), service.log().map { it.id })
        service.log(offset = 50)

        assertEquals(listOf("/rpc/moderation_log", "/rpc/moderation_log"), seen.map { it.path })
        assertEquals(setOf("page_size", "page_offset"), seen[0].json().keys)
        assertEquals(50, seen[0].json()["page_size"]!!.jsonPrimitive.int)
        assertEquals(0, seen[0].json()["page_offset"]!!.jsonPrimitive.int)
        assertEquals(50, seen[1].json()["page_offset"]!!.jsonPrimitive.int)
    }

    // ---- Actions ----

    @Test fun everyActionHasItsRpc() {
        assertEquals("moderation_hide", ModerationAction.HIDE.rpc)
        assertEquals("moderation_restore", ModerationAction.RESTORE.rpc)
        assertEquals("moderation_dismiss_reports", ModerationAction.DISMISS.rpc)
        assertEquals("moderation_ban_user", ModerationAction.BAN.rpc)
        assertEquals("moderation_unban_user", ModerationAction.UNBAN.rpc)
        assertEquals(setOf(ModerationAction.BAN, ModerationAction.UNBAN), ModerationAction.entries.filter { it.targetsUser }.toSet())
    }

    @Test fun hideRestoreAndDismissActOnThePostOrComment() = runTest {
        val (rest, seen) = fakeRest { 204 to "" }
        val service = ModerationService(rest)
        val item = queueItem(kind = "comment")
        for (action in listOf(ModerationAction.HIDE, ModerationAction.RESTORE, ModerationAction.DISMISS)) {
            service.perform(action, item, "  Spam link \n")
        }
        assertEquals(
            listOf("/rpc/moderation_hide", "/rpc/moderation_restore", "/rpc/moderation_dismiss_reports"),
            seen.map { it.path },
        )
        for (request in seen) {
            val body = request.json()
            assertEquals(setOf("target_kind", "target_id", "note"), body.keys)
            assertEquals("comment", body.string("target_kind"))
            assertEquals("aaaaaaaa-0000-4000-8000-000000000001", body.string("target_id"))
            assertEquals("Spam link", body.string("note"))
        }
    }

    @Test fun banAndUnbanActOnTheAuthor() = runTest {
        val (rest, seen) = fakeRest { 204 to "" }
        val service = ModerationService(rest)
        service.perform(ModerationAction.BAN, queueItem(), "Repeat offender")
        service.perform(ModerationAction.UNBAN, queueItem(banned = true), "")
        assertEquals(listOf("/rpc/moderation_ban_user", "/rpc/moderation_unban_user"), seen.map { it.path })

        val ban = seen[0].json()
        assertEquals(setOf("target_user", "note"), ban.keys)
        assertEquals("cccccccc-0000-4000-8000-000000000003", ban.string("target_user"))
        assertEquals("Repeat offender", ban.string("note"))
        // No note: the argument is left out, so the server default (null) applies.
        assertEquals(setOf("target_user"), seen[1].json().keys)
    }

    @Test fun anEmptyNoteIsNotSent() {
        val item = queueItem()
        assertEquals(setOf("target_kind", "target_id"), ModerationService.params(ModerationAction.HIDE, item, "   ").keys)
        assertEquals(setOf("target_user"), ModerationService.params(ModerationAction.BAN, item, "\n").keys)
        assertEquals("post", ModerationService.params(ModerationAction.DISMISS, item, "").string("target_kind"))
    }

    @Test fun aRefusedActionCarriesTheMessageToShow() = runTest {
        val cases = mapOf(
            "NOT_ADMIN" to "This account isn't a moderator.",
            "AUTHOR_BANNED" to "The author is banned. Unban them to bring their posts back.",
            "CANNOT_BAN_ADMIN" to "Moderators can't be banned.",
            "NOT_BANNED" to "This account isn't banned.",
            "MODERATION_TARGET_NOT_FOUND" to "This item was deleted.",
            "anything else" to "Couldn't complete that. Check your connection and try again.",
        )
        for ((code, message) in cases) {
            val (rest, _) = fakeRest { 400 to """{"code":"P0001","message":"$code"}""" }
            try {
                ModerationService(rest).perform(ModerationAction.RESTORE, queueItem(), "")
                fail("$code should fail")
            } catch (e: ModerationException) {
                assertEquals(message, e.message)
            }
        }
    }

    @Test fun aDeadConnectionFailsWithTheGenericMessage() = runTest {
        val (rest, _) = fakeRest { throw IOException("offline") }
        try {
            ModerationService(rest).perform(ModerationAction.HIDE, queueItem(), "")
            fail("the action can't have gone through")
        } catch (e: ModerationException) {
            assertEquals("Couldn't complete that. Check your connection and try again.", e.message)
        }
    }

    // ---- moderation-media ----

    @Test fun signedMediaIsAskedForDistinctIds() = runTest {
        val a = UUID.fromString("AAAAAAAA-1111-4000-8000-000000000001")
        val b = UUID.fromString("BBBBBBBB-2222-4000-8000-000000000002")
        val (rest, seen) = fakeRest {
            200 to """{"media":{
                "aaaaaaaa-1111-4000-8000-000000000001":{"video":"https://signed.test/a.mp4?sig=1","thumb":"https://signed.test/a.jpg?sig=1"},
                "not-a-uuid":{"video":"https://signed.test/x.mp4","thumb":"https://signed.test/x.jpg"}
            }}"""
        }
        val media = ModerationService(rest).media(listOf(a, b, a))

        assertEquals(setOf(a), media.keys)
        assertEquals(ModerationMedia("https://signed.test/a.mp4?sig=1", "https://signed.test/a.jpg?sig=1"), media[a])
        val request = seen.single()
        assertEquals("POST", request.method)
        assertEquals("/functions/v1/moderation-media", request.path)
        assertEquals("application/json", request.raw.headers["Content-Type"])
        val body = request.json()
        assertEquals(setOf("videoIds"), body.keys)
        assertEquals(
            listOf("aaaaaaaa-1111-4000-8000-000000000001", "bbbbbbbb-2222-4000-8000-000000000002"),
            body["videoIds"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test fun signedMediaIsAskedForFiftyIdsAtMost() {
        val ids = (0 until 80).map { numbered(it) }
        val body = ModerationService.mediaBody(ids + ids)!!
        val sent = body["videoIds"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(50, sent.size)
        assertEquals(50, sent.toSet().size)
        assertEquals(ids.take(50).map { it.toString() }, sent)
        assertEquals(50, ModerationService.MEDIA_LIMIT)
    }

    @Test fun noIdsMeansNoCall() = runTest {
        val (rest, seen) = fakeRest { 200 to """{"media":{}}""" }
        assertTrue(ModerationService(rest).media(emptyList()).isEmpty())
        assertTrue(seen.isEmpty())
        assertNull(ModerationService.mediaBody(emptyList()))
    }

    @Test fun aRefusalFromTheMediaFunctionThrows() = runTest {
        val (rest, _) = fakeRest { 403 to """{"error":"Moderators only."}""" }
        try {
            ModerationService(rest).media(listOf(MOD_VIDEO))
            fail("a non-admin gets no signed URLs")
        } catch (e: PostgrestException) {
            assertEquals(403, e.status)
            assertEquals("Moderators only.", e.message)
        }
    }

    @Test fun anAnswerWithoutMediaIsEmpty() = runTest {
        val (rest, _) = fakeRest { 200 to "{}" }
        assertTrue(ModerationService(rest).media(listOf(MOD_VIDEO)).isEmpty())
    }

    // ---- ModerationAccess ----

    @Test fun theRowShowsOnlyToASignedInModerator() = runTest {
        var checks = 0
        var answer = true
        val access = ModerationAccess { checks++; answer }
        assertFalse(access.isModerator.value)

        access.refresh(null)
        assertFalse(access.isModerator.value)
        assertEquals("signed out: nothing to ask", 0, checks)

        access.refresh(MOD_AUTHOR)
        assertTrue(access.isModerator.value)
        assertEquals(1, checks)

        // Asked again each time the profile screen checks; rights can be taken away.
        answer = false
        access.refresh(MOD_AUTHOR)
        assertFalse(access.isModerator.value)
        assertEquals(2, checks)
    }

    @Test fun signingOutHidesTheRowAtOnce() = runTest {
        val access = ModerationAccess { true }
        access.refresh(MOD_AUTHOR)
        assertTrue(access.isModerator.value)
        access.refresh(null)
        assertFalse(access.isModerator.value)
    }

    @Test fun anAnswerForAnAccountThatLeftIsDropped() = runTest {
        val first = CompletableDeferred<Boolean>()
        var calls = 0
        val access = ModerationAccess { if (calls++ == 0) first.await() else false }
        val other = UUID.fromString("DDDDDDDD-0000-4000-8000-000000000004")

        val pending = launch { access.refresh(MOD_AUTHOR) }
        runCurrent()
        // The account changes while the first answer is still on its way.
        access.refresh(other)
        assertFalse(access.isModerator.value)

        first.complete(true)
        pending.join()
        assertFalse("the moderator answer belonged to the previous account", access.isModerator.value)
    }

    @Test fun changingAccountsHidesTheRowWhileTheNewAnswerLoads() = runTest {
        val second = CompletableDeferred<Boolean>()
        var calls = 0
        val access = ModerationAccess { if (calls++ == 0) true else second.await() }
        val other = UUID.fromString("DDDDDDDD-0000-4000-8000-000000000004")
        access.refresh(MOD_AUTHOR)
        assertTrue(access.isModerator.value)

        val pending = launch { access.refresh(other) }
        runCurrent()
        assertFalse("the previous account's right doesn't carry over", access.isModerator.value)
        second.complete(true)
        pending.join()
        assertTrue(access.isModerator.value)
    }
}
