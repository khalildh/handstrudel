package com.handstrudel.social.daily

import com.handstrudel.models.SoundSetup
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.data.SupabaseRest
import com.handstrudel.store.StreakThemeLoan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** iOS `DailySoundService` (`Social/DailySound.swift`). Read only: the server counts takes itself. */
class DailySoundService(private val rest: SupabaseRest) {
    suspend fun today(): DailySoundPayload = DailySoundPayload.decode(rest.rpc("daily_sound_today", JsonObject(emptyMap())))

    /** Null when the creator has no streak to show (the RPC returns `null`). */
    suspend fun profileStreak(username: String): DailyStreakProfile? {
        val body = rest.rpc("daily_streak_profile", buildJsonObject { put("target_username", username) }).trim()
        if (body.isEmpty() || body == "null") return null
        return RestJson.decodeFromString(DailyStreakProfile.serializer(), body)
    }
}

/**
 * iOS `DailySoundStore`: holds today's sound for the Music home card, the post composer and the
 * hand theme loan. Owner: discovery (1.0.2 #112). Confined to one thread (the main thread in
 * the app, like iOS `@MainActor`).
 *
 * [elapsedMs] is a monotonic clock (`SystemClock.elapsedRealtime`, iOS `systemUptime`): the
 * countdown and the loan run on the server's `server_now` plus the time elapsed on it, so
 * changing the device's date and time moves neither.
 *
 * [onTakePosted] / [onStreakExtended] report `daily_take_posted` and `streak_extended`: a
 * refresh for the same signed-in viewer that flips `posted_today` to true, or that finds a
 * longer `current`. (iOS 1.0.2 defines both events but does not report them yet.)
 */
class DailySoundStore(
    private val load: suspend () -> DailySoundPayload,
    private val elapsedMs: () -> Long,
    private val onTakePosted: () -> Unit = {},
    private val onStreakExtended: () -> Unit = {},
) {
    private val _payload = MutableStateFlow<DailySoundPayload?>(null)
    val payload: StateFlow<DailySoundPayload?> = _payload.asStateFlow()
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()
    private val _loadFailed = MutableStateFlow(false)
    val loadFailed: StateFlow<Boolean> = _loadFailed.asStateFlow()
    private val _themeLoan = MutableStateFlow<StreakThemeLoan?>(null)

    /** The hand theme a 7-day streak lent the player, if it's still running. */
    val themeLoan: StateFlow<StreakThemeLoan?> = _themeLoan.asStateFlow()

    private var fetchedAtElapsedMs = 0L
    private var loadedViewer: UUID? = null
    private var serverNowAtFetch: Instant? = null

    /** The server's clock, advanced by the device's uptime since the last fetch. */
    val serverNow: Instant? get() = serverNowAtFetch?.plusMillis(elapsedMs() - fetchedAtElapsedMs)

    /** Seconds left in today's window, or null before the first load. */
    val timeLeft: Double?
        get() {
            val payload = _payload.value ?: return null
            val now = serverNow ?: return null
            return maxOf(0.0, Duration.between(now, payload.endsAt).toMillis() / 1000.0)
        }

    val isStale: Boolean get() = timeLeft == 0.0

    /** Reloads unless a load for the same account finished within [maxAgeSeconds] on the same day. */
    suspend fun refresh(viewer: UUID? = null, maxAgeSeconds: Double = 0.0) {
        if (maxAgeSeconds > 0 && _payload.value != null && !isStale && loadedViewer == viewer &&
            (elapsedMs() - fetchedAtElapsedMs) / 1000.0 < maxAgeSeconds
        ) return
        if (_isLoading.value) return
        _isLoading.value = true
        try {
            val next = load()
            val previous = _payload.value?.streak?.takeIf { viewer != null && loadedViewer == viewer }
            serverNowAtFetch = next.serverNow
            fetchedAtElapsedMs = elapsedMs()
            loadedViewer = viewer
            _payload.value = next
            _themeLoan.value = next.streak?.themeGrant?.loan(next.serverNow, fetchedAtElapsedMs)
            _loadFailed.value = false
            val streak = next.streak
            if (previous != null && streak != null) {
                if (!previous.postedToday && streak.postedToday) onTakePosted()
                if (streak.current > previous.current) onStreakExtended()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _loadFailed.value = true
        } finally {
            _isLoading.value = false
        }
    }

    /** Forget the signed-in player's streak (after signing out) until the next load. */
    fun clear() {
        _payload.value = null
        serverNowAtFetch = null
        _themeLoan.value = null
    }

    /** Whether posting with [setup] right now would count as a take on today's sound. */
    fun isTodaysSound(setup: SoundSetup?): Boolean {
        setup ?: return false
        val today = _payload.value?.sound?.setup ?: return false
        if (isStale) return false
        return setup.isSameDailySound(today)
    }
}
