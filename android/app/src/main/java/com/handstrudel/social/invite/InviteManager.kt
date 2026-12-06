package com.handstrudel.social.invite

import com.handstrudel.app.Funnel
import com.handstrudel.app.PrefsStore
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.data.SupabaseRest
import com.handstrudel.social.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID

/**
 * iOS `InviteManager` (`Social/InviteRewards.swift`): invite links, redemption, the intro
 * tracker and reward celebrations (1.0.2 #113). Owner: growth.
 *
 * One per process, built by `GrowthServices` when social is configured. Like the iOS class
 * (`@MainActor`) it is confined to one thread: [scope] and every caller run on the main
 * dispatcher. Network failures never throw out of here; they leave the state as it was.
 *
 * [refreshStore] picks up a new entitlement right after a reward landed (iOS invalidates
 * RevenueCat's customer-info cache); [onRedeemed] is the funnel's `invite_code_redeemed`.
 */
class InviteManager(
    private val rest: SupabaseRest,
    private val prefs: PrefsStore,
    private val scope: CoroutineScope,
    private val refreshStore: suspend () -> Unit = {},
    private val onRedeemed: () -> Unit = { Funnel.inviteCodeRedeemed() },
    private val publishDelayMillis: Long = 2_000,
) {
    private val _summary = MutableStateFlow<InviteSummary?>(null)
    val summary: StateFlow<InviteSummary?> = _summary
    private val _intros = MutableStateFlow<List<IntroPerson>>(emptyList())
    val intros: StateFlow<List<IntroPerson>> = _intros
    private val _stats = MutableStateFlow<IntroStats?>(null)
    val stats: StateFlow<IntroStats?> = _stats
    private val _introducer = MutableStateFlow<Introducer?>(null)
    val introducer: StateFlow<Introducer?> = _introducer

    /** A code from an invite link, kept until it's used at sign-up (or rejected). */
    private val _pendingCode = MutableStateFlow(prefs.getString(PENDING_KEY))
    val pendingCode: StateFlow<String?> = _pendingCode

    /** The reward to celebrate; the root host shows the sheet. */
    private val _celebration = MutableStateFlow<InviteCelebration?>(null)
    val celebration: StateFlow<InviteCelebration?> = _celebration

    /** Text for the "Invite" alert; the root host clears it with [dismissNotice]. */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice

    private var accountId: UUID? = null

    /**
     * A link and an account change can both ask for the saved code to be redeemed (iOS has the
     * same two callers). They take turns, so the code is sent once: see [redeemPending].
     */
    private val redeemingPending = Mutex()

    /**
     * The answer the sign-up form already had accepted, with the account it was for: see
     * [redeemAtSignUp]. Kept in memory only.
     */
    private var acceptedAtSignUp: Pair<UUID?, String>? = null

    /** Captures an invite code from a link. Returns true if the link was only an invite. */
    fun capture(url: String, signedInAndReady: Boolean): Boolean = capture(url) { signedInAndReady }

    /**
     * [capture] for a link that can arrive before the account is known. A link that starts the
     * app is handled before the saved session is restored, when a signed-in account still reads
     * as signed out; saying "create an account" to it then would be wrong. So the code is kept
     * at once, and what happens to it (and what is said) waits for [signedInAndReady], which
     * answers once the account is known.
     */
    fun capture(url: String, signedInAndReady: suspend () -> Boolean): Boolean {
        val parsed = InviteCode.parse(url) ?: return false
        setPending(parsed.code)
        scope.launch {
            if (signedInAndReady()) {
                redeemPending()
            } else if (parsed.isInviteOnly && _pendingCode.value == parsed.code) {
                // Still the code this link brought: nothing newer replaced it while waiting.
                _notice.value = InviteText.savedNotice(parsed.code)
            }
        }
        return parsed.isInviteOnly
    }

    fun setPending(code: String?) {
        _pendingCode.value = code
        prefs.putString(PENDING_KEY, code)
    }

    fun dismissNotice() {
        _notice.value = null
    }

    /** The account changed or finished setup. */
    suspend fun accountChanged(id: UUID?, ready: Boolean) {
        if (id != accountId) {
            accountId = id
            _summary.value = null
            _intros.value = emptyList()
            _stats.value = null
            _introducer.value = null
            _celebration.value = null
            acceptedAtSignUp = null
        }
        if (id == null || !ready) return
        redeemPending()
        loadSummary()
        refreshRewards()
    }

    /**
     * An existing, set-up account opened an invite link: try it, and say what happened.
     *
     * One at a time. A link that opens a new screen in a signed-in app gets here twice, from
     * [capture] and from [accountChanged], and the code stays saved until the server answers.
     * Sent twice, the second answer is `already_redeemed`, which would replace "You're in" with
     * "You've already used an invite code." The second caller waits instead, and then finds
     * the code used (or, after a failed request, tries it once more).
     */
    private suspend fun redeemPending() = redeemingPending.withLock {
        val code = _pendingCode.value ?: return@withLock
        _notice.value = when (val outcome = redeem(code)) {
            is InviteRedeemOutcome.Accepted -> InviteText.acceptedMessage(outcome.inviter, outcome.inviterRewarded)
            is InviteRedeemOutcome.Rejected -> outcome.message
        }
    }

    suspend fun redeem(code: String): InviteRedeemOutcome {
        val normalized = InviteCode.normalize(code)
            ?: return InviteRedeemOutcome.Rejected(InviteRedeemOutcome.message("not_found"))
        return redeem(code = normalized, introducer = null)
    }

    /** An in-person intro: the new person picked who introduced them by @username. */
    suspend fun redeem(introducer: UUID): InviteRedeemOutcome = redeem(code = null, introducer = introducer)

    @Serializable
    private data class RedeemResult(
        val ok: Boolean,
        val reason: String? = null,
        val inviter: String? = null,
        @SerialName("inviter_rewarded") val inviterRewarded: Boolean? = null,
    )

    private suspend fun redeem(code: String?, introducer: UUID?): InviteRedeemOutcome {
        // Only the argument in use is sent (both default to null on the server).
        val params = buildJsonObject {
            if (code != null) put("invite_code", code)
            if (introducer != null) put("introducer", introducer.lower())
        }
        val result = attempt { RestJson.decodeFromString<RedeemResult>(rest.rpc("redeem_invite_code", params)) }
            ?: return InviteRedeemOutcome.Rejected(InviteRedeemOutcome.REQUEST_FAILED)
        setPending(null)
        if (!result.ok) return InviteRedeemOutcome.Rejected(InviteRedeemOutcome.message(result.reason))
        onRedeemed()
        return InviteRedeemOutcome.Accepted(result.inviter, result.inviterRewarded ?: true)
    }

    /**
     * iOS `ProfileSetupView.finish()`: records who introduced this account (if anyone) before
     * the profile is saved, since saving closes the sign-up screen. The intro counts now; the
     * reward waits for the first screened post.
     *
     * Returns null when sign-up can go on (accepted, or nothing was entered), or the text to
     * show under the entry when the answer was rejected.
     *
     * Saving the profile can fail after the answer was accepted (the username is taken, the
     * network dropped), and the form then sends the same answer again. The server would call
     * that `already_redeemed` and the form would ask to clear an answer that is on record, so
     * an answer this account already had accepted is not sent twice. (iOS sends it again.)
     */
    suspend fun redeemAtSignUp(code: String, introducer: IntroducerCandidate?): String? {
        val answer = signUpAnswer(code, introducer)
        if (answer == null) {
            setPending(null)
            return null
        }
        val asked = accountId to answer
        if (asked == acceptedAtSignUp) return null
        return when (val outcome = if (introducer != null) redeem(introducer.id) else redeem(code)) {
            is InviteRedeemOutcome.Accepted -> {
                acceptedAtSignUp = asked
                null
            }
            is InviteRedeemOutcome.Rejected -> outcome.message + InviteText.REJECTION_SUFFIX
        }
    }

    /** Creators whose @username starts with [prefix], for picking who introduced you. */
    suspend fun searchIntroducers(prefix: String): List<IntroducerCandidate> {
        val query = introducerQuery(prefix) ?: return emptyList()
        return attempt {
            rest.from("profiles")
                .select("id, username, display_name, avatar_key")
                .ilike("username", "$query%")
                .neq("id", accountId?.lower() ?: "")
                .order("username", ascending = true)
                .limit(8)
                .decodeList<IntroducerCandidate>()
        } ?: emptyList()
    }

    suspend fun loadSummary() {
        val id = accountId
        val rows = attempt { RestJson.decodeFromString<List<InviteSummary>>(rest.rpc("my_invite", NO_PARAMS)) }
        val row = rows?.firstOrNull()
        if (id != accountId || row == null) return
        _summary.value = row
        loadIntros()
    }

    /** Your intro list and badge, plus who introduced you. Only you can see these lists. */
    suspend fun loadIntros() {
        val id = accountId ?: return
        coroutineScope {
            val people = async { attempt { RestJson.decodeFromString<List<IntroPerson>>(rest.rpc("my_intros", NO_PARAMS)) } }
            val mine = async { introStats(rest, id) }
            val by = async { attempt { RestJson.decodeFromString<List<Introducer>>(rest.rpc("my_introducer", NO_PARAMS)) } }
            val p = people.await()
            val s = mine.await()
            val b = by.await()
            if (id != accountId) return@coroutineScope
            if (p != null) _intros.value = p
            if (s != null) _stats.value = s
            if (b != null) _introducer.value = b.firstOrNull()
        }
    }

    /** Asks the server to grant anything queued for this account, then shows rewards that landed. */
    suspend fun refreshRewards() {
        val id = accountId ?: return
        if (_celebration.value == null) {
            attempt { rest.function("grant-invite-rewards") }
            val rows = attempt {
                RestJson.decodeFromString<List<InviteCelebration>>(rest.rpc("unseen_invite_rewards", NO_PARAMS))
            }
            val first = rows?.firstOrNull()
            if (id == accountId && first != null) {
                // Pick up the new entitlement now instead of waiting for the store's cache to expire.
                attempt { refreshStore() }
                // The account can change while the store refreshes: never show another account's reward.
                if (id == accountId) _celebration.value = first
            }
        }
        // Friends can join at any time, so the tally is refreshed whenever rewards are.
        if (id == accountId) loadSummary()
    }

    /**
     * The reward sheet was closed without "Start playing" (iOS: the sheet's binding sets
     * `celebration = nil`). The reward is not marked seen, so a later refresh shows it once more.
     */
    fun dismissCelebration() {
        _celebration.value = null
    }

    fun finishCelebration(shown: InviteCelebration) {
        if (_celebration.value?.id == shown.id) _celebration.value = null
        scope.launch {
            val params = JsonObject(mapOf("grant_ids" to JsonArray(listOf(JsonPrimitive(shown.id.lower())))))
            attempt { rest.rpc("mark_invite_rewards_seen", params) }
            refreshRewards()
        }
    }

    /** Your own posts' links carry your invite code; anyone else's is the plain watch link. */
    fun shareUrl(video: Video): String {
        val summary = _summary.value
        if (summary == null || accountId != video.userId || summary.reachedLimit) return video.watchUrl
        return InviteCode.watchUrl(video, summary.code)
    }

    /** A post was confirmed published: if it was an invited friend's first take, the reward follows. */
    fun postPublished() {
        scope.launch {
            delay(publishDelayMillis)
            refreshRewards()
        }
    }

    companion object {
        /** Same key as iOS `UserDefaults` (`InviteManager.pendingKey`). */
        const val PENDING_KEY = "invite.pendingCode"

        private val NO_PARAMS = JsonObject(emptyMap())

        /**
         * What the sign-up form answers "Who introduced you?" with, in one comparable value: the
         * picked @username wins over a typed code; null when nothing was entered.
         */
        private fun signUpAnswer(code: String, introducer: IntroducerCandidate?): String? = when {
            introducer != null -> "introducer:${introducer.id.lower()}"
            code.isNotEmpty() -> "code:${InviteCode.normalize(code) ?: code}"
            else -> null
        }

        /** The `ilike` prefix for an @username search, or null when fewer than 2 usable characters. */
        fun introducerQuery(prefix: String): String? {
            val query = prefix.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() || it == '_' }
            return query.takeIf { it.length >= 2 }
        }

        /** `intro_stats(profile_id)`: a profile's public intro count and badge; null when it didn't load. */
        suspend fun introStats(rest: SupabaseRest, profileId: UUID): IntroStats? = attempt {
            val params = buildJsonObject { put("profile_id", profileId.lower()) }
            RestJson.decodeFromString<List<IntroStats>>(rest.rpc("intro_stats", params)).firstOrNull()
        }

        private fun UUID.lower(): String = toString().lowercase(Locale.ROOT)

        /** iOS `try?`, except that cancellation still propagates. */
        private suspend fun <T> attempt(block: suspend () -> T): T? = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}
