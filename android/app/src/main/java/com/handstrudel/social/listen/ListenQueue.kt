package com.handstrudel.social.listen

import java.util.UUID

/**
 * The play queue as a pure reducer (spec 3.1 "Queue semantics", 5.2 "State"). Every change
 * returns a new value; [ListenPlayer] makes ExoPlayer follow it and reports back. JVM-testable
 * against the contract's `player_cases` (`ListenQueueTest`).
 *
 * - The queue is a snapshot of the list a row was tapped in ([source]); it grows only through
 *   that source's pagination ([wantsMore] → [appended]).
 * - [restartToken] changes whenever the current track must start again from 0 s.
 */
data class ListenQueue(
    val tracks: List<ListenTrack> = emptyList(),
    val index: Int? = null,
    val playing: Boolean = false,
    val source: ListenSource? = null,
    val hasMore: Boolean = false,
    /** The player should ask the source for its next page (end of queue reached or near). */
    val wantsMore: Boolean = false,
    /** Stopped at the end of the last page: Play starts again from the first track. */
    val finished: Boolean = false,
    val failedIds: Set<UUID> = emptySet(),
    val consecutiveFailures: Int = 0,
    /** [ListenStrings.PLAY_FAILED] after too many failures in a row. */
    val error: String? = null,
    val restartToken: Int = 0,
    /** Set when an interruption paused a playing queue, so its end can resume it. */
    val pausedByInterruption: Boolean = false,
    /** [wantsMore] was set by reaching the end: playback continues when the page arrives. */
    val waitingAtEnd: Boolean = false,
    /**
     * Where [source]'s next page starts: built from the last row of the last page as the server
     * sent it, never from a row edited since (a local like moves Top's like count, and a cursor
     * built from it would skip or repeat rows). Null when nothing more was ever listed.
     */
    val nextCursor: ListenCursor? = null,
) {
    val current: ListenTrack? get() = index?.let(tracks::getOrNull)
    val isEmpty: Boolean get() = tracks.isEmpty()

    /**
     * Tapping row [at] of [list] (spec: the queue becomes a snapshot of that list). [cursor] is
     * the list's own next-page cursor ([ListenListModel.nextCursor]); it defaults to one built from
     * the last row, which is only right while no row has been edited locally.
     */
    fun play(
        list: List<ListenTrack>,
        at: Int,
        source: ListenSource,
        hasMore: Boolean,
        cursor: ListenCursor? = list.lastOrNull()?.let { ListenCursor.after(source.mode, it) },
    ): ListenQueue {
        if (list.isEmpty()) return ListenQueue()
        val start = at.coerceIn(list.indices)
        return ListenQueue(
            tracks = list, index = start, playing = true, source = source, hasMore = hasMore,
            restartToken = restartToken + 1, nextCursor = cursor,
        )
    }

    /** Play/pause. Play after the queue finished starts it again from the first track. */
    fun setPlaying(play: Boolean): ListenQueue = when {
        !play -> copy(playing = false, pausedByInterruption = false)
        index == null || tracks.isEmpty() -> this
        finished -> copy(index = 0, playing = true, finished = false, error = null, consecutiveFailures = 0, restartToken = restartToken + 1)
        else -> copy(playing = true, error = null, consecutiveFailures = if (error != null) 0 else consecutiveFailures)
    }

    fun toggle(): ListenQueue = setPlaying(!playing)

    /** Next track; at the end, the next page or stop (like [ended], but by the user). */
    fun next(): ListenQueue = advance(playing = true)

    /**
     * Previous (spec 3.1): after more than 3 s restart the current track, else go back one; at
     * index 0 restart.
     */
    fun previous(positionS: Double): ListenQueue {
        val i = index ?: return this
        val target = if (positionS > ListenPlayback.PREVIOUS_RESTART_THRESHOLD_S || i == 0) i else i - 1
        return copy(index = target, finished = false, restartToken = restartToken + 1)
    }

    /** The current track played to its end. */
    fun ended(): ListenQueue = advance(playing = true).copy(consecutiveFailures = 0)

    /** The current track started producing sound: the failure streak resets. */
    fun started(): ListenQueue = if (consecutiveFailures == 0 && error == null) this else copy(consecutiveFailures = 0, error = null)

    /**
     * The current track failed to load or has no audio: mark it "No sound" and skip. After
     * [ListenPlayback.MAX_CONSECUTIVE_FAILURES] in a row, stop with [ListenStrings.PLAY_FAILED].
     */
    fun failed(id: UUID): ListenQueue {
        if (current?.id != id) return copy(failedIds = failedIds + id)
        val failures = consecutiveFailures + 1
        val marked = copy(failedIds = failedIds + id, consecutiveFailures = failures)
        if (failures >= ListenPlayback.MAX_CONSECUTIVE_FAILURES) return marked.copy(playing = false, error = ListenStrings.PLAY_FAILED)
        return marked.advance(playing = true)
    }

    /** 404/410: the post is gone (hidden or deleted mid-queue). The row leaves the queue. */
    fun gone(id: UUID): ListenQueue = removing { it.id == id }

    /** After Report: the post leaves the queue. */
    fun reported(id: UUID): ListenQueue = removing { it.id == id }

    /** After Block: every track of that creator leaves the queue. */
    fun blocked(creator: UUID): ListenQueue = removing { it.userId == creator }

    /** The source's next page arrived. Continues playback if the queue was waiting at its end. */
    fun appended(page: List<ListenTrack>, hasMore: Boolean): ListenQueue {
        val merged = mergeListenPages(tracks, page)
        val grew = merged.size > tracks.size
        // The cursor moves past the page as received, even when every row was a repeat.
        val cursor = page.lastOrNull()?.let { last -> source?.let { ListenCursor.after(it.mode, last) } } ?: nextCursor
        val next = copy(tracks = merged, hasMore = hasMore, wantsMore = false, waitingAtEnd = false, nextCursor = cursor)
        val i = index
        return when {
            !waitingAtEnd || i == null -> next
            grew -> next.copy(index = i + 1, playing = true, finished = false, restartToken = restartToken + 1)
            // Only repeats came back: ask again, or stop when there is nothing more.
            hasMore -> next.copy(wantsMore = true, waitingAtEnd = true)
            else -> next.copy(playing = false, finished = true)
        }
    }

    /** Loading the next page failed: when waiting at the end, stop on the last track. */
    fun appendFailed(): ListenQueue = when {
        !wantsMore -> this
        waitingAtEnd -> copy(wantsMore = false, waitingAtEnd = false, playing = false, finished = true)
        else -> copy(wantsMore = false)
    }

    /** Ask for the next page ahead of time (near the end of the queue). */
    fun prefetch(): ListenQueue = if (nearEnd && !wantsMore) copy(wantsMore = true) else this

    /** The app went to the background (`ON_STOP`): pause, never auto-resume. */
    fun background(): ListenQueue = copy(playing = false, pausedByInterruption = false)

    /** Back in the foreground: nothing resumes. */
    fun foreground(): ListenQueue = this

    /** An audio interruption began (call, alarm): pause, remembering whether it was playing. */
    fun interruptionBegan(): ListenQueue = copy(playing = false, pausedByInterruption = playing)

    /** The interruption ended; resume only if it paused a playing queue and resuming is allowed. */
    fun interruptionEnded(shouldResume: Boolean): ListenQueue =
        copy(playing = playing || (shouldResume && pausedByInterruption), pausedByInterruption = false)

    /** True when the current row is within [ListenPlayback.LOAD_MORE_WITHIN_ROWS] of the end and more exist. */
    val nearEnd: Boolean
        get() = hasMore && index != null && tracks.size - 1 - index!! < ListenPlayback.LOAD_MORE_WITHIN_ROWS

    // ---- internals --------------------------------------------------------------------

    private fun advance(playing: Boolean): ListenQueue {
        val i = index ?: return this
        return when {
            i + 1 < tracks.size -> copy(index = i + 1, playing = playing, finished = false, restartToken = restartToken + 1)
            hasMore -> copy(wantsMore = true, waitingAtEnd = true)
            else -> copy(playing = false, finished = true)
        }
    }

    private fun removing(match: (ListenTrack) -> Boolean): ListenQueue {
        if (tracks.none(match)) return this
        val i = index
        val currentRemoved = current?.let(match) == true
        val kept = tracks.filterNot(match)
        if (kept.isEmpty()) return ListenQueue(source = source, hasMore = hasMore, restartToken = restartToken + 1, nextCursor = nextCursor)
        val newIndex = when {
            i == null -> null
            // The next surviving track takes the removed one's place.
            else -> tracks.take(i + if (currentRemoved) 0 else 1).count { !match(it) }.let { if (currentRemoved) it else it - 1 }
                .coerceIn(0, kept.size - 1)
        }
        val atEnd = currentRemoved && i != null && tracks.drop(i).all(match)
        val moved = copy(tracks = kept, index = newIndex, restartToken = if (currentRemoved) restartToken + 1 else restartToken)
        return when {
            !atEnd -> moved
            // The removed track was the last one: wait for the next page, or stop.
            hasMore -> moved.copy(playing = false, wantsMore = true, waitingAtEnd = playing)
            else -> moved.copy(playing = false, finished = true)
        }
    }
}
