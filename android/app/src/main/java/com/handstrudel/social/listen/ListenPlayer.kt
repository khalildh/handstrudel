package com.handstrudel.social.listen

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import okhttp3.OkHttpClient
import java.util.UUID

/**
 * Listen's audio (spec 5.2): one ExoPlayer, video track disabled so no hardware decoder is
 * used, the queue as its playlist (ExoPlayer pre-buffers the next item). Foreground only in
 * 1.0.3: no MediaSessionService, no notification, no manifest change (spec L1).
 *
 * It follows [ListenQueue] ([render]) and reports what happened through [dispatch], which
 * [ListenController] wires to its reducer.
 */
@OptIn(UnstableApi::class)
class ListenPlayer(
    context: Context,
    http: OkHttpClient,
    private val dispatch: ((ListenQueue) -> ListenQueue) -> Unit,
    private val onGone: (UUID) -> Unit,
) : ListenEngine {
    private val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext)
        .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(http)))
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    private var lastRestart = Int.MIN_VALUE
    private var rendering = false
    private var released = false

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // ExoPlayer moved to the next item by itself: the reducer advances to the same index.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) dispatch { it.ended() }
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED && !rendering) dispatch { it.ended() }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) dispatch { it.started() }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (rendering || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) return
            // Audio focus lost for good, or headphones unplugged (becoming noisy).
            dispatch { if (playWhenReady) it else it.setPlaying(false) }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (tracks.groups.isEmpty() || tracks.containsType(C.TRACK_TYPE_AUDIO)) return
            val id = currentId() ?: return
            dispatch { it.failed(id) }
        }

        override fun onPlayerError(error: PlaybackException) {
            val id = currentId() ?: return
            val status = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            if (status == 404 || status == 410) onGone(id) else dispatch { it.failed(id) }
        }
    }

    init {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build()
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.addListener(listener)
    }

    private fun currentId(): UUID? = player.currentMediaItem?.mediaId?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    private fun item(track: ListenTrack): MediaItem =
        MediaItem.Builder().setMediaId(track.id.toString()).setUri(track.audioUrl).build()

    override fun render(queue: ListenQueue) {
        if (released) return
        rendering = true
        try {
            val index = queue.index
            if (index == null || queue.tracks.isEmpty()) {
                player.playWhenReady = false
                if (player.mediaItemCount > 0) player.clearMediaItems()
                return
            }
            syncItems(queue.tracks, index)
            val restart = queue.restartToken != lastRestart
            lastRestart = queue.restartToken
            if (player.currentMediaItemIndex != index) {
                player.seekTo(index, 0)
            } else if (restart && player.currentPosition > NEAR_START_MS) {
                player.seekTo(index, 0)
            }
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.playWhenReady = queue.playing && queue.error == null && !queue.waitingAtEnd
        } finally {
            rendering = false
        }
    }

    /** Makes the playlist equal the queue, appending or removing in place when it can. */
    private fun syncItems(tracks: List<ListenTrack>, index: Int) {
        val have = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        when (val plan = syncPlan(have, tracks.map { it.id.toString() })) {
            SyncPlan.Unchanged -> Unit
            is SyncPlan.Append -> player.addMediaItems(tracks.drop(plan.from).map(::item))
            is SyncPlan.Remove -> plan.indices.forEach(player::removeMediaItem)
            SyncPlan.Replace -> {
                player.setMediaItems(tracks.map(::item), index, 0)
                player.prepare()
            }
        }
    }

    override fun position(): Pair<Double, Double?> {
        if (released) return 0.0 to null
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { it / 1000.0 }
        return player.currentPosition.coerceAtLeast(0) / 1000.0 to duration
    }

    override fun seekTo(seconds: Double) {
        if (released) return
        player.seekTo((seconds * 1000).toLong().coerceAtLeast(0))
    }

    override fun release() {
        if (released) return
        released = true
        player.removeListener(listener)
        player.release()
    }

    /** How [syncItems] turns the playlist into the queue (pure, so it is JVM-tested). */
    sealed interface SyncPlan {
        data object Unchanged : SyncPlan
        /** The queue grew by a page: add the items from [from] on, the current one keeps playing. */
        data class Append(val from: Int) : SyncPlan
        /** Rows left the queue (Report, Block, 404): remove these indices, highest first. */
        data class Remove(val indices: List<Int>) : SyncPlan
        /** Anything else (a new list was tapped): replace the playlist. */
        data object Replace : SyncPlan
    }

    companion object {
        private const val NEAR_START_MS = 500L

        /** The smallest change that makes playlist ids [have] equal queue ids [want]. */
        fun syncPlan(have: List<String>, want: List<String>): SyncPlan {
            if (have == want) return SyncPlan.Unchanged
            if (have.isNotEmpty() && want.size > have.size && want.subList(0, have.size) == have) return SyncPlan.Append(have.size)
            if (have.isNotEmpty() && isSubsequence(want, have)) {
                val keep = want.toHashSet()
                return SyncPlan.Remove(have.indices.reversed().filter { have[it] !in keep })
            }
            return SyncPlan.Replace
        }

        /** True when [sub] is [all] with some items removed, order kept. */
        fun isSubsequence(sub: List<String>, all: List<String>): Boolean {
            var i = 0
            for (item in all) if (i < sub.size && sub[i] == item) i++
            return i == sub.size
        }
    }
}
