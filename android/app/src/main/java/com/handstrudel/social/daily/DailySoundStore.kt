package com.handstrudel.social.daily

import com.handstrudel.app.PrefsStore
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.data.SupabaseRest
import com.handstrudel.store.StreakThemeLoan
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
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
    private val _themeLoanResolved = MutableStateFlow(false)

    /**
     * False until a load has succeeded in this process: before that, a null [themeLoan] only
     * means "not asked yet", not "no loan". (iOS has no such flag; Android restores the saved
     * session after launch, so its first null is not the server's word.)
     */
    val themeLoanResolved: StateFlow<Boolean> = _themeLoanResolved.asStateFlow()

    private var fetchedAtElapsedMs = 0L
    private var loadedViewer: UUID? = null
    private var serverNowAtFetch: Instant? = null
    private var loadingViewer: UUID? = null

    /** A refresh for another account that arrived during a load; it runs when that load ends. */
    private var waiting: Waiting? = null
    private class Waiting(val viewer: UUID?)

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

    /**
     * Reloads unless a load for the same account finished within [maxAgeSeconds] on the same day.
     *
     * Like iOS, a refresh that arrives while another one is loading is dropped. Two things
     * differ, because here the callers are screen effects that are cancelled when the account
     * changes, and the account changes right after launch (the saved session is restored
     * asynchronously): a load always runs to its end, so the loading flag cannot stick; and a
     * refresh for a different [viewer] is not dropped but runs next, and the load it interrupts
     * is not shown (it was made for the wrong account).
     */
    suspend fun refresh(viewer: UUID? = null, maxAgeSeconds: Double = 0.0) {
        if (maxAgeSeconds > 0 && _payload.value != null && !isStale && loadedViewer == viewer &&
            (elapsedMs() - fetchedAtElapsedMs) / 1000.0 < maxAgeSeconds
        ) return
        if (_isLoading.value) {
            waiting = if (viewer != loadingViewer) Waiting(viewer) else null
            return
        }
        _isLoading.value = true
        try {
            withContext(NonCancellable) {
                var next: Waiting? = Waiting(viewer)
                while (next != null) {
                    loadingViewer = next.viewer
                    loadOnce(next.viewer)
                    next = waiting
                    waiting = null
                }
            }
        } finally {
            _isLoading.value = false
        }
    }

    private suspend fun loadOnce(viewer: UUID?) {
        val next = try {
            load()
        } catch (_: Exception) {
            if (waiting == null) _loadFailed.value = true
            return
        }
        if (waiting != null) return
        val previous = _payload.value?.streak?.takeIf { viewer != null && loadedViewer == viewer }
        serverNowAtFetch = next.serverNow
        fetchedAtElapsedMs = elapsedMs()
        loadedViewer = viewer
        _payload.value = next
        _themeLoan.value = next.streak?.themeGrant?.loan(next.serverNow, fetchedAtElapsedMs)
        _themeLoanResolved.value = true
        _loadFailed.value = false
        val streak = next.streak
        if (previous != null && streak != null) {
            if (!previous.postedToday && streak.postedToday) onTakePosted()
            if (streak.current > previous.current) onStreakExtended()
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

/**
 * Remembers, across launches, which hand theme the streak loan is lending, so the app notices
 * a loan that ended while it was closed. (iOS does not need this: it forgets the selected theme
 * whenever it is not unlocked. Android keeps the selection and learns what is owned after
 * launch, so it has to know that the theme was on loan.)
 */
class StreakThemeLoanMemory(private val prefs: PrefsStore) {
    /** The theme of the last loan the server reported, or null. */
    val lentThemeId: String? get() = prefs.getString(KEY)

    /**
     * The server's word on the loan: [loanThemeId] is the theme it lends now, or null for no
     * loan. Returns the theme whose loan just ended (to check against the selection), or null
     * when nothing ended.
     */
    fun update(loanThemeId: String?): String? {
        val previous = lentThemeId
        if (previous == loanThemeId) return null
        prefs.putString(KEY, loanThemeId)
        return previous
    }

    private companion object {
        const val KEY = "dailyStreakLentTheme"
    }
}
