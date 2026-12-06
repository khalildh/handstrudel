package com.handstrudel.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

// Owner: remote. The fetch bookkeeping iOS `RemoteConfig` and `InstrumentCatalog` each keep
// (`lastFetchAttempt`, `inFlight`), shared by the two Android stores.

/**
 * One refresh at a time: a caller that arrives while a fetch runs waits for that fetch instead
 * of starting another (iOS `if let inFlight { return await inFlight.value }`). The attempt time
 * is set **before** fetching, so failed fetches are throttled too; a cancelled fetch puts it back.
 */
internal class SharedRefresh(private val clock: () -> Long) {
    private val lock = Any()
    private var inFlight: CompletableDeferred<Unit>? = null

    @Volatile
    var lastFetchAttempt: Long? = null
        private set

    /** True when a fetch attempt started less than [intervalMs] ago. */
    fun isThrottled(intervalMs: Long): Boolean {
        val last = lastFetchAttempt ?: return false
        return clock() - last < intervalMs
    }

    /** Runs [fetch] unless one is in flight, in which case it waits for that one. */
    suspend fun run(fetch: suspend () -> Unit) {
        var previousAttempt: Long? = null
        var stamp = 0L
        val (job, owner) = synchronized(lock) {
            val running = inFlight
            if (running != null) {
                running to false
            } else {
                previousAttempt = lastFetchAttempt
                stamp = clock()
                lastFetchAttempt = stamp
                CompletableDeferred<Unit>().also { inFlight = it } to true
            }
        }
        if (!owner) return job.await()
        try {
            fetch()
        } catch (e: CancellationException) {
            // A cancelled fetch applied nothing, so it must not throttle the next one for 15
            // minutes (iOS's fetch is an unstructured Task the caller's cancellation never reaches).
            synchronized(lock) { if (lastFetchAttempt == stamp) lastFetchAttempt = previousAttempt }
            throw e
        } finally {
            synchronized(lock) { inFlight = null }
            job.complete(Unit)
        }
    }

    companion object {
        /** iOS `RemoteConfig.minimumFetchInterval` (15 minutes). */
        const val MINIMUM_FETCH_INTERVAL_MS: Long = 15 * 60 * 1000L
    }
}
