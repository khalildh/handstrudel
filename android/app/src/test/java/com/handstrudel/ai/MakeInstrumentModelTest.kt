package com.handstrudel.ai

import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.capture.CaptureState
import com.handstrudel.engine.StudioMode
import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import com.handstrudel.models.ScaleSelection
import com.handstrudel.social.instruments.MyInstrument
import com.handstrudel.social.instruments.MyInstrumentsApi
import com.handstrudel.ui.studio.ai.MakeInstrumentAvailability
import com.handstrudel.ui.studio.ai.MakeInstrumentModel
import com.handstrudel.ui.studio.ai.MakeInstrumentPhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

/** The panel's behaviour (iOS `MakeInstrumentPanel` actions) with a fake function, store and engine. */
@OptIn(ExperimentalCoroutinesApi::class)
class MakeInstrumentModelTest {
    private open class FakeEngine : MakeInstrumentModel.Engine {
        val played = mutableListOf<Pair<InstrumentDocument, UUID?>>()
        val playedSpecs = mutableListOf<InstrumentSpec>()
        var appliedKey: MusicKey? = null
        var appliedScale: ScaleSelection? = null
        override fun playInstrument(document: InstrumentDocument, sourceVideoId: UUID?) { played += document to sourceVideoId }
        override fun playInstrument(spec: InstrumentSpec) { playedSpecs += spec }
        override fun setKey(key: MusicKey) { appliedKey = key }
        override fun setScale(scale: ScaleSelection) { appliedScale = scale }
    }

    /** Answers each request in turn; records what was asked. */
    private class FakeGenerator(answers: List<Result<GeneratedInstrument>> = emptyList()) : AIInstrumentGenerating {
        constructor(first: Result<GeneratedInstrument>, vararg rest: Any) :
            this(listOf(first) + rest.map { @Suppress("UNCHECKED_CAST") (it as Result<GeneratedInstrument>) })
        val queue = ArrayDeque(answers)
        val requests = mutableListOf<AIInstrumentRequest>()
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun generate(request: AIInstrumentRequest): Result<GeneratedInstrument> {
            requests += request
            gate?.await()
            return queue.removeFirstOrNull() ?: Result.success(AIFixtures.generated())
        }
    }

    private class Harness(
        scope: TestScope,
        val generator: FakeGenerator = FakeGenerator(),
        val store: MyInstrumentsApi = FakeMyInstruments(),
        consented: Boolean = true,
        var pro: Boolean = false,
    ) {
        val engine = FakeEngine()
        val prefs = InMemoryPrefsStore()
        val settings = AIInstrumentSettings(prefs).also { if (consented) it.setConsented(true) }
        val model = MakeInstrumentModel(generator, store, engine, { pro }, settings, scope)
        val state get() = model.state.value
    }

    private fun success(
        name: String = "Glow Wheel", id: String = AIFixtures.ID, remaining: Int? = 4,
        suggestion: String = "null", status: String = "ok",
    ) = Result.success(AIFixtures.generated(AIFixtures.instrument(id, name), status, suggestion, remaining))

    private fun failed(error: Throwable): Result<GeneratedInstrument> = Result.failure(error)

    // ---- Consent ----

    @Test
    fun testConsentGate() = runTest {
        val h = Harness(this, consented = false)
        assertEquals(MakeInstrumentPhase.CONSENT, h.state.phase)
        h.model.setPrompt("glow")
        h.model.acceptConsent()
        assertEquals(MakeInstrumentPhase.PROMPT, h.state.phase)
        assertTrue(h.settings.hasConsented.value)
        assertEquals("true", h.prefs.getString(AIInstrumentSettings.CONSENT_KEY))
        // Next time the panel opens the consent is remembered.
        val again = MakeInstrumentModel(h.generator, FakeMyInstruments(), FakeEngine(), { false }, AIInstrumentSettings(h.prefs), this)
        assertEquals(MakeInstrumentPhase.PROMPT, again.state.value.phase)
    }

    // ---- Make, Again, Refine, New ----

    @Test
    fun testMakeSendsTheCleanPromptAndPlaysTheBodyAtOnce() = runTest {
        val h = Harness(this)
        assertFalse(h.state.canMake)
        h.model.setPrompt("   ")
        assertFalse("blank prompts don't make", h.state.canMake)
        h.model.make()
        assertTrue(h.generator.requests.isEmpty())

        h.model.setPrompt("  glow wheel \n")
        assertTrue(h.state.canMake)
        h.model.make()
        assertEquals(MakeInstrumentPhase.GENERATING, h.state.phase)
        advanceUntilIdle()

        assertEquals(listOf(AIInstrumentRequest("glow wheel")), h.generator.requests)
        assertEquals(MakeInstrumentPhase.RESULT, h.state.phase)
        assertEquals("glow wheel", h.state.originalPrompt)
        assertEquals("Glow Wheel", h.state.result!!.spec.name)
        // Played at once, from the body as received, so the AI marker and unknown fields travel.
        val (document, source) = h.engine.played.single()
        assertNull(source)
        assertTrue(document.isAIGenerated)
        assertNotNull(document.json["future_field"])
        assertTrue(h.engine.playedSpecs.isEmpty())
        assertNull("4 left: no quota message", h.state.message)
        assertFalse(h.state.saved)
    }

    @Test
    fun testPromptIsCutTo300Characters() = runTest {
        val h = Harness(this)
        h.model.setPrompt(" " + "a".repeat(350))
        h.model.make()
        advanceUntilIdle()
        assertEquals(300, h.generator.requests.single().prompt.length)
        assertEquals(300, AIInstrumentPrompt.PROMPT_LIMIT)
        assertEquals("trimmed before the cut", "b".repeat(300), AIInstrumentPrompt.cleanPrompt("\n  " + "b".repeat(301) + "  "))
    }

    @Test
    fun testExampleChipSetsThePromptAndMakes() = runTest {
        val h = Harness(this)
        h.model.makeExample(h.model.examples[2])
        advanceUntilIdle()
        assertEquals("A calm wheel for slow, sad songs", h.state.prompt)
        assertEquals(AIInstrumentRequest("A calm wheel for slow, sad songs"), h.generator.requests.single())
        assertEquals(
            listOf("Huge zones I can hit without looking", "Chords on the right, glowing notes",
                "A calm wheel for slow, sad songs", "Arpeggio harp from the chord I hold"),
            h.model.examples,
        )
        assertEquals(listOf("Bigger zones", "More glow", "Smaller rest hole", "Chords on the other side"), h.model.refinements)
    }

    @Test
    fun testOneRequestAtATime() = runTest {
        val gate = CompletableDeferred<Unit>()
        val h = Harness(this, generator = FakeGenerator().also { it.gate = gate })
        h.model.setPrompt("glow")
        h.model.make()
        advanceUntilIdle()
        assertTrue(h.state.generating)
        h.model.make()
        h.model.makeExample("other")
        advanceUntilIdle()
        assertEquals(1, h.generator.requests.size)
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(h.state.generating)
        assertEquals(1, h.generator.requests.size)
    }

    @Test
    fun testAgainRefineAndNew() = runTest {
        val h = Harness(this, generator = FakeGenerator(success(), success(name = "Bigger Glow"), success(name = "Again Glow")))
        h.model.setPrompt("glow wheel")
        h.model.make()
        advanceUntilIdle()
        val first = h.state.result!!

        // Refine: the change, the current file as received, the original prompt.
        h.model.setRefineText("  bigger zones ")
        assertTrue(h.state.canRefine)
        h.model.refine(h.state.refineText)
        advanceUntilIdle()
        assertEquals(AIInstrumentRequest("bigger zones", first.body, "glow wheel"), h.generator.requests[1])
        assertEquals("Bigger Glow", h.state.result!!.spec.name)
        assertEquals("", h.state.refineText)
        assertEquals("the original prompt stays", "glow wheel", h.state.originalPrompt)

        // Again: the same original prompt, no current file.
        h.model.regenerate()
        advanceUntilIdle()
        assertEquals(AIInstrumentRequest("glow wheel"), h.generator.requests[2])
        assertEquals("Again Glow", h.state.result!!.spec.name)
        assertEquals(3, h.engine.played.size)

        // A refinement chip sends its text.
        h.model.refine(h.model.refinements[0])
        advanceUntilIdle()
        assertEquals("Bigger zones", h.generator.requests[3].prompt)

        // Blank refinements send nothing.
        h.model.setRefineText("  ")
        assertFalse(h.state.canRefine)
        h.model.refine("  ")
        assertEquals(4, h.generator.requests.size)

        // New: back to the prompt, result and message cleared.
        h.model.startOver()
        assertEquals(MakeInstrumentPhase.PROMPT, h.state.phase)
        assertNull(h.state.result)
        assertNull(h.state.originalPrompt)
        assertEquals("", h.state.prompt)
        assertNull(h.state.message)
        h.model.regenerate()
        h.model.refine("more glow")
        assertEquals("nothing to regenerate or refine", 4, h.generator.requests.size)
    }

    @Test
    fun testFallbackPlaysAndCannotBeSaved() = runTest {
        val fallback = Result.success(
            AIInstrumentClient.decode(AIFixtures.response(AIFixtures.scaleWheelInput, status = "fallback", remaining = null), 200),
        )
        val store = FakeMyInstruments()
        val h = Harness(this, generator = FakeGenerator(fallback), store = store)
        h.model.makeExample("x")
        advanceUntilIdle()
        assertTrue(h.state.result!!.isFallback)
        assertFalse("a built-in is never saved", h.state.canSave)
        h.model.save()
        assertTrue(store.items.value.isEmpty())
        assertEquals(1, h.engine.played.size)
    }

    // ---- Quota ----

    @Test
    fun testQuotaMessages() = runTest {
        val h = Harness(this, generator = FakeGenerator(success(remaining = 3), success(remaining = 2), success(remaining = 1), success(remaining = 0), success(remaining = null)))
        h.model.makeExample("a"); advanceUntilIdle()
        assertNull(h.state.message)
        h.model.regenerate(); advanceUntilIdle()
        assertEquals("2 left today.", h.state.message)
        h.model.regenerate(); advanceUntilIdle()
        assertEquals("1 left today.", h.state.message)
        h.model.regenerate(); advanceUntilIdle()
        assertEquals("That was your last one today.", h.state.message)
        h.model.regenerate(); advanceUntilIdle()
        assertNull("the message is cleared when a request starts", h.state.message)
    }

    // ---- Errors ----

    @Test
    fun testErrorMessages() = runTest {
        val blocked = "That prompt can't be used. Try describing the layout or look you want."
        val h = Harness(this, generator = FakeGenerator(
            failed(AIInstrumentError.SignInRequired),
            failed(AIInstrumentError.Unreachable),
            failed(AIInstrumentError.PromptBlocked(blocked)),
            failed(AIInstrumentError.QuotaExceeded("You've made 5 instruments today. Try again tomorrow.")),
            failed(AIInstrumentError.InvalidPrompt("Keep it under 300 characters.")),
            failed(AIInstrumentError.Server("Something went wrong")),
            failed(IllegalStateException("boom")),
        ))
        val expected = listOf(
            "Sign in on the Profile tab to make instruments.",
            "Couldn't reach HandStrudel. Check your connection and try again.",
            blocked,
            "You've made 5 instruments today. Try again tomorrow.",
            "Keep it under 300 characters.",
            "Something went wrong",
            "Couldn't reach HandStrudel. Check your connection and try again.",
        )
        h.model.setPrompt("glow")
        for (message in expected) {
            h.model.make()
            advanceUntilIdle()
            assertEquals(message, h.state.message)
            assertEquals("back to the prompt", MakeInstrumentPhase.PROMPT, h.state.phase)
            assertFalse(h.state.generating)
        }
        assertTrue(h.engine.played.isEmpty())
    }

    @Test
    fun testAGeneratorThatThrowsShowsTheUnreachableText() = runTest {
        val throwing = AIInstrumentGenerating { throw IllegalStateException("unexpected") }
        val model = MakeInstrumentModel(throwing, FakeMyInstruments(), FakeEngine(), { false },
            AIInstrumentSettings(InMemoryPrefsStore()).also { it.setConsented(true) }, this)
        model.makeExample("x")
        advanceUntilIdle()
        assertEquals(AIInstrumentError.Unreachable.text, model.state.value.message)
        assertFalse(model.state.value.generating)
    }

    @Test
    fun testAnErrorAfterAResultKeepsTheResult() = runTest {
        val h = Harness(this, generator = FakeGenerator(success(), failed(AIInstrumentError.Unreachable)))
        h.model.makeExample("a"); advanceUntilIdle()
        h.model.regenerate(); advanceUntilIdle()
        assertEquals(MakeInstrumentPhase.RESULT, h.state.phase)
        assertEquals(AIInstrumentError.Unreachable.text, h.state.message)
    }

    // ---- Save ----

    @Test
    fun testSaveAddsOnceThenUpdatesTheSameInstrument() = runTest {
        val store = FakeMyInstruments()
        val h = Harness(this, generator = FakeGenerator(success(), success(name = "Bigger Glow")), store = store)
        h.model.makeExample("a"); advanceUntilIdle()
        assertTrue(h.state.canSave)
        h.model.save()
        assertTrue(h.state.saved)
        assertFalse(h.state.canSave)
        assertEquals("Saved to My instruments.", h.state.message)
        advanceUntilIdle()
        assertEquals("sync runs after a save", 1, store.syncs)
        assertEquals("Saved to My instruments.", h.state.message)
        val kept = store.items.value.single()
        assertEquals(MyInstrument.Kind.CREATED, kept.kind)
        assertTrue(kept.document.isAIGenerated)
        assertNotNull(kept.document.json["future_field"])

        // A refinement keeps its id: saving it again updates the kept copy.
        h.model.refine("bigger"); advanceUntilIdle()
        assertFalse(h.state.saved)
        h.model.save(); advanceUntilIdle()
        assertEquals(1, store.items.value.size)
        assertEquals(kept.id, store.updates.single().first)
        assertEquals("Bigger Glow", store.items.value.single().name)
        assertEquals("Saved to My instruments.", h.state.message)
        assertEquals(2, store.syncs)
    }

    @Test
    fun testSaveDoesNotUpdateAnInstrumentOfAnotherKind() = runTest {
        val store = FakeMyInstruments()
        val now = Instant.now()
        val document = InstrumentDocument.fromJson(AIFixtures.instrument())
        store.add(MyInstrument(UUID.randomUUID(), document, MyInstrument.Kind.SAVED, createdAt = now, updatedAt = now))
        val h = Harness(this, generator = FakeGenerator(success(name = "Other")), store = store)
        h.model.makeExample("a"); advanceUntilIdle()
        h.model.save(); advanceUntilIdle()
        assertTrue(store.updates.isEmpty())
        assertEquals(listOf(MyInstrument.Kind.CREATED, MyInstrument.Kind.SAVED), store.items.value.map { it.kind })
    }

    @Test
    fun testSaveShowsTheLimitError() = runTest {
        val store = FakeMyInstruments(limit = 0)
        val h = Harness(this, store = store)
        h.model.makeExample("a"); advanceUntilIdle()
        h.model.save(); advanceUntilIdle()
        assertEquals("You have 0 instruments. Delete some to keep more.", h.state.message)
        assertFalse(h.state.saved)
        assertEquals("no sync after a failed add", 0, store.syncs)
    }

    @Test
    fun testSaveWithoutMyInstrumentsShowsItsMessage() = runTest {
        val h = Harness(this, store = MyInstrumentsApi.Unavailable)
        h.model.makeExample("a"); advanceUntilIdle()
        assertEquals("the panel still makes and plays", 1, h.engine.played.size)
        h.model.save(); advanceUntilIdle()
        assertEquals(MyInstrumentsApi.Unavailable.MESSAGE, h.state.message)
        assertFalse(h.state.saved)
    }

    @Test
    fun testSyncErrorIsShown() = runTest {
        val store = FakeMyInstruments(syncFailure = "Couldn't sync your instruments. They're safe on this device.")
        val h = Harness(this, store = store)
        h.model.makeExample("a"); advanceUntilIdle()
        h.model.save()
        assertEquals("Saved to My instruments.", h.state.message)
        advanceUntilIdle()
        assertEquals("Couldn't sync your instruments. They're safe on this device.", h.state.message)
        assertTrue(h.state.saved)
        assertEquals(1, store.items.value.size)
    }

    @Test
    fun testSavedStateWhenAnIdenticalDocumentIsKept() = runTest {
        val store = FakeMyInstruments()
        val now = Instant.now()
        // Already kept (from any source): the same file.
        val sameFile = InstrumentDocument.fromJson(AIFixtures.instrument())
        store.add(MyInstrument(UUID.randomUUID(), sameFile, MyInstrument.Kind.SAVED, createdAt = now, updatedAt = now))
        val h = Harness(this, store = store)
        h.model.makeExample("a"); advanceUntilIdle()
        assertTrue(h.state.saved)
        assertFalse(h.state.canSave)

        val other = Harness(this, generator = FakeGenerator(success(name = "Different")), store = store)
        other.model.makeExample("b"); advanceUntilIdle()
        assertFalse(other.state.saved)
    }

    @Test
    fun testKeptInstrumentsComeBackAfterAReinstall() = runTest {
        // Kept locally and in the account.
        val account = linkedMapOf<UUID, MyInstrument>()
        val store = FakeMyInstruments(account = account)
        val h = Harness(this, store = store)
        h.model.makeExample("a"); advanceUntilIdle()
        h.model.save(); advanceUntilIdle()
        assertNull(store.syncError.value)
        val row = account.values.single()
        assertEquals(MyInstrument.Kind.CREATED, row.kind)
        assertEquals(JsonPrimitive(true), row.document.json["ai_generated"])
        assertNotNull(row.document.json["future_field"])

        // Reinstall: an empty device store on the same account gets it back on sync.
        val fresh = FakeMyInstruments(account = account)
        assertTrue(fresh.items.value.isEmpty())
        fresh.sync()
        assertEquals(listOf(AIFixtures.ID), fresh.items.value.map { it.document.spec.id })
        assertTrue(fresh.items.value[0].document.isAIGenerated)
        // The panel lists it and plays it with its source.
        val panel = Harness(this, store = fresh)
        panel.model.playKept(fresh.items.value[0])
        assertEquals("Playing Glow Wheel.", panel.state.message)
        assertSame(fresh.items.value[0].document, panel.engine.played.single().first)
    }

    @Test
    fun testKeptInstrumentsStayOnTheDeviceWhenSyncFails() = runTest {
        val store = FakeMyInstruments(syncFailure = "offline")
        val h = Harness(this, store = store)
        h.model.makeExample("a"); advanceUntilIdle()
        h.model.save(); advanceUntilIdle()
        assertEquals(1, store.items.value.size)
        assertNotNull("the account copy failed but the local one is kept", store.syncError.value)
    }

    @Test
    fun testPlayingAKeptInstrumentPassesItsSourcePost() = runTest {
        val h = Harness(this)
        val source = UUID.randomUUID()
        val now = Instant.now()
        val item = MyInstrument(UUID.randomUUID(), InstrumentDocument.fromJson(AIFixtures.instrument(name = "From A Post")),
            MyInstrument.Kind.SAVED, sourceVideoId = source, sourceUsername = "maker", createdAt = now, updatedAt = now)
        h.model.playKept(item)
        assertEquals(source, h.engine.played.single().second)
        assertEquals("Playing From A Post.", h.state.message)
    }

    // ---- Suggestion ----

    @Test
    fun testSuggestionAppliesKeyAndScaleAndHides() = runTest {
        val h = Harness(this, generator = FakeGenerator(success(suggestion = """{"key":"D","scale":"Minor","bpm":70}""")))
        h.model.makeExample("a"); advanceUntilIdle()
        assertNotNull(h.state.pendingSuggestion)
        h.model.applySuggestion()
        assertEquals(MusicKey.D, h.engine.appliedKey)
        assertEquals(ScaleSelection.BuiltIn(Scale.MINOR), h.engine.appliedScale)
        // The tempo is not applied: on iOS `engine.bpm` is a display value the UI timer
        // overwrites at once (MakeInstrumentModel.applySuggestion). The fake engine has no
        // tempo setter, so nothing here can change it.
        assertNull("the button hides", h.state.pendingSuggestion)
        assertEquals("Applied D Minor · 70 BPM.", h.state.message)
        assertEquals("the instrument stays the same", 1, h.engine.played.size)
    }

    @Test
    fun testProScaleOnlyWithProAccess() = runTest {
        val suggestion = """{"key":"E","scale":"Phrygian","bpm":null}"""
        val free = Harness(this, generator = FakeGenerator(success(suggestion = suggestion)))
        free.model.makeExample("a"); advanceUntilIdle()
        free.model.applySuggestion()
        assertEquals(MusicKey.E, free.engine.appliedKey)
        assertNull("a Pro scale is skipped without Pro", free.engine.appliedScale)
        assertEquals("Applied E Phrygian.", free.state.message)

        val pro = Harness(this, generator = FakeGenerator(success(suggestion = suggestion)), pro = true)
        pro.model.makeExample("a"); advanceUntilIdle()
        pro.model.applySuggestion()
        assertEquals(ScaleSelection.BuiltIn(Scale.PHRYGIAN), pro.engine.appliedScale)
    }

    @Test
    fun testANewResultOffersItsSuggestionAgain() = runTest {
        val s = """{"bpm":90}"""
        val h = Harness(this, generator = FakeGenerator(success(suggestion = s), success(suggestion = s)))
        h.model.makeExample("a"); advanceUntilIdle()
        h.model.applySuggestion()
        assertNull(h.state.pendingSuggestion)
        h.model.regenerate(); advanceUntilIdle()
        assertNotNull(h.state.pendingSuggestion)
    }

    @Test
    fun testAnEngineThatThrowsWhilePlayingStopsTheSpinner() = runTest {
        val engine = object : FakeEngine() {
            override fun playInstrument(document: InstrumentDocument, sourceVideoId: UUID?) = throw IllegalStateException("boom")
        }
        val model = MakeInstrumentModel(FakeGenerator(), FakeMyInstruments(), engine, { false },
            AIInstrumentSettings(InMemoryPrefsStore()).also { it.setConsented(true) }, this)
        model.makeExample("x")
        advanceUntilIdle()
        assertFalse(model.state.value.generating)
        assertEquals(AIInstrumentError.Unreachable.text, model.state.value.message)
    }

    // ---- Where it shows ----

    @Test
    fun testCanMakeInstrument() {
        val idle = CaptureState()
        assertTrue(MakeInstrumentAvailability.canMakeInstrument(true, StudioMode.SCALE, idle))
        assertTrue(MakeInstrumentAvailability.canMakeInstrument(true, StudioMode.SPLIT, idle))
        assertFalse(MakeInstrumentAvailability.canMakeInstrument(false, StudioMode.SCALE, idle))
        for (mode in StudioMode.entries.filter { it != StudioMode.SCALE && it != StudioMode.SPLIT }) {
            assertFalse(mode.name, MakeInstrumentAvailability.canMakeInstrument(true, mode, idle))
        }
        assertFalse(MakeInstrumentAvailability.canMakeInstrument(true, StudioMode.SCALE, CaptureState(isRecording = true)))
        assertFalse(MakeInstrumentAvailability.canMakeInstrument(true, StudioMode.SCALE, CaptureState(isBusy = true)))
        assertFalse(MakeInstrumentAvailability.canMakeInstrument(true, StudioMode.SCALE, CaptureState(countdown = 3)))
        assertTrue("loop capture does not hide it on iOS",
            MakeInstrumentAvailability.canMakeInstrument(true, StudioMode.SPLIT, CaptureState(isLoopCapturing = true)))
    }
}
