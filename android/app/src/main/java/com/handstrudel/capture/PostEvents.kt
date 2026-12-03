package com.handstrudel.capture

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.util.UUID

/**
 * "A post was published" for the workstreams that react to it (1.0.2 seam S5): growth refreshes
 * invite rewards and counts `reply_posted`, discovery refreshes the daily sound. Frozen after
 * the seams commit; only capture emits.
 *
 * iOS spreads this over `InviteManager.shared.postPublished()` and the daily store's refresh
 * after `DraftPostUpdate.posted`.
 */
object PostEvents {
    /** [wasReply] is true when the published post carried a `reply_to_id`. */
    data class Published(val draftId: UUID, val videoId: UUID, val wasReply: Boolean)

    private val _published = MutableSharedFlow<Published>(extraBufferCapacity = 16)

    /** No replay: a collector only sees posts published while it is collecting. */
    val published: SharedFlow<Published> = _published

    /** Capture only. Never suspends; with 16 unprocessed events the newest one is dropped. */
    fun emit(event: Published) {
        _published.tryEmit(event)
    }
}
