package com.handstrudel.aisong

import com.handstrudel.app.PrefsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** The one visibility rule of docs/ai-songs.md 2.2, as pure functions. */
object AISongVisibility {
    /** Create entry points: only after an answer that said `available`. */
    fun canCreate(status: AISongStatus?): Boolean = status != null && status.available

    /**
     * Library entry points: the answer's `library`, or, while there is no answer yet, what the
     * device remembers for this account.
     */
    fun showsLibrary(status: AISongStatus?, remembered: Boolean?): Boolean =
        if (status != null) status.library else remembered == true
}

/**
 * The process-wide AI songs holder (iOS `AISongCenter.shared`, docs/ai-songs.md 2.2 and 2.3).
 * Holds the last **successful** answer of `ai_song_status` for the current account, the
 * remembered library flag, and the requests the root host turns into screens (the library, a
 * link that waits for an answer). Nothing about a job is stored here or on the device (D9).
 *
 * Confined to the main thread like the rest of the social layer: [scope] runs on it and so do
 * all callers. Created by `AISongLaunch` only when social is configured; null otherwise, and
 * then every entry point renders nothing.
 */
class AISongCenter(
    val service: AISongService,
    private val prefs: PrefsStore,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val retryDelaysMillis: List<Long> = listOf(2_000, 5_000, 15_000),
) {
    private val _status = MutableStateFlow<AISongStatus?>(null)
    /** Null until a call succeeds; reset when the account changes. */
    val status: StateFlow<AISongStatus?> = _status

    private val _remembered = MutableStateFlow<Boolean?>(null)
    /** `aiSongs.library.<account id>` for the current account, or null. */
    val rememberedLibrary: StateFlow<Boolean?> = _remembered

    private val _accountId = MutableStateFlow<UUID?>(null)
    val accountId: StateFlow<UUID?> = _accountId

    /**
     * True while the root host should show the library: set by [openLibrary], cleared by
     * [libraryClosed]. Kept here, not in the host, so a host composed again (activity recreated
     * after a font-size or locale change) shows the library only if it is still open.
     */
    private val _libraryOpen = MutableStateFlow(false)
    val libraryOpen: StateFlow<Boolean> = _libraryOpen

    /** An alert the root host shows ("AI songs" title). */
    private val _alert = MutableStateFlow<String?>(null)
    val alert: StateFlow<String?> = _alert

    /** True while the app is in the foreground; failed refreshes are retried only then. */
    @Volatile var isForeground: Boolean = true

    private var accountKnown = false
    private var retryJob: Job? = null
    private var lastEditorRefresh: Long? = null
    private var answerWaiters = mutableListOf<CompletableDeferred<Unit>>()

    /** The account is known (at launch) or changed: reset, then refresh. */
    fun accountChanged(id: UUID?) {
        if (accountKnown && id == _accountId.value) return
        accountKnown = true
        _accountId.value = id
        _status.value = null
        _remembered.value = id?.let { prefs.getString(libraryKey(it)) }?.let { it == "true" }
        lastEditorRefresh = null
        refreshInBackground()
    }

    /**
     * One call of `ai_song_status`. A success replaces [status] (if the account did not change
     * meanwhile) and is returned; a failure keeps the previous answer and returns null.
     */
    suspend fun refresh(): AISongStatus? {
        val account = _accountId.value
        val answer = try {
            service.status()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (answer == null || account != _accountId.value) return null
        // An answer for a different sign-in state than the one we hold belongs to a moment
        // where the session was changing: keep it only when it agrees with the account.
        if (answer.signedIn != (account != null)) return null
        _status.value = answer
        if (account != null) {
            prefs.putString(libraryKey(account), answer.library.toString())
            _remembered.value = answer.library
        }
        val waiters = answerWaiters
        answerWaiters = mutableListOf()
        waiters.forEach { it.complete(Unit) }
        return answer
    }

    /**
     * A refresh trigger (2.2): foreground, account change, after a change the player made, or
     * `AI_SONG_UNAVAILABLE`. While in the foreground, a failure is retried after 2, 5 and 15 s.
     */
    fun refreshInBackground() {
        retryJob?.cancel()
        retryJob = scope.launch {
            if (refresh() != null) return@launch
            for (wait in retryDelaysMillis) {
                if (!isForeground) return@launch
                delay(wait)
                if (!isForeground) return@launch
                if (refresh() != null) return@launch
            }
        }
    }

    /** The draft editor opened: refresh, at most once per 60 s. */
    fun editorOpened() {
        val now = clock()
        val last = lastEditorRefresh
        if (last != null && now - last < EDITOR_REFRESH_MILLIS) return
        lastEditorRefresh = now
        refreshInBackground()
    }

    /**
     * What the draft editor latches when it appears (2.2 "No pop-in while editing"): it keeps
     * this answer until it closes, whatever later refreshes say.
     */
    fun latchCreateRule(): Boolean = AISongVisibility.canCreate(_status.value)

    fun foregroundReturned() {
        isForeground = true
        refreshInBackground()
    }

    fun openLibrary() {
        _libraryOpen.value = true
    }

    /** The library was closed (Done, Back). */
    fun libraryClosed() {
        _libraryOpen.value = false
    }

    fun dismissAlert() {
        _alert.value = null
    }

    fun showAlert(text: String) {
        _alert.value = text
    }

    /**
     * The push link `handstrudel://ai-songs` (2.3): open the library. With no answer yet, wait up
     * to 8 s for one; if it then says the library rule does not hold, do nothing; if no answer
     * came, show "Couldn't load your AI songs…".
     */
    fun openFromLink() {
        scope.launch {
            if (_status.value == null) {
                val waiter = CompletableDeferred<Unit>()
                answerWaiters += waiter
                refreshInBackground()
                withTimeoutOrNull(LINK_WAIT_MILLIS) { waiter.await() }
            }
            val status = _status.value
            when {
                status == null -> _alert.value = AISongText.LINK_LOAD_FAILED
                AISongVisibility.showsLibrary(status, _remembered.value) -> openLibrary()
                else -> Unit
            }
        }
    }

    companion object {
        const val EDITOR_REFRESH_MILLIS = 60_000L
        const val LINK_WAIT_MILLIS = 8_000L

        fun libraryKey(accountId: UUID): String = "aiSongs.library.${accountId.wire()}"
    }
}
