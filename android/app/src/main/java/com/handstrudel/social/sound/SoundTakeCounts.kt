package com.handstrudel.social.sound

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * iOS `SoundTakeCounts` (`Social/SoundPageView.swift`): take counts for the feed's sound rows.
 * Rows ask for their post's count as they appear; requests made together are sent as one
 * batch. Owner: discovery (1.0.2 #110).
 *
 * Confined to [scope]'s thread (the main thread in the app, like iOS `@MainActor`). A post is
 * asked about once per process: a failed batch is not retried, and does not stop later ones.
 */
class SoundTakeCounts(
    private val scope: CoroutineScope,
    private val load: suspend (List<UUID>) -> List<SoundTakeCount>,
    private val delayMs: Long = DELAY_MS,
    private val batchSize: Int = SoundService.COUNT_BATCH,
) {
    private val _counts = MutableStateFlow<Map<UUID, Int>>(emptyMap())
    val counts: StateFlow<Map<UUID, Int>> = _counts.asStateFlow()

    private val requested = mutableSetOf<UUID>()
    private val pending = ArrayDeque<UUID>()
    private var scheduled = false

    fun request(video: UUID) {
        if (!requested.add(video)) return
        pending += video
        if (scheduled) return
        scheduled = true
        scope.launch {
            delay(delayMs)
            scheduled = false
            send()
        }
    }

    /** A count learned elsewhere (the sound page's summary). */
    fun record(count: Int, video: UUID) = _counts.update { it + (video to count) }

    /** Sends everything waiting, [batchSize] ids per request. */
    private fun send() {
        while (pending.isNotEmpty()) {
            val batch = List(minOf(batchSize, pending.size)) { pending.removeFirst() }
            scope.launch {
                val rows = try {
                    load(batch)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return@launch
                }
                _counts.update { known -> known + rows.associate { it.videoId to it.takeCount } }
            }
        }
    }

    companion object {
        /** iOS waits 80 ms so the rows of one feed page share a request. */
        const val DELAY_MS = 80L
    }
}
