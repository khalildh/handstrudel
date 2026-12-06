package com.handstrudel.push

import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.social.data.PostgrestException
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executor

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
        /** What a failing [register] throws. */
        var registerFailure: Exception = IOException("offline")
        override suspend fun register(token: String) {
            calls += "register $token"
            if (failing) throw registerFailure
        }
        override suspend fun delete(token: String) {
            calls += "delete $token"
            if (failing) throw IOException("offline")
        }
    }

    private class Device(var enabled: Boolean = true, override val needsRuntimePermission: Boolean = true) : PushSystem {
        /** Requests for the permission, including ones the system could not show a prompt for. */
        var prompts = 0
        var answer = PushPermissionAnswer.GRANTED
        /** True: the dialog stays on screen until [answerPrompt], as it does on a device. */
        var holdsPrompt = false
        /** False: the player went to the home screen or another app. */
        var onScreen = true
        private var open: ((PushPermissionAnswer) -> Unit)? = null

        override fun notificationsEnabled() = enabled
        override fun appOnScreen() = onScreen
        override fun requestPermission(onResult: (PushPermissionAnswer) -> Unit) {
            prompts++
            if (holdsPrompt && answer != PushPermissionAnswer.NOT_SHOWN) open = onResult else deliver(onResult)
        }

        fun answerPrompt() {
            val waiting = open ?: error("no prompt is open")
            open = null
            deliver(waiting)
        }

        private fun deliver(onResult: (PushPermissionAnswer) -> Unit) {
            if (answer == PushPermissionAnswer.GRANTED) enabled = true
            onResult(answer)
        }
    }

    @get:Rule val folder = TemporaryFolder()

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

    @Test fun aBackendWithoutTheAndroidMigrationIsTriedAgainAtEveryLaunch() = runTest {
        // Before `20261201000000_android_push_tokens.sql` there is no three-argument
        // `register_device_token`: PostgREST answers 404 with PGRST202.
        val missingFunction = PostgrestException(
            code = "PGRST202",
            message = "Could not find the function public.register_device_token(p_environment, p_platform, p_token) in the schema cache",
            status = 404,
        )
        backend.failing = true
        backend.registerFailure = missingFunction
        val push = registrar(Device(enabled = true))
        push.accountChanged(alice)
        advanceUntilIdle()
        push.refreshAuthorization()
        advanceUntilIdle()
        assertEquals("nothing is remembered as registered", null, flags.getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))
        assertEquals(2, backend.calls.size)

        // The migration is applied: the next launch registers the same token.
        backend.failing = false
        push.refreshAuthorization()
        advanceUntilIdle()
        assertEquals(List(3) { "register fcm-token-1" }, backend.calls)
        assertEquals("fcm-token-1", flags.getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))
    }

    @Test fun aFailureIsLoggedByItsKindOnly() {
        val missingFunction = PostgrestException(code = "PGRST202", message = "Could not find the function … fcm-token-1", status = 404)
        assertEquals("PostgREST PGRST202", FcmPushRegistrar.failureName(missingFunction))
        assertEquals("PostgREST 500", FcmPushRegistrar.failureName(PostgrestException(code = null, message = "Request failed (500).", status = 500)))
        assertEquals("IOException", FcmPushRegistrar.failureName(IOException("failed to reach fcm-token-1")))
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
        assertNull("nobody was asked yet", flags.getString(FcmPushRegistrar.ASKED_KEY))
        advanceTimeBy(799)
        runCurrent()
        assertEquals(0, system.prompts)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, system.prompts)
        assertEquals("true", flags.getString(FcmPushRegistrar.ASKED_KEY))
        advanceUntilIdle()
        assertEquals("granted: the token is registered", listOf("register fcm-token-1"), backend.calls)
        assertEquals(PushAuthorization.ON, push.authorization.value)

        push.askAfterMilestone() // the next post or follow
        advanceUntilIdle()
        assertEquals(1, system.prompts)
    }

    @Test fun theOnePromptIsUsedUpOnlyWhenItIsAnswered() = runTest {
        val system = Device(enabled = false).apply { holdsPrompt = true }
        val push = registrar(system)
        push.accountChanged(alice)
        push.askAfterMilestone()
        advanceUntilIdle()
        assertEquals("the dialog is on screen", 1, system.prompts)
        assertNull(flags.getString(FcmPushRegistrar.ASKED_KEY))
        assertEquals(PushAuthorization.NOT_ASKED, push.authorization.value)

        push.askAfterMilestone() // a follow while the dialog is still open
        advanceUntilIdle()
        assertEquals("no second request on top of it", 1, system.prompts)

        system.answerPrompt()
        advanceUntilIdle()
        assertEquals("true", flags.getString(FcmPushRegistrar.ASKED_KEY))
        assertEquals(PushAuthorization.ON, push.authorization.value)
        assertEquals(listOf("register fcm-token-1"), backend.calls)
    }

    @Test fun aPromptThatCouldNotBeShownIsNotUsedUp() = runTest {
        // No activity was attached, or the camera permission dialog was open: the system showed
        // nothing, so the player was never asked.
        val system = Device(enabled = false).apply { answer = PushPermissionAnswer.NOT_SHOWN }
        val push = registrar(system)
        push.accountChanged(alice)
        push.askAfterMilestone()
        advanceUntilIdle()
        assertEquals(1, system.prompts)
        assertNull("the flag is not set", flags.getString(FcmPushRegistrar.ASKED_KEY))
        assertEquals("the sheet still offers to turn notifications on", PushAuthorization.NOT_ASKED, push.authorization.value)
        assertTrue(backend.calls.isEmpty())

        // The next milestone asks again, and this time the dialog shows.
        system.answer = PushPermissionAnswer.GRANTED
        push.askAfterMilestone()
        advanceTimeBy(FcmPushRegistrar.ASK_DELAY_MS - 1)
        runCurrent()
        assertEquals("after the same pause", 1, system.prompts)
        advanceUntilIdle()
        assertEquals(2, system.prompts)
        assertEquals("true", flags.getString(FcmPushRegistrar.ASKED_KEY))
        assertEquals(PushAuthorization.ON, push.authorization.value)
        assertEquals(listOf("register fcm-token-1"), backend.calls)

        push.askAfterMilestone()
        advanceUntilIdle()
        assertEquals("answered: never again", 2, system.prompts)
    }

    @Test fun aMilestoneIsNotAskedAboutOnceThePlayerHasLeftTheApp() = runTest {
        // A post goes out and the player presses Home within the pause. A dialog requested now
        // would not be shown over the home screen, and the system's "no" would count as theirs.
        val system = Device(enabled = false).apply { answer = PushPermissionAnswer.DENIED }
        val push = registrar(system)
        push.accountChanged(alice)
        advanceUntilIdle()
        push.askAfterMilestone()
        advanceTimeBy(FcmPushRegistrar.ASK_DELAY_MS - 1)
        runCurrent()
        system.onScreen = false
        advanceUntilIdle()
        assertEquals("nothing was requested", 0, system.prompts)
        assertNull(flags.getString(FcmPushRegistrar.ASKED_KEY))
        assertEquals(PushAuthorization.NOT_ASKED, push.authorization.value)

        // Back in the app, the next post or follow asks.
        system.onScreen = true
        system.answer = PushPermissionAnswer.GRANTED
        push.askAfterMilestone()
        advanceUntilIdle()
        assertEquals(1, system.prompts)
        assertEquals("true", flags.getString(FcmPushRegistrar.ASKED_KEY))
        assertEquals(PushAuthorization.ON, push.authorization.value)
    }

    @Test fun theSettingsButtonDoesNotDependOnWhatTheSystemSaysIsOnScreen() = runTest {
        // The button is pressed in the app, so it always asks; only the milestone, which
        // fires after a pause, checks.
        val system = Device(enabled = false).apply { onScreen = false }
        val push = registrar(system)
        push.accountChanged(alice)
        advanceUntilIdle()
        push.requestPermission()
        advanceUntilIdle()
        assertEquals(1, system.prompts)
        assertEquals(PushAuthorization.ON, push.authorization.value)
    }

    @Test fun theSettingsButtonKeepsWorkingWhenThePromptCouldNotBeShown() = runTest {
        val system = Device(enabled = false).apply { answer = PushPermissionAnswer.NOT_SHOWN }
        val push = registrar(system)
        push.accountChanged(alice)
        advanceUntilIdle()
        push.requestPermission()
        advanceUntilIdle()
        assertNull(flags.getString(FcmPushRegistrar.ASKED_KEY))
        assertEquals("still \"Turn on notifications\", not \"Open Settings\"", PushAuthorization.NOT_ASKED, push.authorization.value)
        system.answer = PushPermissionAnswer.DENIED
        push.requestPermission()
        advanceUntilIdle()
        assertEquals(2, system.prompts)
        assertEquals("true", flags.getString(FcmPushRegistrar.ASKED_KEY))
        assertEquals(PushAuthorization.DENIED, push.authorization.value)
    }

    @Test fun flagsRestoredFromAnotherInstallWouldSuppressThePrompt() = runTest {
        // Why the flags are kept out of the phone's backup (`PushInstallState`): with "asked"
        // carried over to an install whose system prompt was never shown, there is no prompt
        // after a milestone and the sheet says "off" instead of offering to turn them on.
        flags.putString(FcmPushRegistrar.ASKED_KEY, "true")
        val system = Device(enabled = false)
        val push = registrar(system)
        push.accountChanged(alice)
        push.askAfterMilestone()
        advanceUntilIdle()
        assertEquals(0, system.prompts)
        assertEquals(PushAuthorization.DENIED, push.authorization.value)

        // The same install with its own, empty state: asked as on a first install.
        val fresh = FcmPushRegistrar(
            tokens, backend, InMemoryPrefsStore(), system, CoroutineScope(StandardTestDispatcher(testScheduler)),
        )
        fresh.accountChanged(alice)
        assertEquals(PushAuthorization.NOT_ASKED, fresh.authorization.value)
        fresh.askAfterMilestone()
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
        val system = Device(enabled = false).apply { answer = PushPermissionAnswer.DENIED }
        val push = registrar(system)
        push.accountChanged(alice)
        push.askAfterMilestone()
        advanceUntilIdle()
        assertEquals(1, system.prompts)
        assertTrue(backend.calls.isEmpty())
        assertEquals("true", flags.getString(FcmPushRegistrar.ASKED_KEY))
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
        // Nobody was asked, so after an upgrade to Android 13 the prompt is still to come.
        assertNull(flags.getString(FcmPushRegistrar.ASKED_KEY))
        push.askAfterMilestone()
        advanceUntilIdle()
        assertEquals("the same token is not registered twice", listOf("register fcm-token-1"), backend.calls)
    }

    // ---- telling "could not ask" from "no" ------------------------------------------------

    /** The three ways `DefaultAppNavigator.requestPermission` answers. */
    private class Navigator {
        var granted = false
        var canAsk = true
        private var pending: ((Boolean) -> Unit)? = null

        fun requestPermission(onResult: (Boolean) -> Unit) {
            when {
                granted -> onResult(true) // already granted: answered before returning
                !canAsk -> onResult(false) // no activity, or another permission dialog is open
                else -> pending = onResult // the dialog is launched; the answer comes later
            }
        }

        fun dialogAnswered(granted: Boolean) {
            pending!!.invoke(granted)
            pending = null
        }
    }

    private fun ask(navigator: Navigator): MutableList<PushPermissionAnswer> {
        val answers = mutableListOf<PushPermissionAnswer>()
        PushPermissionAnswer.request(navigator::requestPermission) { answers += it }
        return answers
    }

    @Test fun aNoBeforeTheRequestReturnsMeansThePromptWasNotShown() {
        val navigator = Navigator().apply { canAsk = false }
        assertEquals(listOf(PushPermissionAnswer.NOT_SHOWN), ask(navigator))
    }

    @Test fun aNoFromTheDialogIsADenial() {
        val navigator = Navigator()
        val answers = ask(navigator)
        assertTrue("nothing is reported while the dialog is open", answers.isEmpty())
        navigator.dialogAnswered(false)
        assertEquals(listOf(PushPermissionAnswer.DENIED), answers)
    }

    @Test fun aYesIsAGrantWheneverItArrives() {
        val navigator = Navigator()
        val answers = ask(navigator)
        navigator.dialogAnswered(true)
        assertEquals(listOf(PushPermissionAnswer.GRANTED), answers)
        assertEquals(listOf(PushPermissionAnswer.GRANTED), ask(Navigator().apply { granted = true }))
    }

    // ---- the install's own state ----------------------------------------------------------

    private fun installState(file: File) = PushInstallState({ file }, Executor { it.run() })

    @Test fun installStateSurvivesARestart() {
        val file = File(folder.root, "no_backup/${PushInstallState.FILE_NAME}")
        val state = installState(file)
        assertNull(state.getString(FcmPushRegistrar.ASKED_KEY))
        state.putString(FcmPushRegistrar.ASKED_KEY, "true")
        state.putString(FcmPushRegistrar.REGISTERED_TOKEN_KEY, "fcm:Token_AbC-123")
        assertEquals("true", state.getString(FcmPushRegistrar.ASKED_KEY))

        val next = installState(file)
        assertEquals("true", next.getString(FcmPushRegistrar.ASKED_KEY))
        assertEquals("fcm:Token_AbC-123", next.getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))
        next.putString(FcmPushRegistrar.REGISTERED_TOKEN_KEY, null) // sign-out
        assertNull(installState(file).getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))
        assertEquals("true", installState(file).getString(FcmPushRegistrar.ASKED_KEY))
        next.putString(FcmPushRegistrar.ASKED_KEY, null)
        assertFalse("nothing left: no file", file.exists())
    }

    @Test fun installStateIsAFileOfItsOwn() {
        // The app points it at `noBackupFilesDir`; the preferences file, which is backed up
        // and transferred to a new phone, never sees these keys.
        assertEquals("push-state.json", PushInstallState.FILE_NAME)
        val file = File(folder.root, "no_backup/${PushInstallState.FILE_NAME}")
        val state = installState(file)
        state.putString(FcmPushRegistrar.ASKED_KEY, "true")
        assertEquals("""{"pushPermissionAsked":"true"}""", file.readText())
        assertFalse("no temporary file is left behind", File(file.parentFile, file.name + ".tmp").exists())
    }

    @Test fun installStateWritesOffTheCallersThreadAndOnlyOnAChange() {
        val file = File(folder.root, PushInstallState.FILE_NAME)
        val queued = mutableListOf<Runnable>()
        val state = PushInstallState({ file }, Executor { queued += it })
        state.preload()
        state.putString(FcmPushRegistrar.ASKED_KEY, "true")
        assertFalse("nothing is written on the caller's thread", file.exists())
        assertEquals("the new value is visible at once", "true", state.getString(FcmPushRegistrar.ASKED_KEY))
        state.putString(FcmPushRegistrar.REGISTERED_TOKEN_KEY, "t1")
        assertEquals(3, queued.size)
        // The writes run late and out of order: the file still ends up with the current state.
        queued.reversed().forEach { it.run() }
        queued.clear()
        assertEquals("t1", installState(file).getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))
        assertEquals("true", installState(file).getString(FcmPushRegistrar.ASKED_KEY))

        state.putString(FcmPushRegistrar.REGISTERED_TOKEN_KEY, "t1") // every launch registers the same token
        assertTrue("an unchanged value writes nothing", queued.isEmpty())
    }

    @Test fun anUnreadableInstallStateIsLikeAFreshInstall() {
        val file = File(folder.root, PushInstallState.FILE_NAME)
        file.writeText("""{"pushPermissionAsked":""")
        assertNull(installState(file).getString(FcmPushRegistrar.ASKED_KEY))
        file.writeText("""["not", "an", "object"]""")
        assertNull(installState(file).getString(FcmPushRegistrar.ASKED_KEY))
        file.writeText("""{"pushPermissionAsked":{"nested":true},"pushRegisteredToken":"t1"}""")
        assertNull(installState(file).getString(FcmPushRegistrar.ASKED_KEY))
        assertEquals("t1", installState(file).getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))
        // No directory at all (the system could not give one): nothing is kept, nothing throws.
        val nowhere = PushInstallState({ null }, Executor { it.run() })
        nowhere.putString(FcmPushRegistrar.ASKED_KEY, "true")
        assertEquals("true", nowhere.getString(FcmPushRegistrar.ASKED_KEY))
    }

    @Test fun theRegistrarKeepsItsFlagsInTheInstallState() = runTest {
        val file = File(folder.root, PushInstallState.FILE_NAME)
        val system = Device(enabled = false)
        val push = FcmPushRegistrar(tokens, backend, installState(file), system, CoroutineScope(StandardTestDispatcher(testScheduler)))
        push.accountChanged(alice)
        push.askAfterMilestone()
        advanceUntilIdle()
        // The next launch reads the same file: asked, and the token to remove at sign-out.
        val relaunched = installState(file)
        assertEquals("true", relaunched.getString(FcmPushRegistrar.ASKED_KEY))
        assertEquals("fcm-token-1", relaunched.getString(FcmPushRegistrar.REGISTERED_TOKEN_KEY))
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
