package com.handstrudel.social.instruments

import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentLoadException
import com.handstrudel.instruments.InstrumentIssue
import com.handstrudel.instruments.PlayInstrumentRequest
import com.handstrudel.social.data.SocialException
import com.handstrudel.social.model.InstrumentChainLink
import com.handstrudel.social.model.PostInstrumentSummary
import com.handstrudel.social.model.Video
import com.handstrudel.social.video
import com.handstrudel.ui.social.instruments.PostInstrumentModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.UUID

/** The post instrument sheet's state and actions (docs/android-1.0.3-parity.md 1.4; iOS `PostInstrumentSheet`). */
class PostInstrumentModelTest {
    @get:Rule val tmp = TemporaryFolder()

    private val document = InstrumentSamples.generated()
    private val sound = ""","sound_setup":{"version":1,"instrument":"electric_piano_1","waveform":"sine","key":"C",
        "scale":"Minor","progression":"pop","mode":"soundfont","bpm":120,"useSoundFont":true,"autoStrum":false,
        "padVolume":0.3,"gridOctave":3,"gridRange":2}"""

    private fun post(extra: String = ""): Video = video(extra = ""","username":"cyd"$extra""")

    private fun TestScope.model(
        video: Video = post(),
        summary: PostInstrumentSummary = PostInstrumentSummary("Orbit", PostInstrumentSummary.Kind.OWN, remixesAllowed = true),
        store: MyInstrumentsStore = MyInstrumentsStore(tmp.newFolder(), null, this),
        load: suspend (UUID) -> InstrumentDocument = { document },
        chain: suspend (UUID) -> List<InstrumentChainLink> = { emptyList() },
    ) = PostInstrumentModel(video, summary, store, load, chain, this)

    @Test fun buttonsAreDisabledWhileWorkingWhenRemixesAreOffOrWhenSaved() = runTest {
        val gate = CompletableDeferred<InstrumentDocument>()
        val model = model(load = { gate.await() })
        assertTrue(model.playButton().enabled)
        assertTrue(model.saveButton(hasSaved = false).enabled)
        assertTrue(model.remixButton().enabled)
        assertNull(model.remixesOffNote)

        model.save()
        assertTrue(model.state.value.working)
        assertFalse(model.playButton().enabled)
        assertFalse(model.saveButton(hasSaved = false).enabled)
        assertFalse(model.remixButton().enabled)
        gate.complete(document)
        advanceUntilIdle()
        assertFalse(model.state.value.working)

        val saved = model.saveButton(hasSaved = true)
        assertEquals("Saved to My instruments", saved.title)
        assertFalse(saved.enabled)
        assertEquals("save-post-instrument", saved.tag)
        assertEquals("Save to My instruments", model.saveButton(hasSaved = false).title)

        val closed = model(summary = PostInstrumentSummary("Orbit", PostInstrumentSummary.Kind.OWN, remixesAllowed = false))
        assertTrue("Playing never needs the creator's permission.", closed.playButton().enabled)
        assertFalse(closed.saveButton(hasSaved = false).enabled)
        assertFalse(closed.remixButton().enabled)
        assertEquals("The creator turned off saving and remixing. You can still play it.", closed.remixesOffNote)
    }

    @Test fun saveKeepsThePostsFileCreditedToItsMaker() = runTest {
        val store = MyInstrumentsStore(tmp.newFolder(), null, this)
        val video = post()
        val model = model(video = video, store = store)
        model.save()
        advanceUntilIdle()
        val item = store.items.value.single()
        assertEquals(MyInstrument.Kind.SAVED, item.kind)
        assertEquals(video.id, item.sourceVideoId)
        assertEquals("cyd", item.sourceUsername)
        assertEquals(document, item.document)
        assertEquals("Saved to My instruments", model.state.value.message)
        assertTrue(store.hasSaved(video.id))

        // A copy credits the maker of the file, not the poster.
        val copy = model(
            video = post(), store = store,
            summary = PostInstrumentSummary("Orbit", PostInstrumentSummary.Kind.COPY, remixesAllowed = true, sourceUsername = "ana"),
        )
        assertEquals("ana", copy.maker)
        copy.save()
        advanceUntilIdle()
        assertEquals("Saved from @ana", store.items.value.first().origin)
        // A copy without a known maker keeps no name.
        assertNull(model(summary = PostInstrumentSummary("Orbit", PostInstrumentSummary.Kind.COPY)).maker)
        assertEquals("cyd", model(summary = PostInstrumentSummary("Orbit", PostInstrumentSummary.Kind.REMIX)).maker)
    }

    @Test fun remixKeepsAnEditableCopyAndOpensTheEditor() = runTest {
        val store = MyInstrumentsStore(tmp.newFolder(), null, this)
        val video = post()
        val model = model(video = video, store = store)
        model.remix()
        advanceUntilIdle()
        val item = store.items.value.single()
        assertEquals(MyInstrument.Kind.REMIXED, item.kind)
        assertEquals(video.id, item.sourceVideoId)
        assertEquals("Remix of @cyd's instrument", item.origin)
        assertNotEquals(document.spec.id, item.document.spec.id)
        assertTrue(item.document.spec.id.startsWith("gen.orbit.remix-"))
        assertEquals("Orbit remix", item.name)
        assertEquals(item, model.state.value.remixing)
        model.closeEditor()
        assertNull(model.state.value.remixing)
    }

    @Test fun closingTheSheetWhileTheFileLoadsStillSavesAndRemixes() = runTest {
        val store = MyInstrumentsStore(tmp.newFolder(), null, this)
        val gate = CompletableDeferred<InstrumentDocument>()
        val sheet = CoroutineScope(coroutineContext + Job())
        val model = PostInstrumentModel(
            post(), PostInstrumentSummary("Orbit", PostInstrumentSummary.Kind.OWN, remixesAllowed = true),
            store, { gate.await() }, { emptyList() }, scope = sheet, keepScope = this,
        )
        model.save()
        model.remix()
        val sent = mutableListOf<PlayInstrumentRequest>()
        model.play(exactly = false) { sent += it }
        runCurrent()
        sheet.cancel() // the sheet closes before `instrument_spec` arrives
        gate.complete(document)
        advanceUntilIdle()
        assertEquals(
            listOf(MyInstrument.Kind.REMIXED, MyInstrument.Kind.SAVED).sorted(),
            store.items.value.map { it.kind }.sorted(),
        )
        assertTrue("The play handoff needs its host: it goes with the sheet.", sent.isEmpty())
    }

    @Test fun playHandsTheRequestToTheHostWithOrWithoutThePostsSound() = runTest {
        val video = post(sound)
        val model = model(video = video)
        val sent = mutableListOf<PlayInstrumentRequest>()
        model.play(exactly = false) { sent += it }
        model.play(exactly = true) { sent += it }
        advanceUntilIdle()
        assertEquals(2, sent.size)
        assertEquals(document, sent[0].document)
        assertEquals(video.id, sent[0].sourceVideoId)
        assertNull("Play this instrument keeps the player's sound.", sent[0].sound)
        assertEquals(video.soundSetup, sent[1].sound)
        assertNotNull(sent[1].sound)
    }

    @Test fun playThisExactlyOnlyWithASoundAndItsLockedLabel() = runTest {
        assertNull(model().playExactlyButton(locked = false))
        val model = model(video = post(sound))
        assertEquals("Play this exactly", model.playExactlyButton(locked = false)?.title)
        assertEquals("Unlock & play this exactly", model.playExactlyButton(locked = true)?.title)
        assertEquals("play-post-instrument-exactly", model.playExactlyButton(locked = true)?.tag)
        assertEquals("Play this instrument", model.playButton().title)
        assertEquals("play-post-instrument", model.playButton().tag)
        assertEquals("remix-post-instrument", model.remixButton().tag)
    }

    @Test fun failuresShowTheirText() = runTest {
        val missing = model(load = { throw SocialException("This post's instrument is no longer available.") })
        missing.play(exactly = false) { error("must not play") }
        advanceUntilIdle()
        assertEquals("This post's instrument is no longer available.", missing.state.value.failure)
        assertFalse(missing.state.value.working)

        val rejected = model(load = { throw InstrumentLoadException(InstrumentIssue.UNSUPPORTED_VERSION) })
        rejected.save()
        advanceUntilIdle()
        assertEquals("This instrument was made with a newer HandStrudel. Update the app to play it.", rejected.state.value.failure)

        val offline = model(load = { throw IOException("unreachable") })
        offline.remix()
        advanceUntilIdle()
        assertEquals(com.handstrudel.social.instruments.PostInstrumentService.LOAD_FAILED, offline.state.value.failure)
        assertNull(offline.state.value.remixing)

        // The next action clears the last failure.
        val flaky = mutableListOf<Boolean>(true)
        val retry = model(load = { if (flaky.removeFirstOrNull() == true) throw IOException("once") else document })
        retry.save(); advanceUntilIdle()
        assertNotNull(retry.state.value.failure)
        retry.save(); advanceUntilIdle()
        assertNull(retry.state.value.failure)
    }

    @Test fun theLimitIsShownAsAFailure() = runTest {
        val store = MyInstrumentsStore(tmp.newFolder(), null, this)
        repeat(MyInstrumentsStore.LIMIT) { store.addCreated(document).getOrThrow() }
        val model = model(store = store)
        model.save()
        advanceUntilIdle()
        assertEquals("You have 500 instruments. Delete some to keep more.", model.state.value.failure)
        assertNull(model.state.value.message)
    }

    @Test fun theChainShowsOnlyWithMoreThanOneLink() = runTest {
        val video = post()
        val source = UUID.randomUUID()
        val links = listOf(
            InstrumentChainLink(0, video.id, "cyd", "Orbit remix", "remix"),
            InstrumentChainLink(1, source, null, "Orbit", "own"),
        )
        val model = model(video = video, chain = { links })
        assertFalse(model.showsChain)
        model.loadChain()
        assertTrue(model.showsChain)
        assertEquals(links, model.state.value.chain)
        assertEquals("@cyd", PostInstrumentModel.chainUser(links[0]))
        assertEquals("@creator", PostInstrumentModel.chainUser(links[1]))
        assertFalse(PostInstrumentModel.isOriginal(links[0], links))
        assertTrue(PostInstrumentModel.isOriginal(links[1], links))
        assertTrue(PostInstrumentModel.isLast(links[1], links))
        // The last link is not "Original" when it was itself a copy of something hidden.
        val copied = links.take(1) + links[1].copy(instrumentKind = "copy")
        assertFalse(PostInstrumentModel.isOriginal(copied[1], copied))

        val single = model(chain = { links.take(1) })
        single.loadChain()
        assertFalse(single.showsChain)
        val failing = model(chain = { throw IOException("offline") })
        failing.loadChain()
        assertTrue(failing.state.value.chain.isEmpty())
    }

    @Test fun theSheetsTexts() {
        assertEquals("Instrument", PostInstrumentModel.TITLE)
        assertEquals(
            "The instrument is the layout you play. Its sound comes from your own settings unless you play it exactly.",
            PostInstrumentModel.ABOUT,
        )
        assertEquals("Plays this layout with your own sound", PostInstrumentModel.PLAY_HINT)
        assertEquals("Plays this instrument with this post's sound", PostInstrumentModel.PLAY_EXACTLY_HINT)
        assertEquals("Opens an editable copy credited to this post", PostInstrumentModel.REMIX_HINT)
    }
}
