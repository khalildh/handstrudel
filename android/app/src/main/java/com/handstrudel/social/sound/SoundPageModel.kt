package com.handstrudel.social.sound

import com.handstrudel.social.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * The state and loading rules of iOS `SoundPageView` (`Social/SoundPageView.swift`), kept
 * apart from Compose so they can be tested on the JVM. Owner: discovery (1.0.2 #110).
 *
 * [video] is the post the page was opened from. Confined to one thread (the main thread in
 * the app).
 */
class SoundPageModel(
    private val video: Video,
    private val loadSummary: suspend (UUID) -> SoundSummary?,
    private val loadVideo: suspend (UUID) -> Video?,
    private val loadTakes: suspend (sound: UUID, order: SoundTakeOrder, after: Video?) -> List<Video>,
    private val recordCount: (count: Int, video: UUID) -> Unit = { _, _ -> },
    private val pageSize: Int = SoundService.PAGE_SIZE,
) {
    data class State(
        val summary: SoundSummary? = null,
        val summaryLoaded: Boolean = false,
        val original: Video? = null,
        val order: SoundTakeOrder = SoundTakeOrder.TOP,
        val takes: List<Video> = emptyList(),
        val more: Boolean = false,
        val loading: Boolean = false,
        val failed: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var generation = 0

    /** The caller reloads with `load(reset = true)` when the order changes. */
    fun setOrder(order: SoundTakeOrder) = _state.update { it.copy(order = order) }

    /**
     * Loads the first page ([reset]) or the next one. A reset starts a new generation, so a
     * page still in flight for the previous sort order is dropped instead of appended.
     */
    suspend fun load(reset: Boolean) {
        if (reset) {
            generation += 1
            _state.update { it.copy(takes = emptyList(), more = false) }
        } else if (_state.value.loading || !_state.value.more) {
            return
        }
        val request = generation
        val requestOrder = _state.value.order
        val after = if (reset) null else _state.value.takes.lastOrNull()
        _state.update { it.copy(loading = true) }
        try {
            if (!_state.value.summaryLoaded) {
                val loaded = loadSummary(video.id)
                if (!_state.value.summaryLoaded) {
                    _state.update { it.copy(summary = loaded, summaryLoaded = true) }
                    if (loaded != null) {
                        recordCount(loaded.takeCount, video.id)
                        loaded.originalVideoId?.let { id ->
                            val original = if (id == video.id) video else loadVideo(id)
                            _state.update { it.copy(original = original) }
                        }
                    }
                }
            }
            if (request != generation) return
            val sound = _state.value.summary?.soundId ?: return
            val page = loadTakes(sound, requestOrder, after)
            if (request != generation) return
            coroutineContext.ensureActive()
            _state.update { state ->
                val known = state.takes.map { it.id }.toSet()
                state.copy(takes = state.takes + page.filter { it.id !in known }, more = page.size == pageSize, failed = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (request == generation) _state.update { it.copy(failed = true) }
        } finally {
            if (request == generation) _state.update { it.copy(loading = false) }
        }
    }
}
