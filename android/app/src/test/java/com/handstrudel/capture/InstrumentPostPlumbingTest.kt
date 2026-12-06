package com.handstrudel.capture

import com.handstrudel.capture.drafts.RecordingDraft
import com.handstrudel.capture.drafts.RecordingDrafts
import com.handstrudel.capture.upload.InstrumentSharingOptions
import com.handstrudel.capture.upload.PreparedClip
import com.handstrudel.capture.upload.UploadJson
import com.handstrudel.capture.upload.UploadPlatform
import com.handstrudel.capture.upload.VideoPostFields
import com.handstrudel.capture.upload.VideoUploader
import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentLibrary
import com.handstrudel.instruments.PostedInstrument
import com.handstrudel.social.FunctionResponse
import com.handstrudel.social.SupabaseFunctionsInvoker
import com.handstrudel.social.model.Video
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/**
 * 1.0.3 seam E (docs/android-1.0.3-parity.md 3.6; iOS `RecordingDraft.playedInstrument`,
 * `PostSharingOptions.sharedInstrument`, `VideoPostFields.attach`): a take keeps the instrument
 * it was played on in its draft, and the composer's choice reaches `publish-upload` as the four
 * `instrument_*` fields.
 *
 * Created by the 1.0.3 seams commit; owner: sharing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InstrumentPostPlumbingTest {
    @get:Rule val tmp = TemporaryFolder()

    private val account = UUID.randomUUID()
    private val uploadId = UUID.randomUUID()
    private val source = UUID.fromString("3F2B8C1E-4A5D-4E6F-9A0B-1C2D3E4F5A6B")

    /** A wheel from a post, carrying a field this version does not read. */
    private val document = InstrumentDocument.fromSpec(
        InstrumentLibrary.scaleWheel.copy(id = "community.deep-wheel", name = "Deep Wheel"),
    ).edited { it["x_future"] = JsonPrimitive("kept") }
    private val aiDocument = document.edited { it["ai_generated"] = JsonPrimitive(true) }
    private val played = PostedInstrument(document, source)

    /** Answers `publish-upload` with "published" and keeps the `fields` of each submit. */
    private inner class Fake : UploadPlatform {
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
                return FunctionResponse(200, """{"status":"published"}""")
            }
        }
    }

    private fun drafts(folder: File = tmp.newFolder(), playedInstrument: PostedInstrument? = null): Pair<RecordingDrafts, RecordingDraft> {
        val store = RecordingDrafts(folder)
        val draft = store.begin("Piano", "scale", playedInstrument = playedInstrument)
        store.videoFile(draft.id).writeBytes(byteArrayOf(1))
        store.complete(draft)
        return store to draft
    }

    private fun metadata(folder: File, draft: RecordingDraft) = File(File(folder, draft.id.toString().uppercase()), "draft.json")

    /** Posts a fresh draft the way the composer does and returns the submitted `fields`. */
    private suspend fun TestScope.submit(options: InstrumentSharingOptions, playedInstrument: PostedInstrument?): JsonObject {
        val fake = Fake()
        val (store, draft) = drafts(playedInstrument = playedInstrument)
        val uploader = VideoUploader(fake, clock = { testScheduler.currentTime })
        assertTrue(
            uploader.post(
                File("clip.mp4"), draft.id, account, store, "caption", "Piano", "scale", null,
                commentsEnabled = true, backingEnabled = false, backingCredit = null,
                playedInstrument = options.sharedInstrument(draft.playedInstrument), allowRemixes = options.allowRemixes,
            ),
        )
        return fake.submitted.single()
    }

    private val instrumentKeys = listOf("instrument_spec", "instrument_source_id", "instrument_remixes_allowed", "instrument_ai_generated")

    // ---- The draft ------------------------------------------------------------------------

    @Test fun aDraftKeepsTheInstrumentItWasPlayedOn() {
        val folder = tmp.newFolder()
        val (_, draft) = drafts(folder, played)
        assertEquals(played, draft.playedInstrument)

        val json = metadata(folder, draft).readText()
        assertTrue(json, json.contains(""""playedInstrument":{"document":{"""))
        assertTrue(json, json.contains(""""sourceVideoId":"3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b""""))

        val reloaded = RecordingDrafts(folder).apply { reload() }.draft(draft.id)!!.playedInstrument
        assertEquals(played, reloaded)
        assertEquals(JsonPrimitive("kept"), reloaded!!.document.json["x_future"])
    }

    @Test fun anOrdinaryDraftHasNoInstrumentKey() {
        val folder = tmp.newFolder()
        val (_, draft) = drafts(folder)
        assertNull(draft.playedInstrument)
        assertFalse(metadata(folder, draft).readText().contains("playedInstrument"))
        assertNull(RecordingDrafts(folder).apply { reload() }.draft(draft.id)!!.playedInstrument)
    }

    @Test fun aDraftWhoseInstrumentNoLongerLoadsStillOpensWithoutIt() {
        val folder = tmp.newFolder()
        val (store, draft) = drafts(folder, played)
        store.rename(draft.id, "Evening take")

        // The stored file is from a format this version refuses.
        val file = metadata(folder, draft)
        val stored = file.readText()
        val refused = stored.replace("\"format_version\":1", "\"format_version\":9")
        assertNotEquals(stored, refused)
        file.writeText(refused)

        val reloaded = RecordingDrafts(folder).apply { reload() }.draft(draft.id)
        assertNotNull(reloaded)
        assertNull(reloaded!!.playedInstrument)
        // The rest of the draft survives (iOS loses it: the whole draft fails to decode there).
        assertEquals("Evening take", reloaded.title)
        assertEquals("Piano", reloaded.instrument)
    }

    // ---- The post -------------------------------------------------------------------------

    @Test fun aSharedInstrumentTravelsAsItsFileWithItsSourcePost() = runTest {
        val fields = submit(InstrumentSharingOptions(), played)
        // The document as it was received, unknown fields included.
        assertEquals(document.json, fields["instrument_spec"])
        assertEquals("kept", fields["instrument_spec"]!!.jsonObject["x_future"]!!.jsonPrimitive.content)
        assertEquals("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b", fields["instrument_source_id"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(true), fields["instrument_remixes_allowed"])
        // The AI flag is only ever sent as true.
        assertFalse(fields.containsKey("instrument_ai_generated"))
    }

    @Test fun allowRemixesOffIsSentWithTheInstrument() = runTest {
        val fields = submit(InstrumentSharingOptions(allowRemixes = false), played)
        assertEquals(document.json, fields["instrument_spec"])
        assertEquals(JsonPrimitive(false), fields["instrument_remixes_allowed"])
    }

    @Test fun anInstrumentWithoutASourcePostAndTheAiFlag() = runTest {
        val fields = submit(InstrumentSharingOptions(), PostedInstrument(aiDocument, null))
        assertEquals(aiDocument.json, fields["instrument_spec"])
        assertFalse(fields.containsKey("instrument_source_id"))
        assertEquals(JsonPrimitive(true), fields["instrument_ai_generated"])
    }

    @Test fun nothingAboutAnInstrumentIsSentWhenItIsNotShared() = runTest {
        // The switch is off: remixes are not mentioned either.
        val unshared = submit(InstrumentSharingOptions(shareInstrument = false, allowRemixes = false), played)
        assertTrue(instrumentKeys.none(unshared::containsKey))
        // A take on a built-in wheel has no instrument to share.
        val plain = submit(InstrumentSharingOptions(), null)
        assertTrue(instrumentKeys.none(plain::containsKey))
    }

    @Test fun thePendingSubmissionKeepsTheInstrumentAcrossARelaunch() {
        val fields = VideoPostFields(caption = "c", durationS = 7.0, width = 720, height = 1280).attach(played, allowRemixes = false)
        val text = UploadJson.encodeToString(VideoPostFields.serializer(), fields)
        assertEquals(fields, UploadJson.decodeFromString(VideoPostFields.serializer(), text))

        val none = VideoPostFields(caption = "c", durationS = 7.0, width = 720, height = 1280).attach(null, allowRemixes = true)
        assertEquals(VideoPostFields(caption = "c", durationS = 7.0, width = 720, height = 1280), none)
        // `attach` replaces what an earlier call set.
        assertEquals(none, fields.attach(null, allowRemixes = true))
    }

    // ---- The composer's switches ----------------------------------------------------------

    @Test fun theComposerSharesTheInstrumentAndAllowsRemixesByDefault() {
        val options = InstrumentSharingOptions()
        assertTrue(options.shareInstrument)
        assertTrue(options.allowRemixes)
        assertEquals(played, options.sharedInstrument(played))
        assertNull(options.sharedInstrument(null))
        assertNull(options.copy(shareInstrument = false).sharedInstrument(played))

        assertEquals("Share instrument: Deep Wheel", InstrumentSharingOptions.shareLabel(played))
        assertEquals("Allow remixes", InstrumentSharingOptions.ALLOW_REMIXES_LABEL)
        assertEquals("Viewers can play, save and remix this instrument, with credit to you.", options.caption)
        assertEquals("Viewers can play this instrument but not save or remix it.", options.copy(allowRemixes = false).caption)
        assertEquals("Your instrument won't be shared.", options.copy(shareInstrument = false).caption)
        assertEquals("Your instrument won't be shared.", InstrumentSharingOptions(shareInstrument = false, allowRemixes = false).caption)
    }
}
