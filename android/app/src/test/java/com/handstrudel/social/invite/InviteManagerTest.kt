package com.handstrudel.social.invite

import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.app.PrefsStore
import com.handstrudel.social.SeenRequest
import com.handstrudel.social.data.HttpTransport
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.data.RestResponse
import com.handstrudel.social.data.SupabaseRest
import com.handstrudel.social.fakeRest
import com.handstrudel.social.video
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

/** `InviteManager` against a fake transport (1.0.2 #113; iOS `InviteManager`). */
@OptIn(ExperimentalCoroutinesApi::class)
class InviteManagerTest {
    private val me = UUID.fromString("AAAAAAAA-0000-4000-8000-000000000001")
    private val other = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000002")
    private val grant = "cccccccc-0000-4000-8000-000000000003"
    private val inviteLink = "https://handstrudel.com/invite?c=abcd2345"

    private val summaryRow = """[{"code":"ABCD2345","friends_joined":2,"friends_rewarded":1,"reward_limit":10}]"""
    private val cappedRow = """[{"code":"ABCD2345","friends_joined":12,"friends_rewarded":10,"reward_limit":10}]"""
    private val rewardRow = """[{"id":"$grant","role":"inviter","friend_username":"maya","expires_at":"2026-11-28T14:22:00+00:00"}]"""

    /** What the fake server answers, by path; anything else is an empty list. */
    private class Server(val answers: MutableMap<String, Pair<Int, String>> = mutableMapOf()) {
        /** Requests and store refreshes, in the order they happened. */
        val events = mutableListOf<String>()
        var redeemed = 0
        lateinit var seen: MutableList<SeenRequest>

        fun paths(): List<String> = seen.map { it.path }
        fun body(path: String): JsonElement = RestJson.parseToJsonElement(seen.last { it.path == path }.body ?: "null")
    }

    private fun manager(
        scope: CoroutineScope,
        server: Server = Server(),
        prefs: PrefsStore = InMemoryPrefsStore(),
        respond: ((SeenRequest) -> Pair<Int, String>)? = null,
    ): InviteManager {
        val (rest, seen) = fakeRest(token = "jwt") { request ->
            server.events += request.path
            respond?.invoke(request) ?: server.answers[request.path] ?: (200 to "[]")
        }
        server.seen = seen
        return InviteManager(
            rest = rest, prefs = prefs, scope = scope,
            refreshStore = { server.events += "store.refresh" },
            onRedeemed = { server.redeemed++ },
        )
    }

    /**
     * A manager whose requests stay unanswered until [gate] opens, like a request that is still
     * on its way. [fakeRest] answers at once, which hides anything that happens in between.
     */
    private fun slowManager(
        scope: CoroutineScope,
        server: Server,
        gate: CompletableDeferred<Unit>,
        respond: (SeenRequest) -> Pair<Int, String>,
    ): InviteManager {
        val seen = mutableListOf<SeenRequest>()
        server.seen = seen
        val transport = HttpTransport { request ->
            val arrived = SeenRequest(request)
            seen += arrived
            server.events += arrived.path
            gate.await()
            val (status, body) = respond(arrived)
            RestResponse(status, body)
        }
        return InviteManager(
            rest = SupabaseRest("https://example.test", "anon-key", transport) { "jwt" },
            prefs = InMemoryPrefsStore(), scope = scope,
            refreshStore = { server.events += "store.refresh" },
            onRedeemed = { server.redeemed++ },
        )
    }

    /** The server's rule for one account: the first code is accepted, any later try is `already_redeemed`. */
    private fun redeemOnce(): (SeenRequest) -> Pair<Int, String> {
        var redeems = 0
        return { request ->
            when {
                request.path != "/rpc/redeem_invite_code" -> 200 to "[]"
                redeems++ == 0 -> 200 to """{"ok":true,"inviter":"maya","inviter_rewarded":true}"""
                else -> 200 to """{"ok":false,"reason":"already_redeemed"}"""
            }
        }
    }

    private fun Server.redeemRequests(): Int = paths().count { it == "/rpc/redeem_invite_code" }

    private fun json(text: String): JsonElement = RestJson.parseToJsonElement(text)

    // ---- Links -----------------------------------------------------------------------------

    @Test fun captureWhenSignedOutKeepsTheCodeAndSaysSo() = runTest {
        val prefs = InMemoryPrefsStore()
        val server = Server()
        val invites = manager(this, server, prefs)
        assertNull(invites.pendingCode.value)

        assertTrue("an invite-only link has nothing else to open", invites.capture(inviteLink, signedInAndReady = false))
        advanceUntilIdle()
        assertEquals("ABCD2345", invites.pendingCode.value)
        assertEquals("ABCD2345", prefs.getString("invite.pendingCode"))
        assertEquals(InviteText.savedNotice("ABCD2345"), invites.notice.value)
        assertTrue("nothing is redeemed before there is an account", server.seen.isEmpty())

        invites.dismissNotice()
        assertNull(invites.notice.value)
        assertEquals("the code survives a restart", "ABCD2345", manager(this, prefs = prefs).pendingCode.value)
    }

    @Test fun aWatchLinkWithAnInviteStillOpensThePost() = runTest {
        val invites = manager(this)
        val link = "https://handstrudel.com/watch?v=0f8fad5b-d9cb-469f-a165-70867728950e&invite=ABCD2345"
        assertFalse(invites.capture(link, signedInAndReady = false))
        advanceUntilIdle()
        assertEquals("ABCD2345", invites.pendingCode.value)
        assertNull("the post opens, so there is no alert on top of it", invites.notice.value)
    }

    // A link that starts the app is handled before the saved session is restored: the account
    // is not known yet, and a signed-in one still reads as signed out.

    @Test fun aLinkBeforeTheAccountIsKnownKeepsTheCodeAndSaysNothingYet() = runTest {
        val prefs = InMemoryPrefsStore()
        val server = Server(mutableMapOf("/rpc/redeem_invite_code" to (200 to """{"ok":true,"inviter":"maya","inviter_rewarded":true}""")))
        val invites = manager(this, server, prefs)
        val ready = CompletableDeferred<Boolean>()

        assertTrue("an invite-only link has nothing else to open", invites.capture(inviteLink) { ready.await() })
        advanceUntilIdle()
        assertEquals("the code is kept at once", "ABCD2345", prefs.getString("invite.pendingCode"))
        assertNull("no \"create an account\" for an account that may be signed in", invites.notice.value)
        assertTrue(server.seen.isEmpty())

        // The session is back, with a finished profile: the code is redeemed, and that is all that is said.
        ready.complete(true)
        advanceUntilIdle()
        assertEquals(listOf("/rpc/redeem_invite_code"), server.paths())
        assertEquals(InviteText.acceptedMessage("maya", inviterRewarded = true), invites.notice.value)
        assertNull(invites.pendingCode.value)
    }

    @Test fun aLinkBeforeTheAccountIsKnownSaysTheCodeIsSavedOnceThereIsNoAccount() = runTest {
        val server = Server()
        val invites = manager(this, server)
        val ready = CompletableDeferred<Boolean>()

        assertTrue(invites.capture(inviteLink) { ready.await() })
        advanceUntilIdle()
        assertNull(invites.notice.value)

        // Nobody is signed in (or sign-up isn't finished): the code waits for sign-up.
        ready.complete(false)
        advanceUntilIdle()
        assertEquals(InviteText.savedNotice("ABCD2345"), invites.notice.value)
        assertEquals("ABCD2345", invites.pendingCode.value)
        assertTrue(server.seen.isEmpty())
    }

    @Test fun aLinkBeforeTheAccountIsKnownSaysNothingAboutACodeThatIsGoneByThen() = runTest {
        val invites = manager(this)
        val ready = CompletableDeferred<Boolean>()

        // Sign-up used (or cleared) the code while the account was still loading.
        invites.capture(inviteLink) { ready.await() }
        advanceUntilIdle()
        invites.setPending(null)
        ready.complete(false)
        advanceUntilIdle()
        assertNull(invites.notice.value)

        // A watch link's post opens, so its code is saved without an alert, as before.
        val watch = CompletableDeferred<Boolean>()
        assertFalse(invites.capture("https://handstrudel.com/watch?v=0f8fad5b-d9cb-469f-a165-70867728950e&invite=ABCD2345") { watch.await() })
        watch.complete(false)
        advanceUntilIdle()
        assertEquals("ABCD2345", invites.pendingCode.value)
        assertNull(invites.notice.value)
    }

    @Test fun aLinkAndAnAccountChangeSendTheSavedCodeOnce() = runTest {
        val gate = CompletableDeferred<Unit>()
        val server = Server()
        val invites = slowManager(this, server, gate, redeemOnce())

        // An invite link opens a new screen in a signed-in app. The link redeems the code, and
        // so does the new screen's account check, while the first request is still on its way.
        assertTrue(invites.capture(inviteLink, signedInAndReady = true))
        val account = launch { invites.accountChanged(me, ready = true) }
        runCurrent()
        assertEquals("one request, still unanswered", listOf("/rpc/redeem_invite_code"), server.paths())
        assertEquals("ABCD2345", invites.pendingCode.value)

        gate.complete(Unit)
        advanceUntilIdle()
        account.join()

        assertEquals("the code is sent once", 1, server.redeemRequests())
        assertEquals(
            "not replaced by \"You've already used an invite code.\"",
            InviteText.acceptedMessage("maya", inviterRewarded = true), invites.notice.value,
        )
        assertNull(invites.pendingCode.value)
        assertEquals(1, server.redeemed)
        assertEquals(
            "the account change goes on once the code is settled",
            "/rpc/my_invite", server.events[server.events.indexOf("/rpc/redeem_invite_code") + 1],
        )
    }

    @Test fun anAccountChangeAndALinkSendTheSavedCodeOnceToo() = runTest {
        val gate = CompletableDeferred<Unit>()
        val server = Server()
        val invites = slowManager(this, server, gate, redeemOnce())
        invites.setPending("ABCD2345")

        // The other order: the account check is already redeeming when the same link comes in.
        val account = launch { invites.accountChanged(me, ready = true) }
        runCurrent()
        assertTrue(invites.capture(inviteLink, signedInAndReady = true))
        runCurrent()
        assertEquals(1, server.redeemRequests())

        gate.complete(Unit)
        advanceUntilIdle()
        account.join()
        assertEquals(1, server.redeemRequests())
        assertEquals(InviteText.acceptedMessage("maya", inviterRewarded = true), invites.notice.value)
    }

    @Test fun theWaitingCallerTriesOnceMoreAfterAFailedRequest() = runTest {
        val gate = CompletableDeferred<Unit>()
        val server = Server()
        var tries = 0
        val invites = slowManager(this, server, gate) { request ->
            when {
                request.path != "/rpc/redeem_invite_code" -> 200 to "[]"
                tries++ == 0 -> 500 to """{"message":"boom"}"""
                else -> 200 to """{"ok":true,"inviter":"maya","inviter_rewarded":true}"""
            }
        }

        invites.capture(inviteLink, signedInAndReady = true)
        val account = launch { invites.accountChanged(me, ready = true) }
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()
        account.join()

        // The first request failed, so the code was still saved when the second caller's turn came.
        assertEquals(2, server.redeemRequests())
        assertEquals(InviteText.acceptedMessage("maya", inviterRewarded = true), invites.notice.value)
        assertNull(invites.pendingCode.value)
    }

    @Test fun otherLinksAreNotCaptured() = runTest {
        val server = Server()
        val invites = manager(this, server)
        invites.setPending("WXYZ2345")
        assertFalse(invites.capture("https://handstrudel.com/watch?v=0f8fad5b-d9cb-469f-a165-70867728950e", signedInAndReady = true))
        assertFalse(invites.capture("https://handstrudel.com/invite?c=nope", signedInAndReady = true))
        advanceUntilIdle()
        assertEquals("WXYZ2345", invites.pendingCode.value)
        assertNull(invites.notice.value)
        assertTrue(server.seen.isEmpty())
    }

    @Test fun captureWhenReadyRedeemsAndSaysWhatHappened() = runTest {
        val prefs = InMemoryPrefsStore()
        val server = Server(mutableMapOf("/rpc/redeem_invite_code" to (200 to """{"ok":true,"inviter":"maya","inviter_rewarded":true}""")))
        val invites = manager(this, server, prefs)

        assertTrue(invites.capture(inviteLink, signedInAndReady = true))
        assertEquals("kept until the server answers", "ABCD2345", invites.pendingCode.value)
        advanceUntilIdle()

        assertEquals(listOf("/rpc/redeem_invite_code"), server.paths())
        assertEquals("only the argument in use is sent", json("""{"invite_code":"ABCD2345"}"""), server.body("/rpc/redeem_invite_code"))
        assertEquals("POST", server.seen.single().method)
        assertEquals("Bearer jwt", server.seen.single().raw.headers["Authorization"])
        assertEquals(InviteText.acceptedMessage("maya", inviterRewarded = true), invites.notice.value)
        assertNull(invites.pendingCode.value)
        assertNull(prefs.getString("invite.pendingCode"))
        assertEquals(1, server.redeemed)
    }

    @Test fun acceptedPastTheInvitersCapSaysSo() = runTest {
        val server = Server(mutableMapOf("/rpc/redeem_invite_code" to (200 to """{"ok":true,"inviter":"maya","inviter_rewarded":false}""")))
        val invites = manager(this, server)
        invites.capture(inviteLink, signedInAndReady = true)
        advanceUntilIdle()
        assertEquals(InviteText.acceptedMessage("maya", inviterRewarded = false), invites.notice.value)

        // An older server that doesn't say: assume the inviter is rewarded.
        server.answers["/rpc/redeem_invite_code"] = 200 to """{"ok":true}"""
        assertEquals(InviteRedeemOutcome.Accepted(null, inviterRewarded = true), invites.redeem("ABCD2345"))
    }

    @Test fun everyRejectionIsExplainedAndForgotten() = runTest {
        for (reason in listOf("not_found", "self_invite", "already_redeemed", "already_posted", "brand_new_reason")) {
            val server = Server(mutableMapOf("/rpc/redeem_invite_code" to (200 to """{"ok":false,"reason":"$reason"}""")))
            val invites = manager(this, server)
            invites.capture(inviteLink, signedInAndReady = true)
            advanceUntilIdle()
            assertEquals(reason, InviteRedeemOutcome.message(reason), invites.notice.value)
            assertNull("a rejected code is not tried again", invites.pendingCode.value)
            assertEquals("only an accepted code counts as redeemed", 0, server.redeemed)
        }
    }

    @Test fun aFailedRequestKeepsTheCodeForLater() = runTest {
        val failing = Server(mutableMapOf("/rpc/redeem_invite_code" to (500 to """{"message":"boom"}""")))
        val invites = manager(this, failing)
        invites.capture(inviteLink, signedInAndReady = true)
        advanceUntilIdle()
        assertEquals(InviteRedeemOutcome.REQUEST_FAILED, invites.notice.value)
        assertEquals("ABCD2345", invites.pendingCode.value)
        assertEquals(0, failing.redeemed)

        val offline = manager(this) { throw IOException("offline") }
        offline.setPending("ABCD2345")
        assertEquals(InviteRedeemOutcome.Rejected(InviteRedeemOutcome.REQUEST_FAILED), offline.redeem("ABCD2345"))
        assertEquals("ABCD2345", offline.pendingCode.value)
    }

    // ---- Redeeming --------------------------------------------------------------------------

    @Test fun redeemSendsOnlyTheArgumentInUse() = runTest {
        val server = Server(mutableMapOf("/rpc/redeem_invite_code" to (200 to """{"ok":true,"inviter":"maya"}""")))
        val invites = manager(this, server)

        assertEquals(InviteRedeemOutcome.Accepted("maya", inviterRewarded = true), invites.redeem(" abcd-2345 "))
        assertEquals(json("""{"invite_code":"ABCD2345"}"""), server.body("/rpc/redeem_invite_code"))

        assertEquals(InviteRedeemOutcome.Accepted("maya", inviterRewarded = true), invites.redeem(me))
        assertEquals(
            "the introducer's id, lowercase, and no invite_code",
            json("""{"introducer":"aaaaaaaa-0000-4000-8000-000000000001"}"""),
            server.body("/rpc/redeem_invite_code"),
        )
        assertEquals(2, server.redeemed)
    }

    @Test fun aCodeThatCannotBeOneIsRejectedWithoutARequest() = runTest {
        val server = Server()
        val invites = manager(this, server)
        invites.setPending("WXYZ2345")
        assertEquals(InviteRedeemOutcome.Rejected(InviteRedeemOutcome.message("not_found")), invites.redeem("ABC"))
        assertEquals(InviteRedeemOutcome.Rejected(InviteRedeemOutcome.message("not_found")), invites.redeem("ABCD1234"))
        assertTrue(server.seen.isEmpty())
        assertEquals("WXYZ2345", invites.pendingCode.value)
    }

    @Test fun signUpRedeemsBeforeTheProfileIsSaved() = runTest {
        val picked = IntroducerCandidate(other, "maya")
        val server = Server(mutableMapOf("/rpc/redeem_invite_code" to (200 to """{"ok":true,"inviter":"maya"}""")))
        val invites = manager(this, server)

        // Nothing entered: sign-up goes on, and a code left over from a link is dropped.
        invites.setPending("WXYZ2345")
        assertNull(invites.redeemAtSignUp(code = "", introducer = null))
        assertNull(invites.pendingCode.value)
        assertTrue(server.seen.isEmpty())

        assertNull(invites.redeemAtSignUp(code = "abcd2345", introducer = null))
        assertEquals(json("""{"invite_code":"ABCD2345"}"""), server.body("/rpc/redeem_invite_code"))

        assertNull("a picked @username wins over a typed code", invites.redeemAtSignUp(code = "ABCD2345", introducer = picked))
        assertEquals(json("""{"introducer":"$other"}"""), server.body("/rpc/redeem_invite_code"))

        server.answers["/rpc/redeem_invite_code"] = 200 to """{"ok":false,"reason":"self_invite"}"""
        assertEquals(
            "That's your own invite code. Share it with a friend instead. Clear it to continue without it.",
            invites.redeemAtSignUp(code = "ABCD2345", introducer = null),
        )
        assertEquals(
            "We couldn't find that invite code or account. Check it and try again. Clear it to continue without it.",
            invites.redeemAtSignUp(code = "ABC", introducer = null),
        )
        server.answers["/rpc/redeem_invite_code"] = 503 to "{}"
        assertEquals(
            "Couldn't check that intro. Check your connection and try again. Clear it to continue without it.",
            invites.redeemAtSignUp(code = "ABCD2345", introducer = null),
        )
    }

    @Test fun signUpDoesNotSendAnAcceptedAnswerASecondTime() = runTest {
        val server = Server()
        val invites = manager(this, server, respond = redeemOnce())
        invites.accountChanged(me, ready = false)

        // Continue: the code is accepted, then saving the profile fails (the username is taken).
        assertNull(invites.redeemAtSignUp(code = "abcd2345", introducer = null))
        assertEquals(1, server.redeemRequests())

        // Continue again with another username. The code is still in the form; asking the
        // server again would answer `already_redeemed` and block sign-up on an accepted code.
        assertNull(invites.redeemAtSignUp(code = "ABCD2345", introducer = null))
        assertEquals("the accepted answer is not sent again", 1, server.redeemRequests())
        assertEquals(1, server.redeemed)

        // A different answer is a new question, and the server's reply is shown.
        assertEquals(
            "You've already used an invite code. Clear it to continue without it.",
            invites.redeemAtSignUp(code = "WXYZ2345", introducer = null),
        )
        assertEquals(2, server.redeemRequests())
        // Clearing the entry still lets sign-up go on.
        assertNull(invites.redeemAtSignUp(code = "", introducer = null))
        assertEquals(2, server.redeemRequests())
    }

    @Test fun signUpRemembersAnAcceptedIntroducerOnlyForItsAccount() = runTest {
        val picked = IntroducerCandidate(other, "maya")
        val server = Server(mutableMapOf("/rpc/redeem_invite_code" to (200 to """{"ok":true,"inviter":"maya"}""")))
        val invites = manager(this, server)
        invites.accountChanged(me, ready = false)

        assertNull(invites.redeemAtSignUp(code = "", introducer = picked))
        assertNull(invites.redeemAtSignUp(code = "", introducer = picked))
        assertEquals(1, server.redeemRequests())
        // The same code typed instead is another answer.
        assertNull(invites.redeemAtSignUp(code = "ABCD2345", introducer = null))
        assertEquals(2, server.redeemRequests())

        // Someone else signs up on this device with the same answer: it is theirs to send.
        invites.accountChanged(null, ready = false)
        invites.accountChanged(other, ready = false)
        assertNull(invites.redeemAtSignUp(code = "ABCD2345", introducer = null))
        assertEquals(3, server.redeemRequests())
    }

    @Test fun signUpAsksAgainAfterARejectionOrAFailedRequest() = runTest {
        val server = Server(mutableMapOf("/rpc/redeem_invite_code" to (503 to "{}")))
        val invites = manager(this, server)
        invites.accountChanged(me, ready = false)

        assertEquals(
            "Couldn't check that intro. Check your connection and try again. Clear it to continue without it.",
            invites.redeemAtSignUp(code = "ABCD2345", introducer = null),
        )
        server.answers["/rpc/redeem_invite_code"] = 200 to """{"ok":false,"reason":"not_found"}"""
        assertEquals(
            "We couldn't find that invite code or account. Check it and try again. Clear it to continue without it.",
            invites.redeemAtSignUp(code = "ABCD2345", introducer = null),
        )
        server.answers["/rpc/redeem_invite_code"] = 200 to """{"ok":true,"inviter":"maya"}"""
        assertNull(invites.redeemAtSignUp(code = "ABCD2345", introducer = null))
        assertEquals("only an accepted answer is remembered", 3, server.redeemRequests())
    }

    // ---- Account ----------------------------------------------------------------------------

    @Test fun aReadyAccountRedeemsThenLoadsThenLooksForRewards() = runTest {
        val server = Server(mutableMapOf(
            "/rpc/redeem_invite_code" to (200 to """{"ok":true,"inviter":"maya"}"""),
            "/rpc/my_invite" to (200 to summaryRow),
        ))
        val invites = manager(this, server)
        invites.setPending("ABCD2345")

        invites.accountChanged(me, ready = true)

        assertEquals("/rpc/redeem_invite_code", server.events.first())
        val firstSummary = server.events.indexOf("/rpc/my_invite")
        val grantCall = server.events.indexOf("/functions/v1/grant-invite-rewards")
        assertTrue(firstSummary in 1 until grantCall)
        assertEquals(InviteText.acceptedMessage("maya", inviterRewarded = true), invites.notice.value)
        assertEquals("ABCD2345", invites.summary.value?.code)
        assertEquals(2, invites.summary.value?.friendsJoined)
    }

    @Test fun nothingIsRequestedUntilTheAccountIsReady() = runTest {
        val server = Server()
        val invites = manager(this, server)
        invites.setPending("ABCD2345")
        invites.accountChanged(null, ready = false)
        invites.accountChanged(me, ready = false)
        advanceUntilIdle()
        assertTrue("an account in the middle of sign-up asks for nothing", server.seen.isEmpty())
        assertEquals("the code waits for sign-up", "ABCD2345", invites.pendingCode.value)
        assertNull(invites.notice.value)
    }

    @Test fun signedOutRefreshDoesNothing() = runTest {
        val server = Server()
        val invites = manager(this, server)
        invites.refreshRewards()
        invites.loadIntros()
        assertTrue(server.seen.isEmpty())
    }

    @Test fun summaryLoadsTheTrackerToo() = runTest {
        val server = Server(mutableMapOf(
            "/rpc/my_invite" to (200 to summaryRow),
            "/rpc/my_intros" to (200 to """[{"user_id":"$other","username":"maya","joined_at":"2026-11-21T03:00:00Z","posted_first_take":true}]"""),
            "/rpc/intro_stats" to (200 to """[{"intros":1,"milestone":1,"badge":"Spark"}]"""),
            "/rpc/my_introducer" to (200 to """[{"user_id":"$other","username":"sam","display_name":null,"avatar_key":null}]"""),
        ))
        val invites = manager(this, server)
        invites.accountChanged(me, ready = false)
        invites.loadSummary()

        assertEquals(listOf("/rpc/my_invite", "/rpc/my_intros", "/rpc/intro_stats", "/rpc/my_introducer"), server.paths())
        assertEquals(json("{}"), server.body("/rpc/my_invite"))
        assertEquals(json("""{"profile_id":"aaaaaaaa-0000-4000-8000-000000000001"}"""), server.body("/rpc/intro_stats"))
        assertEquals("maya", invites.intros.value.single().username)
        assertEquals("Spark · 1 intro", invites.stats.value?.badgeText)
        assertEquals(Introducer(other, "sam"), invites.introducer.value)

        // A reload that fails leaves what is on screen; an empty answer clears the introducer.
        server.answers["/rpc/my_intros"] = 500 to "{}"
        server.answers["/rpc/intro_stats"] = 500 to "{}"
        server.answers["/rpc/my_introducer"] = 200 to "[]"
        invites.loadSummary()
        assertEquals("maya", invites.intros.value.single().username)
        assertEquals(1, invites.stats.value?.intros)
        assertNull(invites.introducer.value)

        server.answers["/rpc/my_invite"] = 401 to """{"code":"42501","message":"SIGN_IN_REQUIRED"}"""
        val before = server.seen.size
        invites.loadSummary()
        assertEquals("a failed summary keeps the old one and loads nothing else", before + 1, server.seen.size)
        assertEquals("ABCD2345", invites.summary.value?.code)
    }

    @Test fun accountChangeClearsEverything() = runTest {
        val server = Server(mutableMapOf(
            "/rpc/my_invite" to (200 to summaryRow),
            "/rpc/my_intros" to (200 to """[{"user_id":"$other","username":"maya","joined_at":"2026-11-21T03:00:00Z","posted_first_take":false}]"""),
            "/rpc/intro_stats" to (200 to """[{"intros":1,"milestone":1,"badge":"Spark"}]"""),
            "/rpc/my_introducer" to (200 to """[{"user_id":"$other","username":"sam"}]"""),
            "/rpc/unseen_invite_rewards" to (200 to rewardRow),
        ))
        val invites = manager(this, server)
        invites.accountChanged(me, ready = true)
        assertEquals("ABCD2345", invites.summary.value?.code)
        assertEquals(1, invites.intros.value.size)
        assertEquals(1, invites.stats.value?.intros)
        assertEquals("sam", invites.introducer.value?.username)
        assertEquals(UUID.fromString(grant), invites.celebration.value?.id)

        val before = server.seen.size
        invites.accountChanged(me, ready = false)
        assertEquals("the same account keeps its state", "ABCD2345", invites.summary.value?.code)

        invites.accountChanged(other, ready = false)
        assertNull(invites.summary.value)
        assertTrue(invites.intros.value.isEmpty())
        assertNull(invites.stats.value)
        assertNull(invites.introducer.value)
        assertNull(invites.celebration.value)
        assertEquals(before, server.seen.size)

        invites.accountChanged(null, ready = false)
        assertNull(invites.summary.value)
    }

    // ---- Rewards ----------------------------------------------------------------------------

    @Test fun refreshGrantsThenReadsThenRefreshesTheStoreBeforeCelebrating() = runTest {
        val server = Server(mutableMapOf(
            "/rpc/unseen_invite_rewards" to (200 to rewardRow),
            "/rpc/my_invite" to (200 to summaryRow),
        ))
        val invites = manager(this, server)
        invites.accountChanged(me, ready = false)

        invites.refreshRewards()

        assertEquals(
            listOf("/functions/v1/grant-invite-rewards", "/rpc/unseen_invite_rewards", "store.refresh", "/rpc/my_invite"),
            server.events.take(4),
        )
        val grantCall = server.seen.first()
        assertEquals("POST", grantCall.method)
        assertEquals("", grantCall.body)
        val shown = invites.celebration.value!!
        assertEquals(UUID.fromString(grant), shown.id)
        assertTrue(shown.isInviter)
        assertEquals("@maya posted their first take. You both get 7 days of HandStrudel+.", shown.message)
        assertEquals("the tally is refreshed whenever rewards are", 2, invites.summary.value?.friendsJoined)

        // While a reward is on screen nothing new is granted or fetched, but the tally still is.
        server.events.clear()
        invites.refreshRewards()
        assertEquals("/rpc/my_invite", server.events.first())
        assertFalse(server.events.contains("/functions/v1/grant-invite-rewards"))
        assertFalse(server.events.contains("/rpc/unseen_invite_rewards"))
        assertFalse(server.events.contains("store.refresh"))
    }

    @Test fun noRewardMeansNoStoreRefreshAndNoSheet() = runTest {
        val server = Server(mutableMapOf("/functions/v1/grant-invite-rewards" to (500 to "{}")))
        val invites = manager(this, server)
        invites.accountChanged(me, ready = false)
        invites.refreshRewards()
        assertNull(invites.celebration.value)
        assertEquals(
            "a failing grant call does not stop the rest",
            listOf("/functions/v1/grant-invite-rewards", "/rpc/unseen_invite_rewards", "/rpc/my_invite"),
            server.events,
        )
    }

    @Test fun finishingACelebrationMarksItSeenThenLooksAgain() = runTest {
        val server = Server(mutableMapOf("/rpc/unseen_invite_rewards" to (200 to rewardRow)))
        val invites = manager(this, server)
        invites.accountChanged(me, ready = false)
        invites.refreshRewards()
        val shown = invites.celebration.value!!

        server.answers["/rpc/unseen_invite_rewards"] = 200 to "[]"
        server.events.clear()
        invites.finishCelebration(shown)
        assertNull("the sheet closes at once", invites.celebration.value)
        advanceUntilIdle()

        assertEquals(
            listOf("/rpc/mark_invite_rewards_seen", "/functions/v1/grant-invite-rewards", "/rpc/unseen_invite_rewards", "/rpc/my_invite"),
            server.events,
        )
        assertEquals(json("""{"grant_ids":["$grant"]}"""), server.body("/rpc/mark_invite_rewards_seen"))
        assertNull(invites.celebration.value)
    }

    @Test fun closingTheSheetWithoutTheButtonLeavesTheRewardUnseen() = runTest {
        val server = Server(mutableMapOf("/rpc/unseen_invite_rewards" to (200 to rewardRow)))
        val invites = manager(this, server)
        invites.accountChanged(me, ready = false)
        invites.refreshRewards()
        server.events.clear()

        invites.dismissCelebration()
        advanceUntilIdle()
        assertNull(invites.celebration.value)
        assertTrue("nothing is marked seen", server.events.isEmpty())

        invites.refreshRewards()
        assertEquals("it comes back with the next refresh", UUID.fromString(grant), invites.celebration.value?.id)
    }

    @Test fun aPublishedPostLooksForARewardTwoSecondsLater() = runTest {
        val server = Server()
        val invites = manager(this, server)
        invites.accountChanged(me, ready = false)

        invites.postPublished()
        runCurrent()
        advanceTimeBy(1_999)
        assertTrue(server.seen.isEmpty())
        advanceTimeBy(2)
        assertEquals("/functions/v1/grant-invite-rewards", server.events.first())
    }

    // ---- Sharing and search -----------------------------------------------------------------

    @Test fun shareUrlCarriesTheCodeOnlyOnYourOwnPostsUnderTheLimit() = runTest {
        val mine = video(id = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e"), author = me)
        val theirs = video(author = other)
        val server = Server(mutableMapOf("/rpc/my_invite" to (200 to summaryRow)))
        val invites = manager(this, server)

        invites.accountChanged(me, ready = false)
        assertEquals("no summary yet", mine.watchUrl, invites.shareUrl(mine))

        invites.loadSummary()
        assertEquals("https://handstrudel.com/watch?v=0f8fad5b-d9cb-469f-a165-70867728950e&invite=ABCD2345", invites.shareUrl(mine))
        assertEquals(theirs.watchUrl, invites.shareUrl(theirs))

        server.answers["/rpc/my_invite"] = 200 to cappedRow
        invites.loadSummary()
        assertEquals("past the limit the link is plain", mine.watchUrl, invites.shareUrl(mine))
    }

    @Test fun introducerSearchQueriesProfilesByPrefix() = runTest {
        val server = Server(mutableMapOf(
            "/profiles" to (200 to """[{"id":"$other","username":"maya","display_name":"Maya B","avatar_key":null}]"""),
        ))
        val invites = manager(this, server)
        invites.accountChanged(me, ready = false)

        assertTrue(invites.searchIntroducers("m").isEmpty())
        assertTrue(invites.searchIntroducers("@ ").isEmpty())
        assertTrue("fewer than two characters never reach the server", server.seen.isEmpty())

        val found = invites.searchIntroducers("@Ma")
        assertEquals(listOf(IntroducerCandidate(other, "maya", "Maya B")), found)
        val request = server.seen.single()
        assertEquals("/profiles", request.path)
        assertEquals("GET", request.method)
        assertEquals("id,username,display_name,avatar_key", request.query("select"))
        assertEquals("ilike.ma%", request.query("username"))
        assertEquals("neq.aaaaaaaa-0000-4000-8000-000000000001", request.query("id"))
        assertEquals("username.asc.nullslast", request.query("order"))
        assertEquals("8", request.query("limit"))

        server.answers["/profiles"] = 500 to "{}"
        assertTrue("a failed search shows nothing", invites.searchIntroducers("maya").isEmpty())
    }
}
