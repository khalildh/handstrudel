package com.handstrudel.ui.social.instruments

import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.PlayInstrumentRequest
import com.handstrudel.social.instruments.MyInstrument
import com.handstrudel.social.instruments.MyInstrumentsStore
import com.handstrudel.social.instruments.PostInstrumentService
import com.handstrudel.social.model.InstrumentChainLink
import com.handstrudel.social.model.PostInstrumentSummary
import com.handstrudel.social.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "Post instrument sheet"). The state and
// actions of iOS `PostInstrumentSheet`, apart from the composable.

/**
 * Play, keep or remix the instrument a post was played on. Every action loads the file from the
 * post and validates it with the loader first ([load], iOS `FeedService.instrument(for:)`).
 */
class PostInstrumentModel(
    val video: Video,
    val summary: PostInstrumentSummary,
    private val store: MyInstrumentsStore,
    private val load: suspend (UUID) -> InstrumentDocument,
    private val loadChain: suspend (UUID) -> List<InstrumentChainLink>,
    /** The sheet's scope: the chain and the play handoff, which needs its host still there. */
    private val scope: CoroutineScope,
    /**
     * Where Save and Remix run (`SharingServices.scope`): like iOS's unstructured `Task {}`,
     * they finish even when the sheet closes while the file loads.
     */
    private val keepScope: CoroutineScope = scope,
) {
    data class State(
        val chain: List<InstrumentChainLink> = emptyList(),
        val working: Boolean = false,
        val message: String? = null,
        val failure: String? = null,
        /** The remix being edited (iOS `remixing`): the editor titled "Remix" is open while set. */
        val remixing: MyInstrument? = null,
    )

    /** One action button as the sheet draws it. */
    data class Button(val title: String, val enabled: Boolean, val tag: String)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** Whoever made the version on this post (iOS `maker`). */
    val maker: String? get() = if (summary.kind == PostInstrumentSummary.Kind.COPY) summary.sourceUsername else video.username

    /** iOS `.task(id: video.id)`: the remix chain; a failure shows none. */
    suspend fun loadChain() {
        val chain = try {
            loadChain(video.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        _state.update { it.copy(chain = chain) }
    }

    /** iOS `if chain.count > 1 { chainList }`. */
    val showsChain: Boolean get() = state.value.chain.size > 1

    // ---- Buttons ----

    fun playButton(state: State = this.state.value) = Button("Play this instrument", !state.working, "play-post-instrument")

    /** Only when the post has a sound setup. */
    fun playExactlyButton(locked: Boolean, state: State = this.state.value): Button? {
        video.soundSetup ?: return null
        return Button(if (locked) "Unlock & play this exactly" else "Play this exactly", !state.working, "play-post-instrument-exactly")
    }

    fun saveButton(hasSaved: Boolean, state: State = this.state.value) = Button(
        if (hasSaved) "Saved to My instruments" else "Save to My instruments",
        !state.working && summary.remixesAllowed && !hasSaved,
        "save-post-instrument",
    )

    fun remixButton(state: State = this.state.value) = Button("Remix", !state.working && summary.remixesAllowed, "remix-post-instrument")

    /** iOS shows it under the buttons when remixes are off. */
    val remixesOffNote: String? get() = if (summary.remixesAllowed) null else REMIXES_OFF

    // ---- Actions ----

    /** "Play this instrument" / "Play this exactly": the request goes to [send] (the host's start handoff). */
    fun play(exactly: Boolean, send: (PlayInstrumentRequest) -> Unit) = withDocument(scope) { document ->
        send(PlayInstrumentRequest(document, video.id, if (exactly) video.soundSetup else null))
    }

    fun save() = withDocument(keepScope) { document ->
        store.save(document, video.id, maker)
        _state.update { it.copy(message = SAVED) }
        store.syncInBackground()
    }

    fun remix() = withDocument(keepScope) { document ->
        val item = store.remix(document, video.id, maker)
        _state.update { it.copy(remixing = item) }
        store.syncInBackground()
    }

    fun closeEditor() = _state.update { it.copy(remixing = null) }

    /** iOS `load(_:)`: working while it runs, the failure's text when it throws. */
    private fun withDocument(on: CoroutineScope, use: (InstrumentDocument) -> Unit) {
        _state.update { it.copy(working = true, failure = null) }
        on.launch {
            try {
                use(load(video.id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(failure = PostInstrumentService.message(e)) }
            } finally {
                _state.update { it.copy(working = false) }
            }
        }
    }

    companion object {
        const val TITLE = "Instrument"
        const val ABOUT =
            "The instrument is the layout you play. Its sound comes from your own settings unless you play it exactly."
        const val SAVED = "Saved to My instruments"
        const val REMIXES_OFF = "The creator turned off saving and remixing. You can still play it."
        const val PLAY_HINT = "Plays this layout with your own sound"
        const val PLAY_EXACTLY_HINT = "Plays this instrument with this post's sound"
        const val REMIX_HINT = "Opens an editable copy credited to this post"

        /** A chain row's name: "@<username>", or "@creator" when the row has none. */
        fun chainUser(link: InstrumentChainLink): String = "@${link.username ?: "creator"}"

        /** The last link is marked "Original" when its maker made it. */
        fun isOriginal(link: InstrumentChainLink, chain: List<InstrumentChainLink>): Boolean =
            link.depth == chain.size - 1 && link.kind == PostInstrumentSummary.Kind.OWN

        /** The last link gets the star icon (iOS `link.depth == chain.count - 1`). */
        fun isLast(link: InstrumentChainLink, chain: List<InstrumentChainLink>): Boolean = link.depth == chain.size - 1
    }
}
