package com.handstrudel.social.listen

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

/** A screen on Listen's own stack: the mode lists, or one creator's tracks. */
sealed interface ListenRoute {
    data object Home : ListenRoute
    data class Creator(val id: UUID, val username: String?) : ListenRoute
}

/** The playback engine the controller drives ([ListenPlayer] with ExoPlayer; a fake in tests). */
interface ListenEngine {
    /** Make the engine follow [queue] (items, current index, restarts, play/pause). */
    fun render(queue: ListenQueue)
    /** Current position and duration in seconds (duration null until known). */
    fun position(): Pair<Double, Double?>
    fun seekTo(seconds: Double)
    fun release()
}

/**
 * What the app shows that would hide Listen (spec 3.6 close rules). [error] is the root error
 * alert, which draws under the Listen dialog (a failed deep link, for one).
 */
data class ListenCloseSignals(val sheet: Any?, val destination: Any?, val engineRunning: Boolean, val error: Any? = null)

/** A like made inside Listen, applied to the feed's loaded items when Listen closes. */
data class ListenLikeChange(val liked: Boolean, val count: Int)

/**
 * What Listen changed that the host's own lists should reflect when it closes (iOS
 * `ListenCloseChanges`): likes, posts reported and creators blocked.
 */
data class ListenCloseChanges(
    val likes: Map<UUID, ListenLikeChange> = emptyMap(),
    val reported: Set<UUID> = emptySet(),
    val blocked: Set<UUID> = emptySet(),
) {
    val isEmpty: Boolean get() = likes.isEmpty() && reported.isEmpty() && blocked.isEmpty()
}

/**
 * The one Listen per process (spec 3.6): the open state and which host renders it, Listen's
 * navigation stack, the play queue and its engine, and the lists that were loaded. Main thread
 * only, like the rest of the UI state.
 */
object ListenController {
    private val _open = MutableStateFlow(false)
    val isOpen: StateFlow<Boolean> = _open.asStateFlow()

    private val _hostToken = MutableStateFlow<String?>(null)
    /** Only the host whose key equals this renders Listen. */
    val hostToken: StateFlow<String?> = _hostToken.asStateFlow()

    private val _stack = MutableStateFlow<List<ListenRoute>>(emptyList())
    val stack: StateFlow<List<ListenRoute>> = _stack.asStateFlow()

    private val _queue = MutableStateFlow(ListenQueue())
    val queue: StateFlow<ListenQueue> = _queue.asStateFlow()

    private val _off = MutableStateFlow(false)
    /** The server answered `LISTEN_OFF`: Listen shows "Listen isn't available right now." */
    val off: StateFlow<Boolean> = _off.asStateFlow()

    private val likes = LinkedHashMap<UUID, ListenLikeChange>()
    private val reported = LinkedHashSet<UUID>()
    private val blocked = LinkedHashSet<UUID>()
    private val lists = HashMap<ListenSource, ListenListModel>()

    /** Set by the host before [open]; null in tests that only check navigation. */
    var service: ListenServicing? = null
    /** Creates the engine the first time something plays. */
    var engineFactory: (() -> ListenEngine)? = null
    /** Page size for the queue's own paging. */
    var pageSize: Int = 20

    private var engine: ListenEngine? = null
    private var scope: CoroutineScope? = null
    private var queueLoad: Job? = null

    /**
     * Opens Listen in host [hostKey] at [route]. While it is open, a second open pushes [route]
     * onto the open stack instead (one Listen per app). Returns true when this opened it.
     */
    fun open(hostKey: String, route: ListenRoute = ListenRoute.Home): Boolean {
        if (_open.value) {
            push(route)
            return false
        }
        _off.value = false
        _stack.value = listOf(route)
        _hostToken.value = hostKey
        _open.value = true
        return true
    }

    fun push(route: ListenRoute) {
        if (!_open.value) return
        if (_stack.value.lastOrNull() == route) return
        _stack.value = _stack.value + route
    }

    /** Back: pops a pushed screen, or closes Listen from its first screen. */
    fun back() {
        if (_stack.value.size > 1) _stack.value = _stack.value.dropLast(1) else close()
    }

    /** Stops and releases the player and forgets the lists. Like changes stay until taken. */
    fun close() {
        if (!_open.value && engine == null) return
        _open.value = false
        _hostToken.value = null
        _stack.value = emptyList()
        _off.value = false
        queueLoad?.cancel()
        queueLoad = null
        engine?.release()
        engine = null
        _queue.value = ListenQueue()
        lists.clear()
        scope?.cancel()
        scope = null
    }

    /**
     * The host [hostKey] left composition (its screen was removed: a destination change, the
     * engine starting). Listen cannot be seen without its host, so it closes and stops playback.
     */
    fun hostDisposed(hostKey: String) {
        if (_hostToken.value == hostKey) close()
    }

    /**
     * Spec 3.6: close when a root sheet or error alert appears, the destination changes or the
     * engine starts.
     */
    fun shouldClose(before: ListenCloseSignals, now: ListenCloseSignals): Boolean =
        (now.sheet != null && now.sheet != before.sheet) ||
            (now.error != null && now.error != before.error) ||
            now.destination != before.destination ||
            (now.engineRunning && !before.engineRunning)

    /** Applies [transform] to the queue and makes the engine follow; pages in when asked. */
    fun dispatch(transform: (ListenQueue) -> ListenQueue) {
        val before = _queue.value
        // Moving to another track near the end fetches the next page ahead of time.
        val next = transform(before).let { if (it.index != before.index) it.prefetch() else it }
        _queue.value = next
        if (next.index != null && engine == null && _open.value) engine = engineFactory?.invoke()
        engine?.render(next)
        if (next.wantsMore) loadMoreForQueue()
    }

    fun position(): Pair<Double, Double?> = engine?.position() ?: (0.0 to null)

    fun seekTo(seconds: Double) { engine?.seekTo(seconds) }

    /** The server said `LISTEN_OFF`: stop playback and show the unavailable state. */
    fun markOff() {
        _off.value = true
        dispatch { it.setPlaying(false) }
    }

    /** The list for [source], kept while Listen is open. */
    fun list(source: ListenSource): ListenListModel =
        lists.getOrPut(source) { ListenListModel(source, { service }, { pageSize }, ::markOff) }

    /** A like succeeded (or was applied optimistically) in Listen. */
    fun applyLike(id: UUID, liked: Boolean, count: Int) {
        likes[id] = ListenLikeChange(liked, count)
        lists.values.forEach { it.update(id) { t -> t.copy(likedByMe = liked, likeCount = count) } }
        _queue.value = _queue.value.copy(tracks = _queue.value.tracks.map { if (it.id == id) it.copy(likedByMe = liked, likeCount = count) else it })
    }

    /** Likes, reports and blocks made in Listen since the last call (the host applies them on close). */
    fun takeCloseChanges(): ListenCloseChanges =
        ListenCloseChanges(LinkedHashMap(likes), LinkedHashSet(reported), LinkedHashSet(blocked)).also {
            likes.clear(); reported.clear(); blocked.clear()
        }

    /** Report: the post leaves every loaded list and the queue. */
    fun removeTrack(id: UUID) {
        reported += id
        lists.values.forEach { it.remove { t -> t.id == id } }
        dispatch { it.reported(id) }
    }

    /** 404/410: the post is gone. */
    fun trackGone(id: UUID) {
        lists.values.forEach { it.remove { t -> t.id == id } }
        dispatch { it.gone(id) }
    }

    /** Block: the creator's tracks leave every loaded list and the queue. */
    fun removeCreator(creator: UUID) {
        blocked += creator
        lists.values.forEach { it.remove { t -> t.userId == creator } }
        dispatch { it.blocked(creator) }
    }

    private fun scope(): CoroutineScope =
        scope ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }

    private fun loadMoreForQueue() {
        if (queueLoad?.isActive == true) return
        val current = _queue.value
        val source = current.source
        // The cursor saved when the page arrived, not one built from the (maybe edited) last row.
        val cursor = current.nextCursor
        val service = service
        if (source == null || cursor == null || service == null) {
            _queue.value = current.appendFailed()
            return
        }
        val limit = pageSize
        // Started after it is stored, so the body can tell whether it is still the current load.
        val job = scope().launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            // This load is done: a page of repeats may ask for the next one right away.
            fun finished() { if (queueLoad === self) queueLoad = null }
            try {
                val page = service.tracks(source, cursor, limit)
                finished()
                if (_queue.value.source != source) return@launch
                dispatch { it.appended(page, hasMore = page.size >= limit) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ListenError.Off) {
                finished()
                markOff()
            } catch (e: Exception) {
                finished()
                if (_queue.value.source == source) dispatch { it.appendFailed() }
            }
        }
        queueLoad = job
        job.start()
    }

    /** Tests only. */
    internal fun resetForTests() {
        close()
        likes.clear(); reported.clear(); blocked.clear()
        service = null
        engineFactory = null
        pageSize = 20
    }
}

/**
 * One loaded list (a mode or a creator), kept by [ListenController] while Listen is open.
 * Rows are de-duplicated by id across pages.
 */
class ListenListModel internal constructor(
    val source: ListenSource,
    private val service: () -> ListenServicing?,
    private val pageSize: () -> Int,
    private val onOff: () -> Unit,
) {
    private val _tracks = MutableStateFlow<List<ListenTrack>>(emptyList())
    val tracks: StateFlow<List<ListenTrack>> = _tracks.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()
    private val _loaded = MutableStateFlow(false)
    /** A first page arrived (or failed). Empty states show only after this. */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()
    private val _error = MutableStateFlow<ListenError?>(null)
    val error: StateFlow<ListenError?> = _error.asStateFlow()
    private val _hasMore = MutableStateFlow(false)
    val hasMore: StateFlow<Boolean> = _hasMore.asStateFlow()
    private val _noFollows = MutableStateFlow(false)
    /** Following only: the first page was empty and the probe found no follows. */
    val confirmedNoFollows: StateFlow<Boolean> = _noFollows.asStateFlow()

    private var generation = 0

    /**
     * Where the next page starts, from the last row of the last page as the server sent it
     * (iOS `ListenPresence` does the same). Rows edited since (a like changes Top's like count)
     * or removed (Report, Block, 404) must not move it, or pages would skip or repeat rows.
     */
    var nextCursor: ListenCursor? = null
        private set

    /** First page (also pull to refresh). [viewer] is needed for the Following probe. */
    suspend fun refresh(viewer: UUID?) {
        val service = service() ?: return
        val request = ++generation
        _loading.value = true
        try {
            val limit = pageSize()
            val page = service.tracks(source, null, limit)
            if (request != generation) return
            _tracks.value = mergeListenPages(emptyList(), page)
            nextCursor = page.lastOrNull()?.let { ListenCursor.after(source.mode, it) }
            _hasMore.value = page.size >= limit
            _error.value = null
            _noFollows.value = source.mode == ListenMode.FOLLOWING && page.isEmpty() && viewer != null &&
                runCatching { !service.hasFollows(viewer) }.getOrDefault(false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (request != generation) return
            val error = LiveListenService.mapError(e)
            _error.value = error
            if (error is ListenError.Off) onOff()
        } finally {
            if (request == generation) {
                _loading.value = false
                _loaded.value = true
            }
        }
    }

    /** The next page, when there is one and nothing is loading. */
    suspend fun loadMore() {
        val service = service() ?: return
        val cursor = nextCursor ?: return
        if (_loading.value || !_hasMore.value) return
        val request = generation
        _loading.value = true
        try {
            val limit = pageSize()
            val page = service.tracks(source, cursor, limit)
            if (request != generation) return
            _tracks.value = mergeListenPages(_tracks.value, page)
            page.lastOrNull()?.let { nextCursor = ListenCursor.after(source.mode, it) }
            _hasMore.value = page.size >= limit
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (request != generation) return
            val error = LiveListenService.mapError(e)
            if (error is ListenError.Off) { _error.value = error; onOff() }
            // A failed next page keeps what is listed; scrolling again retries.
        } finally {
            if (request == generation) _loading.value = false
        }
    }

    internal fun update(id: UUID, transform: (ListenTrack) -> ListenTrack) {
        if (_tracks.value.none { it.id == id }) return
        _tracks.value = _tracks.value.map { if (it.id == id) transform(it) else it }
    }

    internal fun remove(match: (ListenTrack) -> Boolean) {
        if (_tracks.value.any(match)) _tracks.value = _tracks.value.filterNot(match)
    }
}
