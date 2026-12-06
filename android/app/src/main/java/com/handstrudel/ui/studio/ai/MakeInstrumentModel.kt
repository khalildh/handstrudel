package com.handstrudel.ui.studio.ai

import com.handstrudel.ai.AIInstrumentError
import com.handstrudel.ai.AIInstrumentExamples
import com.handstrudel.ai.AIInstrumentGenerating
import com.handstrudel.ai.AIInstrumentPrompt
import com.handstrudel.ai.AIInstrumentRequest
import com.handstrudel.ai.AIInstrumentSettings
import com.handstrudel.ai.GeneratedInstrument
import com.handstrudel.ai.MusicSuggestion
import com.handstrudel.capture.CaptureState
import com.handstrudel.engine.StudioEngine
import com.handstrudel.engine.StudioMode
import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.models.MusicKey
import com.handstrudel.models.ScaleSelection
import com.handstrudel.remote.RemoteValues
import com.handstrudel.social.instruments.MyInstrument
import com.handstrudel.social.instruments.MyInstrumentsApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

// Owner: ai (docs/android-1.0.3-parity.md 1.5 "Panel", 2.5). The state and actions of iOS
// `Views/MakeInstrumentPanel.swift`, as a plain class so they are tested without Compose.

/** What the panel shows (iOS `body`: consent, generating, result, else prompt). */
enum class MakeInstrumentPhase { CONSENT, GENERATING, PROMPT, RESULT }

/** The panel's `@State` (iOS `MakeInstrumentPanel`). */
data class MakeInstrumentState(
    val consented: Boolean,
    val prompt: String = "",
    val refineText: String = "",
    val generating: Boolean = false,
    val result: GeneratedInstrument? = null,
    /** The prompt that made the current result (sent with refinements). */
    val originalPrompt: String? = null,
    val message: String? = null,
    val saved: Boolean = false,
    val appliedSuggestion: Boolean = false,
) {
    val phase: MakeInstrumentPhase
        get() = when {
            !consented -> MakeInstrumentPhase.CONSENT
            generating -> MakeInstrumentPhase.GENERATING
            result != null -> MakeInstrumentPhase.RESULT
            else -> MakeInstrumentPhase.PROMPT
        }

    /** iOS `cleanPrompt`. */
    val cleanPrompt: String get() = AIInstrumentPrompt.cleanPrompt(prompt)

    /** The make button: disabled when the trimmed prompt is empty. */
    val canMake: Boolean get() = cleanPrompt.isNotEmpty()

    /** The refine button: disabled when the trimmed refine text is empty. */
    val canRefine: Boolean get() = refineText.trim().isNotEmpty()

    /** "Try <summary>": a suggestion not yet applied. */
    val pendingSuggestion: MusicSuggestion? get() = result?.suggestion?.takeUnless { appliedSuggestion }

    /** Save: disabled when saved or when the result is a built-in. */
    val canSave: Boolean get() = result != null && !saved && !result.spec.isBuiltIn
}

/**
 * The panel's state machine. Main thread only, like the SwiftUI view: every action and every
 * coroutine runs on [scope], which the app gives the main dispatcher.
 */
class MakeInstrumentModel(
    private val generator: AIInstrumentGenerating,
    /** The one "My instruments" list: the same store posts save to and remix into. */
    private val myInstruments: MyInstrumentsApi,
    private val engine: Engine,
    /** iOS `store.hasProAccess`, read when a suggestion is applied. */
    private val hasProAccess: () -> Boolean,
    private val settings: AIInstrumentSettings,
    private val scope: CoroutineScope,
) {
    /** What the panel asks of the engine (a fake in tests; [of] adapts the real one). */
    interface Engine {
        fun playInstrument(document: InstrumentDocument, sourceVideoId: UUID?)
        fun playInstrument(spec: InstrumentSpec)
        fun setKey(key: MusicKey)
        fun setScale(scale: ScaleSelection)

        companion object {
            fun of(engine: StudioEngine): Engine = object : Engine {
                override fun playInstrument(document: InstrumentDocument, sourceVideoId: UUID?) =
                    engine.playInstrument(document, sourceVideoId)
                override fun playInstrument(spec: InstrumentSpec) = engine.playInstrument(spec)
                override fun setKey(key: MusicKey) = engine.setKey(key)
                override fun setScale(scale: ScaleSelection) = engine.setScale(scale)
            }
        }
    }

    private val _state = MutableStateFlow(MakeInstrumentState(consented = settings.hasConsented.value))
    val state: StateFlow<MakeInstrumentState> = _state.asStateFlow()

    val examples: List<String> get() = AIInstrumentExamples.prompts
    val refinements: List<String> get() = AIInstrumentExamples.refinements

    // ---- Text fields --------------------------------------------------------------------

    fun setPrompt(text: String) = _state.update { it.copy(prompt = text) }
    fun setRefineText(text: String) = _state.update { it.copy(refineText = text) }

    // ---- Consent ------------------------------------------------------------------------

    /** "Continue". ("Not now" closes the panel; the view calls its `onClose`.) */
    fun acceptConsent() {
        settings.setConsented(true)
        _state.update { it.copy(consented = true) }
    }

    // ---- Actions ------------------------------------------------------------------------

    /** The make button and the keyboard's go action. */
    fun make() {
        val text = _state.value.cleanPrompt
        if (text.isEmpty()) return
        run(AIInstrumentRequest(prompt = text), original = text)
    }

    /** An example chip: sets the prompt and makes. */
    fun makeExample(example: String) {
        setPrompt(example)
        make()
    }

    /** "Again": the same original prompt, no `current`. */
    fun regenerate() {
        val original = _state.value.originalPrompt ?: return
        run(AIInstrumentRequest(prompt = original), original = original)
    }

    /** The refine button, the keyboard's send action and the refinement chips. */
    fun refine(change: String) {
        val text = AIInstrumentPrompt.cleanPrompt(change)
        val current = _state.value
        val result = current.result
        if (text.isEmpty() || result == null) return
        run(
            AIInstrumentRequest(prompt = text, current = result.body, originalPrompt = current.originalPrompt),
            original = current.originalPrompt,
        )
    }

    /** "New": back to the prompt, result and message cleared. */
    fun startOver() = _state.update { it.copy(result = null, originalPrompt = null, prompt = "", message = null) }

    /** A chip in the "My instruments" row: play it and say so. */
    fun playKept(item: MyInstrument) {
        // The document keeps the file as received, so the AI marker and the post it came from
        // travel with a take played on it.
        engine.playInstrument(item.document, item.sourceVideoId)
        _state.update { it.copy(message = "Playing ${item.document.spec.name}.") }
    }

    private fun run(request: AIInstrumentRequest, original: String?) {
        if (_state.value.generating) return
        _state.update { it.copy(generating = true, message = null) }
        scope.launch {
            val outcome = try {
                generator.generate(request)
            } catch (e: CancellationException) {
                _state.update { it.copy(generating = false) }
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            outcome.fold(
                onSuccess = { generated ->
                    try {
                        show(generated, original)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // iOS's catch-all: nothing on this path is expected to throw, but if the
                        // store or the engine does, the panel stops spinning and says so.
                        _state.update { it.copy(generating = false, message = AIInstrumentError.Unreachable.text) }
                    }
                },
                onFailure = { error ->
                    val message = when (error) {
                        AIInstrumentError.SignInRequired -> SIGN_IN_MESSAGE
                        is AIInstrumentError -> error.text
                        else -> AIInstrumentError.Unreachable.text
                    }
                    _state.update { it.copy(generating = false, message = message) }
                },
            )
        }
    }

    private fun show(generated: GeneratedInstrument, original: String?) {
        val document = document(generated)
        val saved = document?.let(myInstruments::contains) ?: false
        val remaining = generated.quotaRemaining
        _state.update {
            it.copy(
                generating = false,
                result = generated,
                originalPrompt = original,
                refineText = "",
                saved = saved,
                appliedSuggestion = false,
                message = if (remaining != null && remaining <= 2) quotaMessage(remaining) else it.message,
            )
        }
        // Play the file as received so a take posted on it carries the AI marker.
        if (document != null) engine.playInstrument(document, null) else engine.playInstrument(generated.spec)
    }

    /**
     * Keep the generated file in My instruments. A refined instrument keeps its id, so saving it
     * again updates the copy already kept instead of adding another.
     */
    fun save() {
        val result = _state.value.result ?: return
        if (result.spec.isBuiltIn) return
        val document = document(result) ?: return
        val kept = myInstruments.items.value.firstOrNull {
            it.kind == MyInstrument.Kind.CREATED && it.document.spec.id == document.spec.id
        }
        if (kept != null) {
            myInstruments.update(kept.id, document)
        } else {
            val added = myInstruments.addCreated(document)
            added.exceptionOrNull()?.let { error ->
                _state.update { it.copy(message = error.message ?: error.toString()) }
                return
            }
        }
        _state.update { it.copy(saved = true, message = SAVED_MESSAGE) }
        scope.launch {
            try {
                myInstruments.sync()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The store reports its own failures through `syncError`.
            }
            runCatching { myInstruments.syncError.value }.getOrNull()
                ?.let { error -> _state.update { it.copy(message = error) } }
        }
    }

    /**
     * The suggestion changes the player's own settings, never the instrument.
     *
     * The tempo is not applied, as on iOS 1.0.3: `MakeInstrumentPanel.apply` sets `engine.bpm`,
     * a display value that the engine's UI timer overwrites with the smoothed tempo within
     * 125 ms (`EngineController.swift` 1224), so the player's tempo never changes and nothing is
     * saved. Android mirrors that (ported as it is, reported). If iOS is fixed to set
     * `manualBPM`, apply `suggestion.bpm` here through `StudioEngine.setManualBPM`.
     */
    fun applySuggestion() {
        val suggestion = _state.value.pendingSuggestion ?: return
        suggestion.musicKey?.let(engine::setKey)
        suggestion.builtInScale?.let { scale ->
            val choice = ScaleSelection.BuiltIn(scale)
            if (!choice.isPremium || hasProAccess()) engine.setScale(choice)
        }
        _state.update { it.copy(appliedSuggestion = true, message = "Applied ${suggestion.summary}.") }
    }

    private fun document(generated: GeneratedInstrument): InstrumentDocument? =
        try {
            InstrumentDocument.fromJson(generated.body)
        } catch (e: Exception) {
            null
        }

    companion object {
        const val SIGN_IN_MESSAGE = "Sign in on the Profile tab to make instruments."
        const val SAVED_MESSAGE = "Saved to My instruments."
        const val LAST_ONE_MESSAGE = "That was your last one today."

        /** Shown when `remaining <= 2`. */
        fun quotaMessage(remaining: Int): String = if (remaining == 0) LAST_ONE_MESSAGE else "$remaining left today."
    }
}

/** iOS `ContentView.canMakeInstrument`, on plain values. */
object MakeInstrumentAvailability {
    /**
     * Everything `AiSlots.canMakeInstrument` reads, on plain values: the remote key (or, in
     * debug builds, the forced toggle), the mode and the capture state.
     */
    fun canMakeInstrument(
        remote: RemoteValues,
        force: Boolean,
        debug: Boolean,
        mode: StudioMode,
        capture: CaptureState,
    ): Boolean = canMakeInstrument(AIInstrumentSettings.enabled(remote, force, debug), mode, capture)

    /** The wheel instrument on stage, which the "My instruments" row highlights. */
    fun highlightedId(engine: StudioEngine): String = engine.wheelInstrument.id

    /**
     * "Make an instrument" shows on the Scale and Split wheels when the remote flag (or the debug
     * override) turns it on, outside recording: not while a take runs, while the recorder is
     * busy or while counting in.
     */
    fun canMakeInstrument(aiInstrumentsEnabled: Boolean, mode: StudioMode, capture: CaptureState): Boolean =
        aiInstrumentsEnabled &&
            (mode == StudioMode.SCALE || mode == StudioMode.SPLIT) &&
            !capture.isRecording && !capture.isBusy && capture.countdown == null
}
