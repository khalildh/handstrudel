package com.handstrudel.aisong

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.util.UUID

/** The tap order of docs/ai-songs.md 2.5, with every effect faked. */
class AISongFlowTest {
    private val draft = AISongFixtures.DRAFT_ID
    private val signedIn = AISongFixtures.status("status_signed_in")
    private val signedOut = AISongFixtures.status("status_signed_out_available")

    private class Harness(
        var current: AISongStatus?,
        var fresh: () -> AISongStatus,
        var isSignedIn: Boolean = true,
        var profileMissing: Boolean = false,
        var plus: Boolean = false,
        var eligibility: (AISongSourceSpec?) -> AISongEligibility.Result = { AISongEligibility.Result.Allowed },
        var signInResult: () -> Unit = {},
    ) {
        val service = FakeAISongService()
        var signInShown = 0

        fun runner() = AISongTapRunner(
            status = { current },
            eligibility = { eligibility(it) },
            signedIn = { isSignedIn },
            needsProfileSetup = { profileMissing },
            presentSignIn = { signInShown += 1; signInResult() },
            refresh = {
                service.onStatus = fresh
                runCatching { service.status() }.getOrNull()
            },
            hasPlus = { plus },
        )

        fun run(draftId: UUID) = runBlocking { runner().run(draftId) }
    }

    @Test fun noAnswerStops() {
        val h = Harness(current = null, fresh = { signedIn })
        assertEquals(AISongFlow.Step.Stop, h.run(draft))
        assertEquals(emptyList<String>(), h.service.calls)
    }

    @Test fun anIneligibleTakeIsTheFirstCheck() {
        val h = Harness(current = signedOut, fresh = { signedIn }, isSignedIn = false, eligibility = { AISongEligibility.Result.Blocked(AISongText.LEARN) })
        assertEquals(AISongFlow.Step.Alert(AISongText.LEARN), h.run(draft))
        assertEquals("no sign-in for a take that can't be used", 0, h.signInShown)
        assertEquals(emptyList<String>(), h.service.calls)
    }

    @Test fun aFullDayIsSaidBeforeSignIn() {
        val full = signedOut.copy(dailyCapacityFull = true, dailyResetsAt = null)
        val h = Harness(current = full, fresh = { signedIn }, isSignedIn = false)
        assertEquals(AISongFlow.Step.Alert(AISongText.dailyFull(null)), h.run(draft))
        assertEquals(0, h.signInShown)
    }

    @Test fun signInThatClosesStopsWithoutAWord() {
        val h = Harness(current = signedOut, fresh = { signedIn }, isSignedIn = false)
        assertEquals(AISongFlow.Step.Stop, h.run(draft))
        assertEquals(1, h.signInShown)
        assertEquals(emptyList<String>(), h.service.calls)
    }

    @Test fun aMissingProfileAlsoAsksToSignIn() {
        val h = Harness(current = signedIn, fresh = { signedIn }, profileMissing = true)
        h.signInResult = { h.profileMissing = false }
        assertEquals(AISongFlow.Step.Sheet(AISongFlow.Page.Create), h.run(draft))
        assertEquals(1, h.signInShown)
    }

    @Test fun signingInThenRefreshesAndOpensConsentForAFirstUse() {
        val h = Harness(current = signedOut, fresh = { AISongFixtures.status("status_signed_in_first_use") }, isSignedIn = false)
        h.signInResult = { h.isSignedIn = true }
        assertEquals(AISongFlow.Step.Sheet(AISongFlow.Page.Consent), h.run(draft))
        assertEquals("nothing but status until the player agrees", listOf("status"), h.service.calls)
    }

    @Test fun aFailedRefreshSaysSo() {
        val h = Harness(current = signedIn, fresh = { throw AISongException(null) })
        assertEquals(AISongFlow.Step.Alert(AISongText.STATUS_FAILED), h.run(draft))
    }

    @Test fun switchedOffMeanwhileStops() {
        val h = Harness(current = signedIn, fresh = { AISongFixtures.status("status_signed_in_off_with_library") })
        assertEquals(AISongFlow.Step.Stop, h.run(draft))
    }

    @Test fun anActiveJobOpensItOrSaysAnotherIsInTheMaking() {
        val making = AISongFixtures.status("status_signed_in_making")
        val h = Harness(current = signedIn, fresh = { making })
        assertEquals(AISongFlow.Step.Sheet(AISongFlow.Page.Job(AISongFixtures.JOB_ID)), h.run(draft))
        assertEquals(AISongFlow.Step.Sheet(AISongFlow.Page.ActiveElsewhere(AISongFixtures.JOB_ID)), h.run(UUID.randomUUID()))
    }

    @Test fun aFullDayOrAUsedAllowanceIsAnAlert() {
        val full = signedIn.copy(dailyCapacityFull = true)
        assertEquals(AISongFlow.Step.Alert(AISongText.dailyFull(full.dailyResetsAt)), Harness(current = signedIn, fresh = { full }).run(draft))
        val used = signedIn.copy(allowance = signedIn.allowance!!.copy(used = 3, remaining = 0))
        assertEquals(AISongFlow.Step.Alert(AISongText.allowanceLine(used.allowance!!)), Harness(current = signedIn, fresh = { used }).run(draft))
    }

    @Test fun theLengthIsCheckedAgainAgainstTheFreshLimits() {
        val shorter = signedIn.copy(source = signedIn.source!!.copy(maxSeconds = 20.0))
        val h = Harness(current = signedIn, fresh = { shorter })
        h.eligibility = { s -> if (s != null && s.maxSeconds < 40) AISongEligibility.Result.Blocked(AISongText.tooLong(s.maxSeconds)) else AISongEligibility.Result.Allowed }
        assertEquals(AISongFlow.Step.Alert(AISongText.tooLong(20.0)), h.run(draft))
    }

    @Test fun consentThenPlusThenCreate() {
        val needsPlus = signedIn.copy(requiresPlus = true)
        assertEquals(AISongFlow.Step.Sheet(AISongFlow.Page.Plus), Harness(current = signedIn, fresh = { needsPlus }).run(draft))
        assertEquals(AISongFlow.Step.Sheet(AISongFlow.Page.Create), Harness(current = signedIn, fresh = { needsPlus }, plus = true).run(draft))
        assertEquals(AISongFlow.Step.Sheet(AISongFlow.Page.Create), Harness(current = signedIn, fresh = { signedIn }).run(draft))

        assertEquals(AISongFlow.Page.Consent, AISongFlow.afterConsent(needsPlus, hasPlus = true, consentAccepted = false))
        assertEquals(AISongFlow.Page.Plus, AISongFlow.afterConsent(needsPlus, hasPlus = false, consentAccepted = true))
        assertEquals(AISongFlow.Page.Create, AISongFlow.afterConsent(signedIn, hasPlus = false, consentAccepted = true))
    }

    @Test fun beforeAccountAndAccountSteps() {
        assertNull(AISongFlow.beforeAccount(AISongEligibility.Result.Allowed, signedOut))
        assertEquals(AISongFlow.Step.SignIn, AISongFlow.account(signedIn = false, needsProfileSetup = false))
        assertEquals(AISongFlow.Step.SignIn, AISongFlow.account(signedIn = true, needsProfileSetup = true))
        assertNull(AISongFlow.account(signedIn = true, needsProfileSetup = false))
        val resets = Instant.parse("2026-12-11T00:00:00Z")
        assertEquals(
            AISongFlow.Step.Alert(AISongText.dailyFull(resets)),
            AISongFlow.beforeAccount(AISongEligibility.Result.Allowed, signedOut.copy(dailyCapacityFull = true)),
        )
    }
}
