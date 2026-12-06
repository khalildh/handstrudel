package com.handstrudel.social.moderation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

// The state and loading rules of the three moderation screens (1.0.2 #119; iOS
// `Social/ModerationView.swift`), kept out of the composables so they are unit-tested on the
// JVM. Owner: growth. Main-thread confined, like the SwiftUI `@State` they replace.

/** iOS `ModerationView`: the queue of reported and moderated posts and comments. */
class ModerationQueueModel(private val service: ModerationService) {
    data class State(
        val filter: ModerationFilter = ModerationFilter.OPEN,
        val sort: ModerationSort = ModerationSort.NEWEST,
        val items: List<ModerationItem> = emptyList(),
        /** Signed URLs by video id; rows without one show the public thumbnail or a placeholder. */
        val media: Map<UUID, ModerationMedia> = emptyMap(),
        /** True from the start: the screen loads as soon as it opens, so it never flashes "Nothing to review". */
        val loading: Boolean = true,
        val canLoadMore: Boolean = false,
        val error: String? = null,
    ) {
        /** The "Nothing to review" / "Nothing here" panel. */
        val showsEmpty: Boolean get() = error == null && items.isEmpty() && !loading

        /** Visible posts still show through the public worker if signed URLs aren't available. */
        fun thumbUrl(item: ModerationItem): String? = media[item.videoId]?.thumb ?: item.publicThumbUrl

        /** The last row asks for the next page when the previous one was full. */
        fun loadsMoreAt(item: ModerationItem): Boolean = canLoadMore && items.lastOrNull()?.id == item.id
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** Counts reloads, so an answer for a filter or sort that is no longer shown is dropped. */
    private var generation = 0

    /**
     * The last row asks for the next page once, when it comes on screen. An ask that arrives
     * while a load is running, or whose page a reload of the same list overtook, is kept and
     * answered when that load is done, so the list never stops short because of the timing
     * (on iOS such an ask is lost until the row scrolls away and back).
     */
    private var wantsMore = false

    /** The screen reloads when either changes (iOS `.task(id: "<filter>-<sort>")`). */
    fun setFilter(filter: ModerationFilter) {
        if (filter != _state.value.filter) wantsMore = false
        _state.update { it.copy(filter = filter) }
    }

    fun setSort(sort: ModerationSort) {
        if (sort != _state.value.sort) wantsMore = false
        _state.update { it.copy(sort = sort) }
    }

    suspend fun reload() {
        val run = ++generation
        val (filter, sort) = _state.value.let { it.filter to it.sort }
        _state.update { it.copy(loading = true) }
        try {
            val page = service.queue(filter, sort).distinctBy { it.id }
            if (run != generation) return
            _state.update { it.copy(items = page, canLoadMore = page.size == ModerationService.PAGE_SIZE, error = null) }
            loadMedia(page)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (run == generation) {
                _state.update { it.copy(items = emptyList(), canLoadMore = false, error = ModerationText.QUEUE_FAILED) }
            }
        } finally {
            if (run == generation) _state.update { it.copy(loading = false) }
        }
        if (run == generation) moreIfWanted()
    }

    suspend fun loadMore() {
        val current = _state.value
        if (current.loading) {
            wantsMore = true
            return
        }
        val run = generation
        _state.update { it.copy(loading = true) }
        try {
            val page = try {
                service.queue(current.filter, current.sort, offset = current.items.size)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (run != generation) {
                // A reload replaced the list this page continued: ask again if it is the same list.
                val now = _state.value
                if (now.filter == current.filter && now.sort == current.sort) wantsMore = true
            } else if (page != null) {
                _state.update { state ->
                    val known = state.items.mapTo(HashSet()) { it.id }
                    state.copy(
                        items = state.items + page.filter { known.add(it.id) },
                        canLoadMore = page.size == ModerationService.PAGE_SIZE,
                    )
                }
                loadMedia(page)
            }
        } finally {
            if (run == generation) _state.update { it.copy(loading = false) }
        }
        // While a reload is still running, it answers the ask when it is done.
        if (!_state.value.loading) moreIfWanted()
    }

    private suspend fun moreIfWanted() {
        if (!wantsMore) return
        wantsMore = false
        if (_state.value.canLoadMore) loadMore()
    }

    /** Playback for hidden posts needs signed URLs; without them rows show a placeholder. */
    private suspend fun loadMedia(page: List<ModerationItem>) {
        val known = _state.value.media
        val missing = page.map { it.videoId }.filter { it !in known }
        val signed = try {
            service.media(missing)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        _state.update { it.copy(media = it.media + signed) }
    }
}

/** iOS `ModerationDetailView`: one item, its reports and the actions on it. */
class ModerationDetailModel(
    private val service: ModerationService,
    item: ModerationItem,
    media: ModerationMedia?,
    /** Runs after an action went through: the queue behind the detail reloads. */
    private val onChange: suspend () -> Unit,
) {
    data class State(
        val item: ModerationItem,
        val reports: List<ModerationReport> = emptyList(),
        val note: String = "",
        /** The action waiting in the confirmation dialog. */
        val pending: ModerationAction? = null,
        val working: Boolean = false,
        /** The "Couldn't moderate" alert. */
        val error: String? = null,
        /** "Hidden", "Restored", … after the last action. */
        val done: String? = null,
    )

    private val _state = MutableStateFlow(State(item))
    val state: StateFlow<State> = _state

    /** Only posts have a player; a comment shows its text alone. */
    val showsPlayer: Boolean = item.kind == ModerationItem.Kind.POST

    /**
     * What the player plays, decided once when the detail opens (iOS `.task`): the signed URL,
     * or the public one while the post is visible. Null shows "Preview unavailable".
     */
    val playerUrl: String? = if (showsPlayer) media?.video ?: item.publicVideoUrl else null

    suspend fun load() {
        val item = _state.value.item
        val reports = try {
            service.reports(item)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        _state.update { it.copy(reports = reports) }
    }

    fun setNote(note: String) = _state.update { it.copy(note = note) }

    /** An action button: opens the confirmation dialog. */
    fun ask(action: ModerationAction) = _state.update { it.copy(pending = action) }

    fun cancel() = _state.update { it.copy(pending = null) }

    fun dismissError() = _state.update { it.copy(error = null) }

    /** The confirmation button: closes the dialog and gives the action to run, if any. */
    fun confirm(): ModerationAction? {
        val action = _state.value.pending
        _state.update { it.copy(pending = null) }
        return action
    }

    suspend fun run(action: ModerationAction) {
        if (_state.value.working) return
        _state.update { it.copy(working = true) }
        try {
            val before = _state.value
            try {
                service.perform(action, before.item, before.note)
            } catch (e: ModerationException) {
                _state.update { it.copy(error = e.message) }
                return
            }
            _state.update { it.copy(note = "", done = action.doneText) }
            onChange()
            val fresh = try {
                service.queue(ModerationFilter.ALL, ModerationSort.NEWEST).firstOrNull { it.id == before.item.id }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (fresh != null) _state.update { it.copy(item = fresh) }
            try {
                val reports = service.reports(_state.value.item)
                _state.update { it.copy(reports = reports) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keeps the reports it had.
            }
        } finally {
            _state.update { it.copy(working = false) }
        }
    }
}

/** iOS `ModerationLogView`: every moderation action, newest first. */
class ModerationLogModel(private val service: ModerationService) {
    data class State(
        val entries: List<ModerationLogEntry> = emptyList(),
        val loaded: Boolean = false,
        val failed: Boolean = false,
    ) {
        /** "Couldn't load the audit log." / "No moderation actions yet." / nothing. */
        val message: String?
            get() = when {
                failed -> ModerationText.LOG_FAILED
                loaded && entries.isEmpty() -> ModerationText.LOG_EMPTY
                else -> null
            }

        /** The last row asks for the next page while every page so far was full. */
        fun loadsMoreAt(entry: ModerationLogEntry): Boolean =
            entries.lastOrNull()?.id == entry.id && entries.size % ModerationService.PAGE_SIZE == 0
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    suspend fun load() {
        try {
            val entries = service.log().distinctBy { it.id }
            _state.update { it.copy(entries = entries, failed = false, loaded = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _state.update { it.copy(failed = true, loaded = true) }
        }
    }

    suspend fun more() {
        val page = try {
            service.log(offset = _state.value.entries.size)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        _state.update { state ->
            val known = state.entries.mapTo(HashSet()) { it.id }
            state.copy(entries = state.entries + page.filter { known.add(it.id) })
        }
    }
}
