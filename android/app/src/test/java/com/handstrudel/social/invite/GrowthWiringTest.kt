package com.handstrudel.social.invite

import com.handstrudel.app.AppAnalyticsEvent
import com.handstrudel.app.Funnel
import com.handstrudel.app.FunnelRecorder
import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.capture.PostEvents
import com.handstrudel.social.SeenRequest
import com.handstrudel.social.fakeRest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * What `GrowthServices.start` installs at launch (1.0.2 #113, #116): the invite link hook and
 * the "a post was published" reaction. `start` itself needs an Android context and a Supabase
 * client, so each piece it wires is a function tested here. Owner: growth.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GrowthWiringTest {
    private val me = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000001")
    private val inviteLink = "https://handstrudel.com/invite?c=ABCD2345"
    private val watchLink = "https://handstrudel.com/watch?v=0f8fad5b-d9cb-469f-a165-70867728950e"
    private val funnel = mutableListOf<String>()

    init {
        Funnel.recorder = object : FunnelRecorder {
            override fun record(event: AppAnalyticsEvent, detail: String?) {
                funnel += event.raw
            }
        }
    }

    @After fun restore() {
        Funnel.recorder = FunnelRecorder.None
    }

    private fun manager(scope: CoroutineScope, seen: (MutableList<SeenRequest>) -> Unit = {}): InviteManager {
        val (rest, requests) = fakeRest(token = "jwt") { request ->
            if (request.path == "/rpc/redeem_invite_code") 200 to """{"ok":true,"inviter":"maya","inviter_rewarded":true}"""
            else 200 to "[]"
        }
        seen(requests)
        return InviteManager(rest = rest, prefs = InMemoryPrefsStore(), scope = scope, onRedeemed = {})
    }

    // ---- The invite link hook ---------------------------------------------------------------

    @Test fun anAccountCanUseACodeOnlyWhenSignedInWithAFinishedProfile() {
        assertTrue(GrowthServices.signedInAndReady(isSignedIn = true, needsProfileSetup = false))
        assertFalse(GrowthServices.signedInAndReady(isSignedIn = true, needsProfileSetup = true))
        assertFalse(GrowthServices.signedInAndReady(isSignedIn = false, needsProfileSetup = false))
        assertFalse(GrowthServices.signedInAndReady(isSignedIn = false, needsProfileSetup = true))
    }

    @Test fun theHookSaysWhetherTheLinkWasOnlyAnInvite() = runTest {
        val invites = manager(this)
        val hook = GrowthServices.inviteCapture(invites, awaitRestored = {}, isSignedIn = { false }, needsProfileSetup = { false })

        assertTrue("nothing else to open", hook(inviteLink))
        assertTrue(hook("handstrudel://invite/ABCD2345"))
        assertFalse("the post still opens", hook("$watchLink&invite=WXYZ2345"))
        assertEquals("WXYZ2345", invites.pendingCode.value)
        assertFalse("not an invite link at all", hook(watchLink))
        assertEquals("WXYZ2345", invites.pendingCode.value)
        advanceUntilIdle()
    }

    @Test fun theHookAsksAboutTheAccountOnlyOnceItIsRestored() = runTest {
        lateinit var requests: MutableList<SeenRequest>
        val invites = manager(this) { requests = it }
        val restored = CompletableDeferred<Unit>()
        // What the account reads as before the saved session is back: signed out.
        var signedIn = false
        var asked = 0
        val hook = GrowthServices.inviteCapture(
            invites,
            awaitRestored = { restored.await() },
            isSignedIn = { asked++; signedIn },
            needsProfileSetup = { false },
        )

        assertTrue(hook(inviteLink))
        advanceUntilIdle()
        assertEquals("the account is not read while it is still loading", 0, asked)
        assertEquals("ABCD2345", invites.pendingCode.value)
        assertNull("a signed-in account is not told to create one", invites.notice.value)
        assertTrue(requests.isEmpty())

        signedIn = true
        restored.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, asked)
        assertEquals(listOf("/rpc/redeem_invite_code"), requests.map { it.path })
        assertEquals(InviteText.acceptedMessage("maya", inviterRewarded = true), invites.notice.value)
    }

    @Test fun theHookKeepsTheCodeForSignUpWhenTheAccountIsNotReady() = runTest {
        for ((signedIn, needsSetup) in listOf(false to false, true to true)) {
            lateinit var requests: MutableList<SeenRequest>
            val invites = manager(this) { requests = it }
            val hook = GrowthServices.inviteCapture(invites, awaitRestored = {}, isSignedIn = { signedIn }, needsProfileSetup = { needsSetup })

            assertTrue(hook(inviteLink))
            advanceUntilIdle()
            assertEquals(InviteText.savedNotice("ABCD2345"), invites.notice.value)
            assertEquals("ABCD2345", invites.pendingCode.value)
            assertTrue(requests.isEmpty())
        }
    }

    // ---- A published post -------------------------------------------------------------------

    private fun published(wasReply: Boolean) = PostEvents.Published(UUID.randomUUID(), UUID.randomUUID(), wasReply)

    @Test fun aPublishedReplyIsCountedOnceAndLooksForAReward() = runTest {
        lateinit var requests: MutableList<SeenRequest>
        val invites = manager(this) { requests = it }
        invites.accountChanged(me, ready = false)

        GrowthServices.onPublished(published(wasReply = true), invites)
        assertEquals(listOf("reply_posted"), funnel)

        // iOS `InviteManager.postPublished()`: the reward check follows two seconds later.
        runCurrent()
        advanceTimeBy(1_999)
        assertTrue(requests.isEmpty())
        advanceTimeBy(2)
        assertEquals("/functions/v1/grant-invite-rewards", requests.first().path)
    }

    @Test fun anOrdinaryPostIsNotCountedAsAReplyButStillLooksForAReward() = runTest {
        lateinit var requests: MutableList<SeenRequest>
        val invites = manager(this) { requests = it }
        invites.accountChanged(me, ready = false)

        GrowthServices.onPublished(published(wasReply = false), invites)
        advanceUntilIdle()
        assertTrue("no reply_posted for a take that answers nothing", funnel.isEmpty())
        assertEquals("/functions/v1/grant-invite-rewards", requests.first().path)
    }

    @Test fun everyPostPublishedWhileTheAppRunsIsHandled() = runTest {
        lateinit var requests: MutableList<SeenRequest>
        val invites = manager(this) { requests = it }
        invites.accountChanged(me, ready = false)

        val collecting = GrowthServices.collectPublished(backgroundScope, invites)
        runCurrent()
        assertTrue(collecting.isActive)

        PostEvents.emit(published(wasReply = true))
        PostEvents.emit(published(wasReply = false))
        PostEvents.emit(published(wasReply = true))
        // The collector is background work, which `advanceUntilIdle` alone does not wait for.
        runCurrent()
        assertEquals(listOf("reply_posted", "reply_posted"), funnel)

        advanceUntilIdle()
        assertEquals("one reward check per post", 3, requests.count { it.path == "/functions/v1/grant-invite-rewards" })
    }
}
