package com.handstrudel.social.daily

import com.handstrudel.app.PrefsStore
import com.handstrudel.capture.PostEvents
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.data.SupabaseRest
import com.handstrudel.store.StreakThemeLoan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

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

    /**
     * A refresh that arrived during a load and runs when that load ends: one for another account,
     * or one for the same account that a load already on its way cannot answer
     * ([refreshAfterPost]).
     */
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
    suspend fun refresh(viewer: UUID? = null, maxAgeSeconds: Double = 0.0) =
        doRefresh(viewer, maxAgeSeconds, afterPost = false)

    /**
     * The signed-in account is now [viewer], or nobody (iOS `ContentView`'s
     * `.task(id: auth.userId)`): forget the streak of a player who signed out, then load for
     * [viewer] unless that was done in the last [ACCOUNT_MAX_AGE_SECONDS].
     *
     * Android restores the saved session after launch. Until it has ([sessionRestored]), a null
     * [viewer] is not "signed out" yet: nothing is forgotten, and nothing is loaded for nobody
     * (a load for nobody would say "no streak, no loan" about a player who is signed in).
     */
    suspend fun accountChanged(viewer: UUID?, sessionRestored: Boolean) {
        if (!sessionRestored) return
        if (viewer == null) clear()
        refresh(viewer = viewer, maxAgeSeconds = ACCOUNT_MAX_AGE_SECONDS)
    }

    /**
     * [viewer] just published a post, which may be today's take, so the server's answer changed
     * a moment ago. Always reloads; and when a load is already on its way, loads once more after
     * it, because that one may have been answered before the take was counted. (iOS has no such
     * call: there the card reloads when the player comes back to it.)
     */
    suspend fun refreshAfterPost(viewer: UUID?) = doRefresh(viewer, maxAgeSeconds = 0.0, afterPost = true)

    private suspend fun doRefresh(viewer: UUID?, maxAgeSeconds: Double, afterPost: Boolean) {
        if (maxAgeSeconds > 0 && _payload.value != null && !isStale && loadedViewer == viewer &&
            (elapsedMs() - fetchedAtElapsedMs) / 1000.0 < maxAgeSeconds
        ) return
        if (_isLoading.value) {
            waiting = when {
                viewer != loadingViewer || afterPost -> Waiting(viewer)
                // Back on the account the load is for: only its own follow-up stays queued.
                else -> waiting?.takeIf { it.viewer == viewer }
            }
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

    /** True when a refresh for another account is waiting: this load was made for the wrong one. */
    private fun isSuperseded(viewer: UUID?): Boolean = waiting.let { it != null && it.viewer != viewer }

    private suspend fun loadOnce(viewer: UUID?) {
        val next = try {
            load()
        } catch (_: Exception) {
            if (!isSuperseded(viewer)) _loadFailed.value = true
            return
        }
        if (isSuperseded(viewer)) return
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

    companion object {
        /** iOS `refresh(viewer: auth.userId, maxAge: 30)`. */
        const val ACCOUNT_MAX_AGE_SECONDS = 30.0
    }
}

/**
 * Reads the streak again after each published post, on this scope: the post may be today's take,
 * and the server has counted it by then. [viewer] is the signed-in account at that moment.
 *
 * Each post gets its own call, so one published while a load is on its way queues the follow-up
 * load ([DailySoundStore.refreshAfterPost]) instead of waiting behind it. The comparison of the
 * two loads is what reports `daily_take_posted` and `streak_extended`.
 */
fun CoroutineScope.refreshDailyAfterPosts(posts: Flow<PostEvents.Published>, daily: DailySoundStore, viewer: () -> UUID?): Job =
    launch { posts.collect { launch { daily.refreshAfterPost(viewer()) } } }

/**
 * Remembers, across launches, which hand theme the streak loan is lending and until when, so
 * the app notices a loan that ended while it was closed. (iOS does not need this: it starts
 * every launch on the first theme. Android keeps the selection and learns what is owned after
 * launch, so it has to know that the theme was on loan.)
 *
 * Nothing is ever unlocked on this memory's word: the loan itself is the server's, timed on the
 * uptime clock. The memory can only end a loan.
 */
class StreakThemeLoanMemory(private val prefs: PrefsStore) {
    /** The theme of the last loan the server reported, or null. */
    val lentThemeId: String? get() = prefs.getString(KEY)

    /**
     * When that loan runs out on the device's own date and time (epoch milliseconds). Null when
     * there is no loan, or when its end was not saved with it.
     */
    val lentUntilMs: Long? get() = prefs.getString(UNTIL_KEY)?.toLongOrNull()

    /**
     * The server's word on the loan: [loanThemeId] is the theme it lends now, or null for no
     * loan, and [untilMs] is when that loan runs out on the device's own date and time. Returns
     * the theme whose loan just ended (to check against the selection), or null when nothing
     * ended.
     */
    fun update(loanThemeId: String?, untilMs: Long? = null): String? {
        val previous = lentThemeId
        if (previous != loanThemeId) {
            prefs.putString(KEY, loanThemeId)
            prefs.putString(UNTIL_KEY, untilMs?.takeIf { loanThemeId != null }?.toString())
            return previous
        }
        // The same loan as before. Its end is worked out again at every load and moves by the
        // length of a request, so it is only saved again when it really changed.
        val saved = lentUntilMs
        if (loanThemeId != null && untilMs != null && (saved == null || abs(untilMs - saved) > UNTIL_TOLERANCE_MS)) {
            prefs.putString(UNTIL_KEY, untilMs.toString())
        }
        return null
    }

    private companion object {
        const val KEY = "dailyStreakLentTheme"
        const val UNTIL_KEY = "dailyStreakLentThemeUntil"
        const val UNTIL_TOLERANCE_MS = 60_000L
    }
}
