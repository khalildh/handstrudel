package com.handstrudel.ui.nav

import com.handstrudel.app.AppServices
import com.handstrudel.engine.StudioEngine
import com.handstrudel.engine.StudioMode
import com.handstrudel.engine.notes.LearnFromPost
import com.handstrudel.models.LearnSong
import com.handstrudel.models.LearnSongCategory
import com.handstrudel.models.NoteTrack
import com.handstrudel.social.data.PostgrestException
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.model.LearnToPlayRequest
import com.handstrudel.social.model.Video
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.social.feed.start
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.UUID

/**
 * The navigator's "Learn to play" half ([LearnFlow], 1.0.2 #104). Owner: stage.
 *
 * "Learn to play" opens the post's sound like "Play this sound"; once that session is running
 * the post's notes are fetched and taught in Learn mode (iOS `ContentView.beginLearnToPlay`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LearnFlowTest {
    private val engine = FakeSessionEngine()
    private val post = Video(
        id = UUID.fromString("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b"), userId = UUID(1, 1), videoKey = "v", thumbKey = "t",
        caption = "", likeCount = 0, createdAt = "2026-01-01T00:00:00Z", soundSetup = FREE_SETUP, username = "maker",
        hasNoteTrack = true,
    )
    private val track = NoteTrack(listOf(NoteTrack.Note(0.0, 1.0, 60), NoteTrack.Note(1.0, 1.0, 64)))

    // The shared fake answers the session members only, so the lesson's engine calls are
    // answered here: the session's lanes, Learn mode and the loaded song.
    private val octaveRange = MutableStateFlow(FREE_SETUP.gridRange)
    private val modes = mutableListOf<StudioMode>()
    private val loaded = mutableListOf<LearnSong>()
    private val lessonEngine: StudioEngine = Proxy.newProxyInstance(
        StudioEngine::class.java.classLoader, arrayOf(StudioEngine::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getGridBaseOctave" -> MutableStateFlow(FREE_SETUP.gridOctave)
            "getGridOctaveRange" -> octaveRange
            "switchMode" -> { modes += args[0] as StudioMode; null }
            "loadLearnSong" -> { (args[0] as? LearnSong)?.let { loaded += it }; null }
            else -> method.invoke(engine.engine, *(args ?: emptyArray()))
        }
    } as StudioEngine

    private var fetches = 0

    /** A navigator on [lessonEngine] whose lesson fetch answers with [fetch]. */
    private fun TestScope.navigator(fetch: (suspend (UUID) -> NoteTrack?)? = { track }): DefaultAppNavigator {
        val base = navigatorServices(engine)
        val services = AppServices(base.prefs, base.analytics, lessonEngine, base.store, base.auth, base.capture, base.reviewPrompt)
        return testNavigator(services).also { navigator ->
            if (fetch != null) navigator.learn.fetchTrack = { id -> fetches++; fetch(id) }
        }
    }

    private fun request(video: Video = post) = LearnToPlayRequest.from(video)!!

    @Test fun learnToPlayOpensThePostsSound() = runTest {
        val navigator = navigator()
        navigator.start(PerformanceStart.Learn(request()))
        assertEquals(listOf(FREE_SETUP), engine.applied)
        assertTrue(engine.isRunning.value)
        assertEquals(Destination.Music, navigator.destination.value)
        assertNull(navigator.error.value)
    }

    @Test fun aLoadedTrackSwitchesToLearnAndLoadsTheSong() = runTest {
        val asked = mutableListOf<UUID>()
        val navigator = navigator { asked += it; track }
        navigator.learnToPlay(request())

        assertEquals(listOf(post.id), asked)
        assertEquals(StudioMode.LEARN, modes.last())
        val song = loaded.single()
        assertEquals("@maker's part", song.name)
        assertEquals(LearnSongCategory.IMPORTED, song.category)
        assertEquals(FREE_SETUP.key, song.suggestedKey)
        assertEquals(FREE_SETUP.scale, song.suggestedScale)
        assertEquals(FREE_SETUP.bpm, song.bpm, 0.0)
        assertEquals(2, song.degreeNotes.size)
        assertNull(navigator.error.value)
    }

    @Test fun aPostWithoutAUsernameIsTaughtAsThisPerformance() = runTest {
        val navigator = navigator()
        navigator.learnToPlay(request(post.copy(username = null)))
        assertEquals("This performance", loaded.single().name)
    }

    @Test fun aPostWithoutNotesShowsTheNoNotesAlert() = runTest {
        val navigator = navigator { null }
        navigator.learnToPlay(request())
        assertEquals(DefaultAppNavigator.ALERT_TITLE, navigator.error.value?.title)
        assertEquals("HandStrudel", navigator.error.value?.title)
        assertEquals("This performance doesn't have notes to learn.", navigator.error.value?.message)
        // The sound stays open the way it was opened; nothing is taught.
        assertTrue(engine.isRunning.value)
        assertFalse(StudioMode.LEARN in modes)
        assertTrue(loaded.isEmpty())
    }

    @Test fun aTrackThatCannotBecomeALessonShowsTheLessonAlert() = runTest {
        octaveRange.value = 0 // a session without lanes: nothing can be placed
        val navigator = navigator()
        navigator.learnToPlay(request())
        assertEquals(DefaultAppNavigator.ALERT_TITLE, navigator.error.value?.title)
        assertEquals("Couldn't turn this performance into a lesson.", navigator.error.value?.message)
        assertFalse(StudioMode.LEARN in modes)
        assertTrue(loaded.isEmpty())
    }

    @Test fun aFailedFetchShowsItsMessage() = runTest {
        val offline = navigator { throw IOException("Unable to resolve host") }
        offline.learnToPlay(request())
        assertEquals(LearnFromPost.LOAD_FAILED, offline.error.value?.message)
        assertTrue(loaded.isEmpty())
    }

    @Test fun aServerErrorShowsTheServersText() = runTest {
        val navigator = navigator { throw PostgrestException("PGRST301", "JWT expired", 401) }
        navigator.learnToPlay(request())
        assertEquals("JWT expired", navigator.error.value?.message)
    }

    @Test fun aNoteTrackColumnThatIsNotATrackShowsTheLoadFailedAlert() = runTest {
        // iOS: the row does not decode, so the alert shows the error and not the "no notes" text.
        val navigator = navigator { LearnFromPost.decodeTrack(RestJson.parseToJsonElement("""{"notes":"oops"}""")) }
        navigator.learnToPlay(request())
        assertEquals(DefaultAppNavigator.ALERT_TITLE, navigator.error.value?.title)
        assertEquals(LearnFromPost.LOAD_FAILED, navigator.error.value?.message)
        assertEquals(
            "Couldn't load this performance's notes. Check your connection and try again.",
            navigator.error.value?.message,
        )
        // The sound stays open; nothing is taught.
        assertTrue(engine.isRunning.value)
        assertFalse(StudioMode.LEARN in modes)
        assertTrue(loaded.isEmpty())
    }

    @Test fun withoutABackendThereAreNoNotes() = runTest {
        // The default fetch: no configured Supabase project in a unit test.
        val navigator = navigator(fetch = null)
        navigator.learnToPlay(request())
        assertEquals(LearnFromPost.NO_NOTES, navigator.error.value?.message)
        assertTrue(loaded.isEmpty())
    }

    @Test fun aSessionThatEndsCancelsTheLoad() = runTest {
        val gate = CompletableDeferred<Unit>()
        val navigator = navigator { gate.await(); track }
        navigator.learnToPlay(request())
        assertEquals(1, fetches)
        assertTrue(loaded.isEmpty())

        engine.stop() // the player closed the session while the notes were loading
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertTrue(loaded.isEmpty())
        assertFalse(StudioMode.LEARN in modes)
        assertNull(navigator.error.value)
    }

    @Test fun aFetchThatFailsAfterTheSessionEndedShowsNothing() = runTest {
        val gate = CompletableDeferred<Unit>()
        val navigator = navigator { gate.await(); null }
        navigator.learnToPlay(request())
        engine.stop()
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertNull(navigator.error.value)
    }

    @Test fun aLessonNeverStartsWhenTheSoundDidNotOpen() = runTest {
        // A sound the viewer has not unlocked: no session, so no notes are fetched.
        val navigator = navigator()
        navigator.learnToPlay(request(post.copy(soundSetup = PRO_SETUP)))
        assertFalse(engine.isRunning.value)
        assertEquals(0, fetches)
        assertTrue(loaded.isEmpty())
    }

    @Test fun aLessonNeverStartsInASessionThatWasAlreadyRunning() = runTest {
        val navigator = navigator()
        navigator.startSession()
        navigator.learnToPlay(request())
        assertEquals(DefaultAppNavigator.CLOSE_SESSION_FIRST, navigator.error.value?.message)
        assertTrue(engine.applied.isEmpty())
        assertEquals(0, fetches)
        assertTrue(loaded.isEmpty())
    }

    @Test fun anOrdinarySessionDoesNotStartALesson() = runTest {
        val navigator = navigator()
        navigator.startSession()
        assertTrue(engine.isRunning.value)
        assertEquals(0, fetches)
        assertTrue(loaded.isEmpty())
    }

    @Test fun aLessonIsTaughtOncePerRequest() = runTest {
        val navigator = navigator()
        navigator.learnToPlay(request())
        assertEquals(1, loaded.size)
        // The next session, started the ordinary way, has no lesson waiting.
        engine.stop()
        navigator.startSession()
        assertEquals(1, fetches)
        assertEquals(1, loaded.size)
    }
}
