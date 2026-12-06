package com.handstrudel.push

import android.util.Log
import com.handstrudel.app.PrefsStore
import com.handstrudel.social.data.PostgrestException
import com.handstrudel.social.data.SupabaseRest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/** Where this device's push token comes from (FCM in the app, a fake in tests). */
fun interface PushTokenSource {
    /** The current registration token. Throws when there is none (no Play services, no network). */
    suspend fun token(): String
}

/** The two server calls push registration makes (iOS `PushManager.upload` and `signingOut`). */
interface PushBackend {
    suspend fun register(token: String)
    suspend fun delete(token: String)
}

/** What the registrar needs from Android: whether notifications show, and the permission prompt. */
interface PushSystem {
    /** Notifications from the app can be shown right now (permission, app switch and channel). */
    fun notificationsEnabled(): Boolean

    /** Android 13+: showing notifications needs the `POST_NOTIFICATIONS` runtime permission. */
    val needsRuntimePermission: Boolean

    /** Asks for the permission and reports what came of it, exactly once. */
    fun requestPermission(onResult: (PushPermissionAnswer) -> Unit)

    /** The app is what the user is looking at, so a system prompt requested now would be seen. */
    fun appOnScreen(): Boolean
}

/** What came of asking for the notification permission. */
enum class PushPermissionAnswer {
    GRANTED,

    /** The system said no: the user's answer, or its own refusal after "don't ask again". */
    DENIED,

    /** The system prompt could not be shown, so nobody was asked. */
    NOT_SHOWN;

    companion object {
        /**
         * Runs [request] (the navigator's `requestPermission`, which only reports yes or no) and
         * tells its three outcomes apart.
         *
         * The navigator says no *before it returns* exactly when it could not ask: no activity
         * is attached, or a dialog for another permission is open. An answer to the prompt
         * always arrives later, through the activity result; that includes the system refusing
         * without a dialog once the user has declined for good, which is a real "no".
         */
        fun request(request: (onResult: (granted: Boolean) -> Unit) -> Unit, onResult: (PushPermissionAnswer) -> Unit) {
            var returned = false
            request { granted ->
                onResult(
                    when {
                        granted -> GRANTED
                        returned -> DENIED
                        else -> NOT_SHOWN
                    },
                )
            }
            returned = true
        }
    }
}

/** iOS `UNAuthorizationStatus`, reduced to what the settings sheet shows. */
enum class PushAuthorization {
    /** Android 13+ and we have not shown the system prompt yet: offer "Turn on notifications". */
    NOT_ASKED,
    /** Off: the prompt was answered no, or notifications are switched off in system settings. */
    DENIED,
    ON,
}

/** `register_device_token` and the owner's delete on `device_tokens`, as the signed-in account. */
class SupabasePushBackend(private val rest: SupabaseRest) : PushBackend {
    override suspend fun register(token: String) {
        rest.rpc("register_device_token", registerParams(token))
    }

    override suspend fun delete(token: String) {
        rest.from("device_tokens").delete().eq("token", token).execute()
    }

    companion object {
        /** FCM has no sandbox, so the environment is always `production`. */
        fun registerParams(token: String) = buildJsonObject {
            put("p_token", token)
            put("p_environment", "production")
            put("p_platform", "android")
        }
    }
}

/**
 * Owns the push permission and this device's FCM token (iOS `PushManager`, seam S6).
 *
 * The token is registered for the signed-in account whenever notifications are enabled: at
 * sign-in, at every launch with a restored session, after the permission is granted and when
 * FCM replaces the token. Signing out removes it from the server first, so the next account on
 * the device gets no pushes meant for the previous one.
 *
 * The system prompt is shown once, [ASK_DELAY_MS] after a moment that shows why pushes are
 * useful (a first post, a follow), never at launch.
 *
 * [flags] holds what belongs to this install only ([ASKED_KEY], [REGISTERED_TOKEN_KEY]); the app
 * gives it a store that is not part of the phone's backup ([PushInstallState]).
 */
class FcmPushRegistrar(
    private val tokens: PushTokenSource,
    private val backend: PushBackend,
    private val flags: PrefsStore,
    private val system: PushSystem,
    private val scope: CoroutineScope,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : PushRegistrar {
    private val lock = Any()
    private val registering = Mutex()
    private var signedInUser: UUID? = null
    private var token: String? = null
    private var uploaded: Pair<String, UUID>? = null
    /** A milestone prompt is on its way or on screen; a second milestone must not add another. */
    private var milestoneAsking = false

    private val _authorization = MutableStateFlow(currentAuthorization())
    /** For the settings sheet. Refreshed by [refreshAuthorization] and after every prompt. */
    val authorization: StateFlow<PushAuthorization> = _authorization

    // ---- account ------------------------------------------------------------------------

    /** Called on every session change, so a repeat of the same account does nothing. */
    override fun accountChanged(userId: UUID?) {
        synchronized(lock) {
            if (userId == signedInUser) return
            signedInUser = userId
            if (userId == null) uploaded = null
        }
        if (userId != null) refreshAuthorization()
    }

    /** Removes this device's token before signing out, while the session can still delete it. */
    override suspend fun signingOut() {
        // The token registered by an earlier launch is remembered, in case this launch has not
        // fetched it (notifications were switched off since).
        val (known, user) = synchronized(lock) { (token ?: flags.getString(REGISTERED_TOKEN_KEY)) to signedInUser }
        try {
            if (known != null && user != null) backend.delete(known)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Like iOS (`try?`): sign-out goes on. A token that stays is moved to the next
            // account that registers on this device, or removed when FCM reports it gone.
        } finally {
            synchronized(lock) {
                uploaded = null
                token = null
            }
            flags.putString(REGISTERED_TOKEN_KEY, null)
        }
    }

    // ---- permission ---------------------------------------------------------------------

    /** Asks once, after a first post or a follow. Signed in only, and never asked before. */
    override fun askAfterMilestone() {
        synchronized(lock) {
            if (signedInUser == null || milestoneAsking || asked()) return
            milestoneAsking = true
        }
        scope.launch {
            // Let the composer or follow animation finish before the system dialog appears.
            pause(ASK_DELAY_MS)
            val done = { synchronized(lock) { milestoneAsking = false } }
            // The player left the app during the wait. Android does not put a dialog over
            // another app; a request made now can come back as a "no" nobody gave, and that
            // would use up the one prompt. Nothing is asked, and the next milestone asks.
            if (system.needsRuntimePermission && !system.appOnScreen()) return@launch done()
            ask(done)
        }
    }

    /** The settings sheet's "Turn on notifications" (iOS `requestPermission`). */
    fun requestPermission() = ask()

    /** Re-reads the system state (the sheet appearing, the app returning from Settings) and registers if it is on. */
    fun refreshAuthorization() {
        _authorization.value = currentAuthorization()
        scope.launch { register() }
    }

    private fun ask(onDone: () -> Unit = {}) {
        // Android 12 and lower have no prompt: notifications are simply on. Nobody was asked,
        // so the flag stays unset and the prompt is still to come after an upgrade to Android 13.
        if (!system.needsRuntimePermission) {
            onDone()
            return refreshAuthorization()
        }
        system.requestPermission { answer ->
            // Like iOS, which sets the flag right before the real prompt: only an answer uses
            // up the one prompt. When it could not be shown (no activity, a dialog for another
            // permission open) the next milestone asks again and the sheet keeps its button.
            if (answer != PushPermissionAnswer.NOT_SHOWN) flags.putString(ASKED_KEY, "true")
            onDone()
            refreshAuthorization()
        }
    }

    private fun asked(): Boolean = flags.getString(ASKED_KEY).toBoolean()

    private fun currentAuthorization(): PushAuthorization = authorization(
        enabled = system.notificationsEnabled(),
        needsRuntimePermission = system.needsRuntimePermission,
        asked = asked(),
    )

    // ---- token --------------------------------------------------------------------------

    /** `FirebaseMessagingService.onNewToken`: register again when signed in. */
    fun tokenRefreshed(newToken: String) {
        synchronized(lock) { token = newToken }
        scope.launch { register() }
    }

    /** iOS `upload`: only signed in, only with notifications on, and once per token and account. */
    private suspend fun register() = registering.withLock {
        val user = synchronized(lock) { signedInUser } ?: return@withLock
        if (!system.notificationsEnabled()) return@withLock
        try {
            val current = synchronized(lock) { token } ?: tokens.token().also { synchronized(lock) { token = it } }
            if (synchronized(lock) { uploaded } == current to user) return@withLock
            backend.register(current)
            synchronized(lock) { if (signedInUser == user) uploaded = current to user }
            flags.putString(REGISTERED_TOKEN_KEY, current)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // No token or no network: the next launch, prompt or token refresh tries again. So
            // does a backend without the Android push migration, which has no
            // `register_device_token(…, p_platform)` yet (PostgREST answers PGRST202).
            Log.i(TAG, "token registration failed (${failureName(e)}): the next launch tries again")
        }
    }

    companion object {
        private const val TAG = "Push"

        /** For the log: PostgREST's error code when there is one, never its message or the token. */
        internal fun failureName(e: Exception): String =
            (e as? PostgrestException)?.let { "PostgREST ${it.code ?: it.status}" } ?: e.javaClass.simpleName

        /** iOS `PushManager.askedKey`: the system prompt was answered on this install. */
        const val ASKED_KEY = "pushPermissionAsked"
        /** The token last registered for an account from this install (Android only). */
        const val REGISTERED_TOKEN_KEY = "pushRegisteredToken"
        const val ASK_DELAY_MS = 800L

        fun authorization(enabled: Boolean, needsRuntimePermission: Boolean, asked: Boolean): PushAuthorization = when {
            enabled -> PushAuthorization.ON
            needsRuntimePermission && !asked -> PushAuthorization.NOT_ASKED
            else -> PushAuthorization.DENIED
        }
    }
}
