package com.handstrudel.push

import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.social.fakeRest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

/** iOS `PushManager` rules on Android, with a fake token source, transport, system and clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class FcmPushRegistrarTest {
    private val alice = UUID.fromString("a7000000-0000-0000-0000-000000000001")
    private val bob = UUID.fromString("a7000000-0000-0000-0000-000000000002")

    private class Tokens(var value: String? = "fcm-token-1") : PushTokenSource {
        var fetches = 0
        override suspend fun token(): String {
            fetches++
            return value ?: throw IllegalStateException("no token")
        }
    }

    private class Backend : PushBackend {
        val calls = mutableListOf<String>()
        var failing = false
        override suspend fun register(token: String) {
            calls += "register $token"
            if (failing) throw IOException("offline")
        }
        override suspend fun delete(token: String) {
            calls += "delete $token"
            if (failing) throw IOException("offline")
        }
    }

    private class Device(var enabled: Boolean = true, override val needsRuntimePermission: Boolean = true) : PushSystem {
        var prompts = 0
        var answer = true
        override fun notificationsEnabled() = enabled
        override fun requestPermission(onResult: (granted: Boolean) -> Unit) {
            prompts++
            if (answer) enabled = true
            onResult(answer)
        }
    }

    private val tokens = Tokens()
    private val backend = Backend()
    private val flags = InMemoryPrefsStore()

    private fun TestScope.registrar(system: Device) = FcmPushRegistrar(
        tokens = tokens, backend = backend, flags = flags, system = system,
        scope = CoroutineScope(StandardTestDispatcher(testScheduler)), pause = { delay(it) },
    )

    // ---- registration -------------------------------------------------------------------

    @Test fun registersOnSignInWhenNotificationsAreEnabled() = runTest {
        val push = registrar(Device(enabled = true))
        push.accountChanged(alice)
        advanceUntilIdle()
        assertEquals(listOf("register fcm-token-1"), backend.calls)
        assertEquals("fcm-token-1", flags.getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))
        assertEquals(PushAuthorization.ON, push.authorization.value)
    }

    @Test fun theSameAccountAgainDoesNothing() = runTest {
        // AuthManager reports every session change, token refreshes included.
        val push = registrar(Device(enabled = true))
        repeat(3) { push.accountChanged(alice) }
        advanceUntilIdle()
        push.refreshAuthorization()
        advanceUntilIdle()
        assertEquals(listOf("register fcm-token-1"), backend.calls)
        assertEquals(1, tokens.fetches)
    }

    @Test fun nothingHappensWhileNotificationsAreOff() = runTest {
        val system = Device(enabled = false)
        val push = registrar(system)
        push.accountChanged(alice)
        advanceUntilIdle()
        assertTrue(backend.calls.isEmpty())
        assertEquals("no token is even requested", 0, tokens.fetches)
        assertEquals(0, system.prompts)
        assertEquals(PushAuthorization.NOT_ASKED, push.authorization.value)
    }

    @Test fun nothingHappensWhileSignedOut() = runTest {
        val system = Device(enabled = true)
        val push = registrar(system)
        push.accountChanged(null)
        push.refreshAuthorization()
        push.tokenRefreshed("fcm-token-2")
        push.askAfterMilestone()
        advanceUntilIdle()
        assertTrue(backend.calls.isEmpty())
        assertEquals(0, tokens.fetches)
        assertEquals(0, system.prompts)
        assertNull(flags.getString(FcmPushRegistrar.ASKED_KEY))
    }

    @Test fun aFailedRegistrationIsTriedAgain() = runTest {
        val push = registrar(Device(enabled = true))
        backend.failing = true
        push.accountChanged(alice)
        advanceUntilIdle()
        assertNull(flags.getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))
        backend.failing = false
        push.refreshAuthorization() // the settings sheet, or the next launch
        advanceUntilIdle()
        assertEquals(listOf("register fcm-token-1", "register fcm-token-1"), backend.calls)
    }

    @Test fun aMissingTokenIsNotAnError() = runTest {
        tokens.value = null // no Play services, or Firebase not initialised
        val push = registrar(Device(enabled = true))
        push.accountChanged(alice)
        advanceUntilIdle()
        assertTrue(backend.calls.isEmpty())
        tokens.value = "fcm-token-1"
        push.refreshAuthorization()
        advanceUntilIdle()
        assertEquals(listOf("register fcm-token-1"), backend.calls)
    }

    @Test fun aRefreshedTokenIsRegisteredAgain() = runTest {
        val push = registrar(Device(enabled = true))
        push.accountChanged(alice)
        advanceUntilIdle()
        push.tokenRefreshed("fcm-token-2")
        advanceUntilIdle()
        assertEquals(listOf("register fcm-token-1", "register fcm-token-2"), backend.calls)
        assertEquals("fcm-token-2", flags.getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))
    }

    @Test fun switchingAccountsMovesTheToken() = runTest {
        val push = registrar(Device(enabled = true))
        push.accountChanged(alice)
        advanceUntilIdle()
        push.accountChanged(bob) // a different account without a sign-out in between
        advanceUntilIdle()
        assertEquals(listOf("register fcm-token-1", "register fcm-token-1"), backend.calls)
    }

    // ---- the prompt ---------------------------------------------------------------------

    @Test fun asksOnceEightHundredMillisecondsAfterTheMilestone() = runTest {
        val system = Device(enabled = false)
        val push = registrar(system)
        push.accountChanged(alice)
        advanceUntilIdle()

        push.askAfterMilestone()
        assertEquals("true", flags.getString(FcmPushRegistrar.ASKED_KEY))
        advanceTimeBy(799)
        runCurrent()
        assertEquals(0, system.prompts)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, system.prompts)
        advanceUntilIdle()
        assertEquals("granted: the token is registered", listOf("register fcm-token-1"), backend.calls)
        assertEquals(PushAuthorization.ON, push.authorization.value)

        push.askAfterMilestone() // the next post or follow
        advanceUntilIdle()
        assertEquals(1, system.prompts)
    }

    @Test fun twoMilestonesInARowAskOnce() = runTest {
        val system = Device(enabled = false)
        val push = registrar(system)
        push.accountChanged(alice)
        push.askAfterMilestone()
        push.askAfterMilestone()
        advanceUntilIdle()
        assertEquals(1, system.prompts)
    }

    @Test fun aRefusalRegistersNothingAndIsNotAskedAgain() = runTest {
        val system = Device(enabled = false).apply { answer = false }
        val push = registrar(system)
        push.accountChanged(alice)
        push.askAfterMilestone()
        advanceUntilIdle()
        assertEquals(1, system.prompts)
        assertTrue(backend.calls.isEmpty())
        assertEquals(PushAuthorization.DENIED, push.authorization.value)
        push.askAfterMilestone()
        advanceUntilIdle()
        assertEquals(1, system.prompts)
    }

    @Test fun androidTwelveAndLowerHaveNoPrompt() = runTest {
        val system = Device(enabled = true, needsRuntimePermission = false)
        val push = registrar(system)
        push.accountChanged(alice)
        advanceUntilIdle()
        push.askAfterMilestone()
        advanceUntilIdle()
        assertEquals(0, system.prompts)
        assertEquals(listOf("register fcm-token-1"), backend.calls)
        assertEquals(PushAuthorization.ON, push.authorization.value)
    }

    @Test fun theSettingsButtonAsksAtOnceAndRegisters() = runTest {
        val system = Device(enabled = false)
        val push = registrar(system)
        push.accountChanged(alice)
        advanceUntilIdle()
        assertEquals(PushAuthorization.NOT_ASKED, push.authorization.value)
        push.requestPermission()
        assertEquals(1, system.prompts)
        advanceUntilIdle()
        assertEquals(listOf("register fcm-token-1"), backend.calls)
        assertEquals(PushAuthorization.ON, push.authorization.value)
        // Having answered there, the milestone does not ask again.
        push.askAfterMilestone()
        advanceUntilIdle()
        assertEquals(1, system.prompts)
    }

    @Test fun authorizationStates() {
        assertEquals(PushAuthorization.ON, FcmPushRegistrar.authorization(enabled = true, needsRuntimePermission = true, asked = false))
        assertEquals(PushAuthorization.ON, FcmPushRegistrar.authorization(enabled = true, needsRuntimePermission = false, asked = false))
        assertEquals(PushAuthorization.NOT_ASKED, FcmPushRegistrar.authorization(enabled = false, needsRuntimePermission = true, asked = false))
        assertEquals(PushAuthorization.DENIED, FcmPushRegistrar.authorization(enabled = false, needsRuntimePermission = true, asked = true))
        // No prompt exists before Android 13, so "off" can only be changed in Settings.
        assertEquals(PushAuthorization.DENIED, FcmPushRegistrar.authorization(enabled = false, needsRuntimePermission = false, asked = false))
    }

    // ---- sign-out -----------------------------------------------------------------------

    @Test fun signingOutDeletesTheTokenThenForgetsIt() = runTest {
        val push = registrar(Device(enabled = true))
        push.accountChanged(alice)
        advanceUntilIdle()
        push.signingOut()
        push.accountChanged(null)
        advanceUntilIdle()
        assertEquals(listOf("register fcm-token-1", "delete fcm-token-1"), backend.calls)
        assertNull(flags.getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))

        // The next account on this device registers from scratch.
        push.accountChanged(bob)
        advanceUntilIdle()
        assertEquals("register fcm-token-1", backend.calls.last())
        assertEquals(3, backend.calls.size)
        assertEquals(2, tokens.fetches)
    }

    @Test fun signingOutRemovesATokenRegisteredByAnEarlierLaunch() = runTest {
        // Registered last week; notifications were switched off since, so this launch never fetched it.
        flags.putString(FcmPushRegistrar.REGISTERED_TOKEN_KEY, "fcm-token-old")
        val push = registrar(Device(enabled = false))
        push.accountChanged(alice)
        advanceUntilIdle()
        push.signingOut()
        assertEquals(listOf("delete fcm-token-old"), backend.calls)
        assertNull(flags.getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))
        assertEquals(0, tokens.fetches)
    }

    @Test fun signingOutWithoutATokenDoesNothing() = runTest {
        val push = registrar(Device(enabled = false))
        push.accountChanged(alice)
        advanceUntilIdle()
        push.signingOut()
        assertTrue(backend.calls.isEmpty())
    }

    @Test fun signingOutGoesOnWhenTheDeleteFails() = runTest {
        val push = registrar(Device(enabled = true))
        push.accountChanged(alice)
        advanceUntilIdle()
        backend.failing = true
        push.signingOut() // must not throw
        assertEquals("delete fcm-token-1", backend.calls.last())
        assertNull(flags.getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))
    }

    // ---- the requests -------------------------------------------------------------------

    @Test fun registerCallsTheRpcWithItsThreeParameters() = runTest {
        val (rest, seen) = fakeRest(token = "jwt") { 204 to "" }
        SupabasePushBackend(rest).register("fcm:Token_AbC-123")
        val request = seen.single()
        assertEquals("POST", request.method)
        assertEquals("/rpc/register_device_token", request.path)
        val body = Json.parseToJsonElement(request.body!!).jsonObject
        assertEquals(setOf("p_token", "p_environment", "p_platform"), body.keys)
        assertEquals("fcm:Token_AbC-123", body.getValue("p_token").jsonPrimitive.content)
        assertEquals("production", body.getValue("p_environment").jsonPrimitive.content)
        assertEquals("android", body.getValue("p_platform").jsonPrimitive.content)
        assertEquals("Bearer jwt", request.raw.headers["Authorization"])
    }

    @Test fun deleteRemovesOnlyThisDevicesRow() = runTest {
        val (rest, seen) = fakeRest(token = "jwt") { 204 to "" }
        SupabasePushBackend(rest).delete("fcm:Token_AbC-123")
        val request = seen.single()
        assertEquals("DELETE", request.method)
        assertEquals("/device_tokens", request.path)
        assertEquals("eq.fcm:Token_AbC-123", request.query("token"))
        assertEquals("Bearer jwt", request.raw.headers["Authorization"])
    }

    @Test fun aRejectedRegistrationDoesNotCrashTheRegistrar() = runTest {
        // Signed out on the server, or the migration is not applied yet.
        val (rest, _) = fakeRest { 403 to """{"code":"42501","message":"SIGN_IN_REQUIRED"}""" }
        val push = FcmPushRegistrar(
            tokens, SupabasePushBackend(rest), flags, Device(enabled = true),
            CoroutineScope(StandardTestDispatcher(testScheduler)),
        )
        push.accountChanged(alice)
        advanceUntilIdle()
        assertNull(flags.getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))
        assertFalse(flags.getString(FcmPushRegistrar.ASKED_KEY).toBoolean())
    }
}
