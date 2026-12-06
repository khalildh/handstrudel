package com.handstrudel.engine

import com.handstrudel.engine.notes.LearnFromPost
import com.handstrudel.engine.notes.LearnFromPostException
import com.handstrudel.models.LearnSong
import com.handstrudel.models.LearnSongCategory
import com.handstrudel.models.MusicKey
import com.handstrudel.models.NoteTrack
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.SoundSetup
import com.handstrudel.models.SoundSetupMode
import com.handstrudel.models.scaleNotes
import com.handstrudel.social.data.HttpTransport
import com.handstrudel.social.data.PostgrestException
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.data.RestRequest
import com.handstrudel.social.data.RestResponse
import com.handstrudel.social.data.SupabaseRest
import com.handstrudel.social.model.LearnToPlayRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.UUID

/**
 * "Learn to play" once the post's sound is open (iOS 1.0.2 #104, `ContentView.beginLearnToPlay`
 * and `FeedService.noteTrack(for:)`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LearnFromPostTest {

    /** The engine members a lesson start touches; any other call fails the test. */
    private class LessonEngine(running: Boolean = true, baseOctave: Int = 4, octaveRange: Int = 1) {
        val isRunning = MutableStateFlow(running)
        val gridBaseOctave = MutableStateFlow(baseOctave)
        val gridOctaveRange = MutableStateFlow(octaveRange)
        val calls = mutableListOf<String>()
        val loaded = mutableListOf<LearnSong>()

        val engine: StudioEngine = Proxy.newProxyInstance(
            StudioEngine::class.java.classLoader, arrayOf(StudioEngine::class.java),
        ) { _, method, args ->
            when (method.name) {
                "isRunning" -> isRunning
                "getGridBaseOctave" -> gridBaseOctave
                "getGridOctaveRange" -> gridOctaveRange
                "switchMode" -> { calls += "switchMode:${(args[0] as StudioMode).raw}"; null }
                "loadLearnSong" -> { calls += "loadLearnSong"; loaded += args[0] as LearnSong; null }
                else -> error("unexpected engine call ${method.name}")
            }
        } as StudioEngine
    }

    private val videoId = UUID.fromString("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b")
    private val setup = SoundSetup(
        instrument = "grand_piano", waveform = "sawtooth", key = MusicKey.D, scale = ScaleSelection.PENTATONIC,
        progression = "free", mode = SoundSetupMode.SCALE_CHORD_MELODY, bpm = 90.0, useSoundFont = true,
        autoStrum = false, padVolume = 0.6, gridOctave = 3, gridRange = 2,
    )
    private val request = LearnToPlayRequest(videoId, setup, "@maker's part")
    private fun note(t: Double, d: Double, m: Int, c: Boolean? = null) = NoteTrack.Note(t, d, m, c)

    // ---- The lesson ----

    @Test fun teachesThePostsNotesOnTheSessionsLanes() = runTest {
        val engine = LessonEngine(baseOctave = 4, octaveRange = 1)
        // D pentatonic from D4: D E F# A B.
        val lanes = scaleNotes(MusicKey.D, ScaleSelection.PENTATONIC, 4, 1)
        assertEquals(listOf(62, 64, 66, 69, 71), lanes)
        val track = NoteTrack(listOf(note(0.0, 1.0, 62), note(2.0, 1.0, 69), note(4.0, 2.0, 71 + 12)))
        val asked = mutableListOf<UUID>()

        assertTrue(LearnFromPost(engine.engine) { asked += it; track }.start(request))

        assertEquals(listOf(videoId), asked)
        // Learn mode first, then the song (iOS `switchMode(learn: true)`, `loadLearnSong(song)`).
        assertEquals(listOf("switchMode:learn", "loadLearnSong"), engine.calls)
        val song = engine.loaded.single()
        assertEquals("@maker's part", song.name)
        assertEquals(90.0, song.bpm, 0.0)
        assertEquals(MusicKey.D, song.suggestedKey)
        assertEquals(ScaleSelection.PENTATONIC, song.suggestedScale)
        assertEquals(LearnSongCategory.IMPORTED, song.category)
        assertEquals(listOf(0, 3, 4), song.degreeNotes.map { it.degree })
        assertEquals(listOf(0.0, 3.0, 6.0), song.degreeNotes.map { it.startBeat })
        assertEquals(listOf(62, 69, 71), song.resolve(lanes).map { it.midi })
    }

    @Test fun lanesFollowTheSessionsOctaves() = runTest {
        // Two octaves from D3: the same pitch lands on a different lane.
        val engine = LessonEngine(baseOctave = 3, octaveRange = 2)
        val track = NoteTrack(listOf(note(0.0, 1.0, 62)))
        assertTrue(LearnFromPost(engine.engine) { track }.start(request))
        assertEquals(listOf(5), engine.loaded.single().degreeNotes.map { it.degree })
    }

    @Test fun aPostWithoutAValidTrackHasNoNotesToLearn() = runTest {
        for (track in listOf(null, NoteTrack(emptyList()), NoteTrack(2, listOf(note(0.0, 1.0, 60))))) {
            val engine = LessonEngine()
            try {
                LearnFromPost(engine.engine) { track }.start(request)
                fail("started a lesson from $track")
            } catch (e: LearnFromPostException) {
                assertEquals("This performance doesn't have notes to learn.", e.message)
            }
            assertTrue(engine.calls.isEmpty())
        }
    }

    @Test fun aTrackThatFitsNoLaneCannotBecomeALesson() = runTest {
        val engine = LessonEngine(octaveRange = 0) // no lanes at all
        try {
            LearnFromPost(engine.engine) { NoteTrack(listOf(note(0.0, 1.0, 60))) }.start(request)
            fail("started a lesson without lanes")
        } catch (e: LearnFromPostException) {
            assertEquals("Couldn't turn this performance into a lesson.", e.message)
        }
        // The session keeps its mode when the lesson fails.
        assertTrue(engine.calls.isEmpty())
    }

    @Test fun nothingHappensWhenTheSessionEndedWhileTheNotesLoaded() = runTest {
        val engine = LessonEngine()
        val started = LearnFromPost(engine.engine) {
            engine.isRunning.value = false
            NoteTrack(listOf(note(0.0, 1.0, 60)))
        }.start(request)
        assertFalse(started)
        assertTrue(engine.calls.isEmpty())
    }

    @Test fun aCancelledLoadTeachesNothing() = runTest(UnconfinedTestDispatcher()) {
        val engine = LessonEngine()
        val gate = CompletableDeferred<Unit>()
        var finished = false
        val job = launch {
            LearnFromPost(engine.engine) { gate.await(); NoteTrack(listOf(note(0.0, 1.0, 60))) }.start(request)
            finished = true
        }
        job.cancel()
        gate.complete(Unit)
        job.join()
        assertFalse(finished)
        assertTrue(engine.calls.isEmpty())
    }

    @Test fun errorTextsForTheAlert() {
        assertEquals(LearnFromPost.NO_NOTES, LearnFromPost.message(LearnFromPostException(LearnFromPost.NO_NOTES)))
        assertEquals(LearnFromPost.NOT_A_LESSON, LearnFromPost.message(LearnFromPostException(LearnFromPost.NOT_A_LESSON)))
        // A server answer carries its own text; anything else gets the generic one.
        assertEquals("JWT expired", LearnFromPost.message(PostgrestException("PGRST301", "JWT expired", 401)))
        assertEquals(LearnFromPost.LOAD_FAILED, LearnFromPost.message(IOException("Unable to resolve host")))
        assertNull(LearnFromPost.message(CancellationException("gone")))
        assertEquals("This performance doesn't have notes to learn.", LearnFromPost.NO_NOTES)
        assertEquals("Couldn't turn this performance into a lesson.", LearnFromPost.NOT_A_LESSON)
    }

    // ---- The fetch ----

    private class Transport(private val status: Int = 200, private val body: String) : HttpTransport {
        val requests = mutableListOf<RestRequest>()
        override suspend fun send(request: RestRequest): RestResponse {
            requests += request
            return RestResponse(status, body)
        }
    }

    private fun rest(transport: Transport) = SupabaseRest("https://example.supabase.co", "anon-key", transport) { null }

    @Test fun fetchReadsOnlyTheNoteTrackColumnOfThatPost() = runTest {
        val transport = Transport(body = """[{"note_track":{"v":1,"notes":[{"t":0,"d":0.5,"m":60},{"t":0.5,"d":1,"m":48,"c":true}]}}]""")
        val track = LearnFromPost.fetchNoteTrack(rest(transport), videoId)
        assertEquals(NoteTrack(listOf(note(0.0, 0.5, 60), note(0.5, 1.0, 48, true))), track)
        val sent = transport.requests.single()
        assertEquals("GET", sent.method)
        assertEquals(
            "https://example.supabase.co/rest/v1/videos?select=note_track&id=eq.3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b&limit=1",
            sent.url,
        )
    }

    @Test fun aMissingNullOrInvalidTrackIsNoNotes() = runTest {
        // iOS `rows.first?.note_track.flatMap { $0.isValid ? $0 : nil }`.
        for (body in listOf(
            "[]", // hidden, deleted or not visible to this viewer
            """[{"note_track":null}]""",
            """[{}]""",
            """[{"note_track":{"v":2,"notes":[{"t":0,"d":1,"m":60}]}}]""", // a newer format
            """[{"note_track":{"v":1,"notes":[]}}]""",
            """[{"note_track":{"v":1,"notes":[{"t":0,"d":1,"m":300}]}}]""",
            """[{"note_track":{"v":1,"notes":[{"t":61,"d":1,"m":60}]}}]""",
            """[{"note_track":{"v":1,"notes":[{"t":0,"d":0,"m":60}]}}]""",
        )) {
            assertNull(body, LearnFromPost.fetchNoteTrack(rest(Transport(body = body)), videoId))
        }
    }

    /**
     * A column that is not a note track does not decode on iOS either (`Row`'s `Decodable`
     * throws and the alert shows the error), so it is a failed load, not a post without notes.
     */
    @Test fun aColumnThatIsNotANoteTrackIsAFailedLoadNotAPostWithoutNotes() = runTest {
        for (body in listOf(
            """[{"note_track":"oops"}]""",
            """[{"note_track":[1,2,3]}]""",
            """[{"note_track":7}]""",
            """[{"note_track":{"notes":[{"t":0,"d":1,"m":60}]}}]""", // no version
            """[{"note_track":{"v":1}}]""", // no notes
            """[{"note_track":{"v":1,"notes":{"t":0,"d":1,"m":60}}}]""", // notes is not a list
            """[{"note_track":{"v":1,"notes":[{"t":0,"d":1}]}}]""", // a note without a pitch
            """[{"note_track":{"v":1,"notes":[{"t":0,"d":1,"m":60.5}]}}]""", // a pitch that is not a whole number
            """[{"note_track":{"v":1,"notes":[{"t":0,"d":1,"m":60,"c":"yes"}]}}]""",
            """[{"note_track":{"v":1,"notes":["C4"]}}]""",
        )) {
            val error = try {
                val track = LearnFromPost.fetchNoteTrack(rest(Transport(body = body)), videoId)
                fail("$body decoded to $track")
                return@runTest
            } catch (e: Exception) {
                e
            }
            assertFalse(body, error is LearnFromPostException)
            assertEquals(body, LearnFromPost.LOAD_FAILED, LearnFromPost.message(error))
        }
    }

    @Test fun aLessonFromAColumnThatIsNotANoteTrackFailsWithoutTouchingTheSession() = runTest {
        val engine = LessonEngine()
        val column = RestJson.parseToJsonElement(""""oops"""")
        try {
            LearnFromPost(engine.engine) { LearnFromPost.decodeTrack(column) }.start(request)
            fail("started a lesson from a malformed column")
        } catch (e: Exception) {
            assertEquals(LearnFromPost.LOAD_FAILED, LearnFromPost.message(e))
        }
        assertTrue(engine.calls.isEmpty())
    }

    @Test fun aServerErrorIsThrownWithItsMessage() = runTest {
        val transport = Transport(status = 401, body = """{"code":"PGRST301","message":"JWT expired"}""")
        try {
            LearnFromPost.fetchNoteTrack(rest(transport), videoId)
            fail("no error")
        } catch (e: PostgrestException) {
            assertEquals("JWT expired", LearnFromPost.message(e))
        }
    }

    @Test fun decodeTrackAcceptsTheServersColumn() {
        val column = RestJson.parseToJsonElement("""{"v":1,"notes":[{"t":1.5,"d":0.25,"m":72}]}""")
        assertEquals(NoteTrack(listOf(note(1.5, 0.25, 72))), LearnFromPost.decodeTrack(column))
        assertNull(LearnFromPost.decodeTrack(null))
        assertNull(LearnFromPost.decodeTrack(RestJson.parseToJsonElement("null")))
    }
}
