package com.handstrudel.capture

import com.handstrudel.capture.drafts.RecordingDraft
import com.handstrudel.capture.drafts.RecordingDrafts
import com.handstrudel.capture.upload.DraftPostSubmission
import com.handstrudel.capture.upload.PostSharingOptions
import com.handstrudel.capture.upload.PreparedClip
import com.handstrudel.capture.upload.UploadJson
import com.handstrudel.capture.upload.UploadPlatform
import com.handstrudel.capture.upload.VideoPostFields
import com.handstrudel.capture.upload.VideoUploader
import com.handstrudel.models.MusicKey
import com.handstrudel.models.NoteTrack
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.SoundSetup
import com.handstrudel.models.SoundSetupMode
import com.handstrudel.social.FunctionResponse
import com.handstrudel.social.SupabaseFunctionsInvoker
import com.handstrudel.social.model.Video
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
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
 * 1.0.2 #104, capture half: the notes played during a take stay with its draft, line up with
 * the posted clip, and are posted as `note_track` only together with the playable preset
 * (iOS `NoteTrackTests`, draft and sharing cases). Owner: stage.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NoteTrackPostPlumbingTest {
    @get:Rule val tmp = TemporaryFolder()

    private val account = UUID.randomUUID()
    private val uploadId = UUID.randomUUID()
    private fun note(t: Double, d: Double, m: Int, c: Boolean? = null) = NoteTrack.Note(t, d, m, c)
    private val played = listOf(note(2.0, 1.0, 60), note(2.5, 0.25, 48, true))

    private val setup = SoundSetup(
        instrument = "grand_piano", waveform = "sawtooth", key = MusicKey.C, scale = ScaleSelection.PENTATONIC,
        progression = "free", mode = SoundSetupMode.SCALE_CHORD_MELODY, bpm = 120.0, useSoundFont = true,
        autoStrum = false, padVolume = 0.6, gridOctave = 3, gridRange = 2,
    )

    /** A finished take: metadata first, then the video, then `complete` with what the capture heard. */
    private fun take(folder: File, notes: List<NoteTrack.Note>?, halfSpeed: Boolean = false): Pair<RecordingDrafts, RecordingDraft> {
        val store = RecordingDrafts(folder)
        val begun = store.begin("Piano", "scale", setup, halfSpeed = halfSpeed)
        store.videoFile(begun.id).writeBytes(byteArrayOf(1))
        val draft = begun.copy(capturedNotes = notes)
        store.complete(draft)
        return store to draft
    }

    private fun draftJson(folder: File, id: UUID) = File(File(folder, id.toString().uppercase()), "draft.json").readText()

    // ---- The draft ----

    @Test fun aTakeKeepsItsCapturedNotesOnDisk() {
        val folder = tmp.newFolder()
        val (store, draft) = take(folder, played)
        assertEquals(played, store.draft(draft.id)?.capturedNotes)

        val json = draftJson(folder, draft.id)
        assertTrue(json, json.contains(""""capturedNotes":[{"t":2,"d":1,"m":60},{"t":2.5,"d":0.25,"m":48,"c":true}]"""))

        // Found again after a relaunch.
        val reloaded = RecordingDrafts(folder).apply { reload() }
        assertEquals(played, reloaded.draft(draft.id)?.capturedNotes)
        assertEquals(setup, reloaded.draft(draft.id)?.soundSetup)
    }

    @Test fun aTakeWithoutNotesHasNoNotesKey() {
        val folder = tmp.newFolder()
        val (store, draft) = take(folder, null)
        assertNull(store.draft(draft.id)?.capturedNotes)
        assertNull(store.draft(draft.id)?.postedNoteTrack)
        assertFalse(draftJson(folder, draft.id).contains("capturedNotes"))
        // A 1.0.1 draft.json (no such key) still loads.
        assertNull(RecordingDrafts(folder).apply { reload() }.draft(draft.id)?.capturedNotes)
    }

    @Test fun draftExposesThePostedTrack() {
        var draft = RecordingDraft(id = UUID.randomUUID(), createdAt = 0, instrument = "Violin", mode = "scale")
        assertNull(draft.postedNoteTrack)
        draft = draft.copy(recordedAtHalfSpeed = true, trimStart = 1.0, capturedNotes = listOf(note(2.0, 1.0, 60)))
        val decoded = UploadJson.decodeFromString(
            RecordingDraft.serializer(), UploadJson.encodeToString(RecordingDraft.serializer(), draft),
        )
        assertEquals(draft.capturedNotes, decoded.capturedNotes)
        assertEquals(listOf(note(0.5, 0.5, 60)), decoded.postedNoteTrack?.notes)
        // Notes that are all trimmed away leave nothing to post.
        assertNull(draft.copy(trimStart = 10.0).postedNoteTrack)
        assertNull(draft.copy(capturedNotes = emptyList()).postedNoteTrack)
    }

    @Test fun savingATrimKeepsTheNotesAndMovesThePostedTrack() {
        val folder = tmp.newFolder()
        val (store, draft) = take(folder, played)
        assertEquals(listOf(note(2.0, 1.0, 60), note(2.5, 0.25, 48, true)), draft.postedNoteTrack?.notes)

        // The editor hands back a draft it loaded earlier; the stored notes must survive.
        val trimmed = store.saveTrim(draft.copy(trimStart = 2.25, trimEnd = 2.75, capturedNotes = null))
        assertEquals(played, trimmed.capturedNotes)
        assertEquals(listOf(note(0.0, 0.5, 60), note(0.25, 0.25, 48, true)), trimmed.postedNoteTrack?.notes)
        assertEquals(played, RecordingDrafts(folder).apply { reload() }.draft(draft.id)?.capturedNotes)

        val renamed = store.rename(draft.id, "Evening take")
        assertEquals(played, renamed.capturedNotes)
    }

    // ---- Sharing ----

    @Test fun notesAreSharedOnlyWithThePlayablePreset() {
        val track = NoteTrack(listOf(note(0.0, 1.0, 60)))
        val on = PostSharingOptions()
        assertEquals(track, on.sharedNotes(track, setup))
        assertNull(on.sharedNotes(track, null))
        assertNull(on.sharedNotes(null, setup))
        assertNull(on.sharedNotes(NoteTrack(emptyList()), setup))
        assertNull(on.sharedNotes(track, setup.copy(instrument = "no_such_instrument")))
        assertNull(on.copy(sharePlayablePreset = false).sharedNotes(track, setup))
        // Play-along is a separate choice.
        assertEquals(track, on.copy(allowPlayAlong = false).sharedNotes(track, setup))
    }

    @Test fun composerCaptionSaysWhatTravelsWithThePost() {
        val track = NoteTrack(listOf(note(0.0, 1.0, 60)))
        val on = PostSharingOptions()
        assertEquals(setup.presetDetails + " · Learn to play", on.presetCaption(setup, track))
        assertEquals(setup.presetDetails, on.presetCaption(setup, null))
        val off = on.copy(sharePlayablePreset = false)
        assertEquals("Your instrument settings and notes won't be shared.", off.presetCaption(setup, track))
        assertEquals("Your instrument settings and notes won't be shared.", off.presetCaption(setup, null))
    }

    // ---- The post ----

    @Test fun postFieldsCarryTheTrackUnderItsDatabaseName() {
        val fields = VideoPostFields(
            caption = "", durationS = 7.0, width = 720, height = 1560, soundSetup = setup,
            noteTrack = NoteTrack(listOf(note(0.0, 1.0, 60))),
        )
        val json = UploadJson.encodeToJsonElement(VideoPostFields.serializer(), fields).jsonObject
        val track = json["note_track"]!!.jsonObject
        assertEquals(1, track["v"]!!.jsonPrimitive.int)
        assertEquals(60, track["notes"]!!.jsonArray.single().jsonObject["m"]!!.jsonPrimitive.int)
        assertEquals(fields, UploadJson.decodeFromJsonElement(VideoPostFields.serializer(), json))
        // No track, no key (a 1.0.1 pending submission decodes the same way).
        val plain = UploadJson.encodeToJsonElement(VideoPostFields.serializer(), fields.copy(noteTrack = null)).jsonObject
        assertFalse(plain.containsKey("note_track"))
        assertNull(UploadJson.decodeFromJsonElement(VideoPostFields.serializer(), plain).noteTrack)
    }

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

    private fun TestScope.uploader(fake: Fake) = VideoUploader(fake, clock = { testScheduler.currentTime })

    private suspend fun VideoUploader.postDraft(
        store: RecordingDrafts, draft: RecordingDraft, sharing: PostSharingOptions,
    ) = post(
        File("clip.mp4"), draft.id, account, store, "caption", "Piano", "scale", sharing.sharedPreset(draft.soundSetup),
        commentsEnabled = true, backingEnabled = false, backingCredit = null,
        noteTrack = sharing.sharedNotes(store.draft(draft.id)?.postedNoteTrack, draft.soundSetup),
    )

    @Test fun submitCarriesNoteTrackOnlyWithTheSharedPreset() = runTest {
        val shared = Fake()
        val (sharedStore, sharedDraft) = take(tmp.newFolder(), played)
        assertTrue(uploader(shared).postDraft(sharedStore, sharedDraft, PostSharingOptions()))
        val fields = shared.submitted.single()
        assertTrue(fields.containsKey("sound_setup"))
        assertEquals(
            """{"v":1,"notes":[{"t":2,"d":1,"m":60},{"t":2.5,"d":0.25,"m":48,"c":true}]}""",
            fields["note_track"].toString(),
        )

        // "Share playable preset" off: neither the preset nor the notes leave the device.
        val withheld = Fake()
        val (withheldStore, withheldDraft) = take(tmp.newFolder(), played)
        assertTrue(uploader(withheld).postDraft(withheldStore, withheldDraft, PostSharingOptions(sharePlayablePreset = false)))
        assertFalse(withheld.submitted.single().containsKey("note_track"))
        assertFalse(withheld.submitted.single().containsKey("sound_setup"))

        // A take with no captured notes posts as before.
        val silent = Fake()
        val (silentStore, silentDraft) = take(tmp.newFolder(), null)
        assertTrue(uploader(silent).postDraft(silentStore, silentDraft, PostSharingOptions()))
        assertFalse(silent.submitted.single().containsKey("note_track"))
        assertTrue(silent.submitted.single().containsKey("sound_setup"))
    }

    @Test fun halfSpeedTakesPostNotesOnTheClipsTimeline() = runTest {
        val fake = Fake()
        val (store, draft) = take(tmp.newFolder(), played, halfSpeed = true)
        assertTrue(uploader(fake).postDraft(store, draft, PostSharingOptions()))
        assertEquals(
            """{"v":1,"notes":[{"t":1,"d":0.5,"m":60},{"t":1.25,"d":0.125,"m":48,"c":true}]}""",
            fake.submitted.single()["note_track"].toString(),
        )
    }

    @Test fun thePendingSubmissionRemembersTheNotes() = runTest {
        // Persisted before the submit, so a resumed post sends the same notes.
        val folder = tmp.newFolder()
        val (store, draft) = take(folder, played)
        val track = store.draft(draft.id)!!.postedNoteTrack!!
        val fields = VideoPostFields(caption = "c", durationS = 7.0, width = 720, height = 1280, soundSetup = setup, noteTrack = track)
        assertTrue(store.replacePostSubmission(null, DraftPostSubmission.Pending(uploadId, fields), draft.id, account))
        val reloaded = RecordingDrafts(folder).apply { reload() }
        val pending = reloaded.postSubmission(draft.id, account) as DraftPostSubmission.Pending
        assertEquals(track, pending.fields.noteTrack)
        assertEquals(played, reloaded.draft(draft.id)?.capturedNotes)
    }
}
