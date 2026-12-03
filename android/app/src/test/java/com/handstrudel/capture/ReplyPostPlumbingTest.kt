package com.handstrudel.capture

import com.handstrudel.capture.drafts.RecordingDraft
import com.handstrudel.capture.drafts.RecordingDrafts
import com.handstrudel.capture.upload.PreparedClip
import com.handstrudel.capture.upload.UploadPlatform
import com.handstrudel.capture.upload.VideoUploader
import com.handstrudel.social.FunctionResponse
import com.handstrudel.social.SupabaseFunctionsInvoker
import com.handstrudel.social.model.ReplyTarget
import com.handstrudel.social.model.Video
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/**
 * 1.0.2 seam S5: a take recorded as a reply keeps its target in the draft, posts with
 * `reply_to_id`, and reports "published, was a reply" (also after a relaunch). Owner: stage.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReplyPostPlumbingTest {
    @get:Rule val tmp = TemporaryFolder()

    private val account = UUID.randomUUID()
    private val uploadId = UUID.randomUUID()
    private val target = ReplyTarget(UUID.fromString("3F2B8C1E-4A5D-4E6F-9A0B-1C2D3E4F5A6B"), "maker")

    /** Answers `publish-upload` from [statuses] and keeps the `fields` of each submit. */
    private inner class Fake(val statuses: ArrayDeque<String>) : UploadPlatform {
        val submitted = mutableListOf<JsonObject>()

        override suspend fun fetchVideo(id: UUID): Video? = null
        override suspend fun hasAudio(clip: File) = true
        override suspend fun prepare(clip: File) =
            PreparedClip(tmp.newFile().apply { writeBytes(ByteArray(100)) }, ByteArray(10), 720, 1280, 7.0)
        override suspend fun put(url: String, contentType: String, file: File?, bytes: ByteArray?) = Unit
        override suspend fun functions(accountId: UUID): SupabaseFunctionsInvoker = object : SupabaseFunctionsInvoker {
            override val accountId = accountId
            override suspend fun invoke(function: String, body: JsonElement): FunctionResponse {
                val obj = body as JsonObject
                if (function == "sign-upload") {
                    return FunctionResponse(200, """{"id":"$uploadId","videoUploadUrl":"https://r2/v","thumbUploadUrl":"https://r2/t"}""")
                }
                if (obj["action"]!!.jsonPrimitive.content == "submit") submitted += obj["fields"]!!.jsonObject
                return FunctionResponse(200, """{"status":"${statuses.removeFirst()}"}""")
            }
        }
    }

    private fun drafts(folder: File = tmp.newFolder(), replyTo: ReplyTarget? = null): Pair<RecordingDrafts, RecordingDraft> {
        val store = RecordingDrafts(folder)
        val draft = store.begin("Piano", "scale", replyTo = replyTo)
        store.videoFile(draft.id).writeBytes(byteArrayOf(1))
        store.complete(draft)
        return store to draft
    }

    private fun TestScope.uploader(fake: Fake, posted: MutableList<Pair<UUID, Boolean>>, pollTimeoutMillis: Long = 120_000) =
        VideoUploader(fake, pollTimeoutMillis = pollTimeoutMillis, clock = { testScheduler.currentTime },
            onPosted = { id, wasReply -> posted += id to wasReply })

    private suspend fun VideoUploader.postDraft(store: RecordingDrafts, draft: RecordingDraft, replyTo: ReplyTarget?) =
        post(File("clip.mp4"), draft.id, account, store, "caption", "Piano", "scale", null,
            commentsEnabled = true, backingEnabled = false, backingCredit = null, replyTo = replyTo)

    @Test fun aDraftKeepsItsReplyTargetOnDisk() {
        val folder = tmp.newFolder()
        val (_, draft) = drafts(folder, replyTo = target)
        assertEquals(target, draft.replyTo)

        val json = File(File(folder, draft.id.toString().uppercase()), "draft.json").readText()
        assertTrue(json, json.contains(""""replyTo":{"videoId":"3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b","username":"maker"}"""))

        val reloaded = RecordingDrafts(folder).apply { reload() }
        assertEquals(target, reloaded.draft(draft.id)?.replyTo)
    }

    @Test fun anOrdinaryDraftHasNoReplyKey() {
        val folder = tmp.newFolder()
        val (_, draft) = drafts(folder)
        assertNull(draft.replyTo)
        val json = File(File(folder, draft.id.toString().uppercase()), "draft.json").readText()
        assertFalse(json, json.contains("replyTo"))
    }

    @Test fun submitCarriesReplyToIdOnlyForAReply() = runTest {
        val posted = mutableListOf<Pair<UUID, Boolean>>()

        val reply = Fake(ArrayDeque(listOf("published")))
        val (replyStore, replyDraft) = drafts(replyTo = target)
        assertTrue(uploader(reply, posted).postDraft(replyStore, replyDraft, replyDraft.replyTo))
        assertEquals("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b", reply.submitted.single()["reply_to_id"]!!.jsonPrimitive.content)

        // The composer's toggle is off: the same draft posts as an ordinary take.
        val plain = Fake(ArrayDeque(listOf("published")))
        val (plainStore, plainDraft) = drafts(replyTo = target)
        assertTrue(uploader(plain, posted).postDraft(plainStore, plainDraft, null))
        assertFalse(plain.submitted.single().containsKey("reply_to_id"))

        assertEquals(listOf(uploadId to true, uploadId to false), posted)
    }

    @Test fun aReplyStillCountsWhenTheCheckFinishesAfterARelaunch() = runTest {
        val posted = mutableListOf<Pair<UUID, Boolean>>()
        val folder = tmp.newFolder()
        val (store, draft) = drafts(folder, replyTo = target)

        // The server is still checking when the first process gives up waiting.
        val first = Fake(ArrayDeque(listOf("checking", "checking")))
        assertFalse(uploader(first, posted, pollTimeoutMillis = 2_000).postDraft(store, draft, target))
        assertTrue(posted.isEmpty())

        // A new process: only the persisted submission knows this was a reply.
        val relaunched = RecordingDrafts(folder).apply { reload() }
        val second = Fake(ArrayDeque(listOf("published")))
        assertTrue(uploader(second, posted).resume(draft.id, account, relaunched))
        assertEquals(listOf(uploadId to true), posted)
        assertTrue(second.submitted.isEmpty())
    }

    @Test fun postEventsReachCollectorsWithoutReplay() = runTest(UnconfinedTestDispatcher()) {
        val before = PostEvents.Published(UUID.randomUUID(), UUID.randomUUID(), wasReply = false)
        val after = PostEvents.Published(UUID.randomUUID(), UUID.randomUUID(), wasReply = true)
        PostEvents.emit(before)

        val seen = mutableListOf<PostEvents.Published>()
        val job = launch { PostEvents.published.toList(seen) }
        PostEvents.emit(after)
        job.cancel()

        assertEquals(listOf(after), seen)
    }
}
