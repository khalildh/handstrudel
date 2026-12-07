package com.handstrudel.aisong

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One free AI song per account, then HandStrudel+ (docs/ai-songs.md 2.3, 2.5 step 8, 2.7, 4.2
 * and 15.13): decoding `free_remaining` and `plus_active` from the shared contract fixtures and
 * leniently, and the pure decisions of [AISongPlusGate] and [AISongFlow].
 *
 * The lenient decoding cases ([FREE_REMAINING_CASES], [PLUS_ACTIVE_CASES]) are the parity table
 * for iOS: the same inputs must give the same values there.
 */
class AISongFreeTrialTest {
    private val freeTrial = AISongFixtures.status("status_signed_in_free_trial")
    private val freeUsed = AISongFixtures.status("status_signed_in_free_used")
    private val member = AISongFixtures.status("status_signed_in_plus_member")
    private val notRequired = AISongFixtures.status("status_signed_in")
    private val signedOut = AISongFixtures.status("status_signed_out_available")

    private fun JsonObject.with(key: String, value: JsonElement?): JsonObject =
        JsonObject(if (value == null) this - key else this + (key to value))

    // ---- Decoding (4.2) ----

    @Test fun theFixturesDecode() {
        assertEquals(listOf(true, 1, false), listOf(freeTrial.requiresPlus, freeTrial.freeRemaining, freeTrial.plusActive))
        assertEquals(listOf(true, 0, false), listOf(freeUsed.requiresPlus, freeUsed.freeRemaining, freeUsed.plusActive))
        assertEquals(listOf(true, 0, true), listOf(member.requiresPlus, member.freeRemaining, member.plusActive))
        assertEquals(listOf(false, 0, false), listOf(notRequired.requiresPlus, notRequired.freeRemaining, notRequired.plusActive))
        for (status in listOf(freeTrial, freeUsed, member, notRequired)) assertTrue(status.available)
        assertEquals(5, freeTrial.allowance!!.limit)
    }

    @Test fun signedOutAnswersAndOlderServersReadAsNoneLeftAndNotSeen() {
        for (name in listOf("status_signed_out_available", "status_signed_out_unavailable")) {
            val raw = AISongFixtures[name]
            assertFalse(name, "free_remaining" in raw || "plus_active" in raw)
            val status = AISongFixtures.status(name)
            assertEquals(name, 0, status.freeRemaining)
            assertFalse(name, status.plusActive)
        }
        // A signed-in answer from a server before 20261207000200 has neither key.
        val older = AISongStatus.decode(AISongFixtures["status_signed_in_free_trial"].with("free_remaining", null).with("plus_active", null))!!
        assertTrue(older.available)
        assertEquals(0, older.freeRemaining)
        assertFalse(older.plusActive)
    }

    @Test fun freeRemainingIsLenient() {
        for ((value, expected) in FREE_REMAINING_CASES) {
            val decoded = AISongStatus.decode(AISongFixtures["status_signed_in_free_trial"].with("free_remaining", value))!!
            assertEquals("free_remaining $value", expected, decoded.freeRemaining)
            assertTrue("a bad free_remaining never fails the answer: $value", decoded.available)
        }
    }

    @Test fun plusActiveIsLenient() {
        for ((value, expected) in PLUS_ACTIVE_CASES) {
            val decoded = AISongStatus.decode(AISongFixtures["status_signed_in_plus_member"].with("plus_active", value))!!
            assertEquals("plus_active $value", expected, decoded.plusActive)
            assertTrue("a bad plus_active never fails the answer: $value", decoded.available)
        }
    }

    // ---- The gate (2.7) ----

    @Test fun theGate() {
        assertEquals(AISongPlusGate.Gate.NOT_REQUIRED, AISongPlusGate.gate(notRequired, hasPlus = false))
        assertEquals(AISongPlusGate.Gate.NOT_REQUIRED, AISongPlusGate.gate(notRequired, hasPlus = true))
        // requires_plus off: a stray free_remaining changes nothing.
        assertEquals(AISongPlusGate.Gate.NOT_REQUIRED, AISongPlusGate.gate(notRequired.copy(freeRemaining = 1), hasPlus = false))

        assertEquals(AISongPlusGate.Gate.FREE, AISongPlusGate.gate(freeTrial, hasPlus = false))
        assertEquals(AISongPlusGate.Gate.FREE, AISongPlusGate.gate(freeTrial.copy(freeRemaining = 2), hasPlus = false))
        assertEquals("the device's membership wins over the free label", AISongPlusGate.Gate.MEMBER, AISongPlusGate.gate(freeTrial, hasPlus = true))

        assertEquals(AISongPlusGate.Gate.PLUS_NEEDED, AISongPlusGate.gate(freeUsed, hasPlus = false))
        assertEquals(AISongPlusGate.Gate.MEMBER, AISongPlusGate.gate(freeUsed, hasPlus = true))
        // plus_active is display only: never gated on (2.7).
        assertEquals(AISongPlusGate.Gate.PLUS_NEEDED, AISongPlusGate.gate(member, hasPlus = false))
        assertEquals(AISongPlusGate.Gate.FREE, AISongPlusGate.gate(member.copy(freeRemaining = 1), hasPlus = false))
        assertEquals(AISongPlusGate.Gate.MEMBER, AISongPlusGate.gate(member, hasPlus = true))
    }

    @Test fun thePlusPageOnlyOnceTheFreeSongIsUsed() {
        assertFalse(AISongPlusGate.showsPlusPage(freeTrial, hasPlus = false))
        assertTrue(AISongPlusGate.showsPlusPage(freeUsed, hasPlus = false))
        assertFalse(AISongPlusGate.showsPlusPage(freeUsed, hasPlus = true))
        assertFalse(AISongPlusGate.showsPlusPage(notRequired, hasPlus = false))
    }

    @Test fun theCapsule() {
        assertFalse("no status, no capsule", AISongPlusGate.showsCapsule(null, hasPlus = false))
        assertFalse(AISongPlusGate.showsCapsule(freeTrial, hasPlus = false))
        assertTrue(AISongPlusGate.showsCapsule(freeUsed, hasPlus = false))
        assertFalse(AISongPlusGate.showsCapsule(freeUsed, hasPlus = true))
        assertFalse(AISongPlusGate.showsCapsule(notRequired, hasPlus = false))
        // Signed out, requires_plus defaults to true and free_remaining reads 0, but the account
        // the player signs in with may still have its free AI song.
        assertTrue(signedOut.requiresPlus)
        assertEquals(0, signedOut.freeRemaining)
        assertFalse(AISongPlusGate.showsCapsule(signedOut, hasPlus = false))
    }

    @Test fun plusRequiredFromCreate() {
        assertEquals(AISongPlusGate.PlusRequired.NOT_LINKED, AISongPlusGate.onPlusRequired(hasPlus = true))
        assertEquals(AISongPlusGate.PlusRequired.SHOW_PLUS_PAGE, AISongPlusGate.onPlusRequired(hasPlus = false))
    }

    @Test fun theMonthlyNumberOnThePlusPage() {
        assertEquals(5, AISongPlusGate.memberLimit(freeUsed))
        assertEquals(7, AISongPlusGate.memberLimit(freeUsed.copy(allowance = freeUsed.allowance!!.copy(limit = 7))))
        assertEquals(5, AISongPlusGate.memberLimit(freeUsed.copy(allowance = null)))
        assertEquals(5, AISongPlusGate.memberLimit(freeUsed.copy(allowance = freeUsed.allowance!!.copy(limit = 0))))
        assertEquals(5, AISongPlusGate.memberLimit(null))
    }

    // ---- The tap order (2.5 steps 7 to 9) ----

    @Test fun afterConsentTakesTheFreePathWithoutAPlusPage() {
        assertEquals(AISongFlow.Page.Consent, AISongFlow.afterConsent(freeTrial, hasPlus = false, consentAccepted = false))
        assertEquals(AISongFlow.Page.Create, AISongFlow.afterConsent(freeTrial, hasPlus = false, consentAccepted = true))
        assertEquals(AISongFlow.Page.Plus, AISongFlow.afterConsent(freeUsed, hasPlus = false, consentAccepted = true))
        assertEquals(AISongFlow.Page.Create, AISongFlow.afterConsent(freeUsed, hasPlus = true, consentAccepted = true))
        assertEquals(AISongFlow.Page.Plus, AISongFlow.afterConsent(member, hasPlus = false, consentAccepted = true))
    }

    @Test fun aTapOnTheFreeTrialGoesToConsentThenCreate() {
        assertEquals(AISongFlow.Step.Sheet(AISongFlow.Page.Consent), tap(fresh = freeTrial))
        assertEquals(AISongFlow.Step.Sheet(AISongFlow.Page.Create), tap(fresh = freeTrial.copy(consent = freeTrial.consent!!.copy(accepted = true))))
        assertEquals(AISongFlow.Step.Sheet(AISongFlow.Page.Plus), tap(fresh = freeUsed))
        assertEquals(AISongFlow.Step.Sheet(AISongFlow.Page.Create), tap(fresh = freeUsed, plus = true))
    }

    @Test fun theMonthsAllowanceStillAppliesToTheFreePath() {
        val noneLeft = freeTrial.copy(allowance = freeTrial.allowance!!.copy(used = 5, remaining = 0))
        assertEquals(AISongFlow.Step.Alert(AISongText.allowanceLine(noneLeft.allowance!!)), tap(fresh = noneLeft))
    }

    private fun tap(fresh: AISongStatus, plus: Boolean = false): AISongFlow.Step = runBlocking {
        AISongTapRunner(
            status = { fresh },
            eligibility = { AISongEligibility.Result.Allowed },
            signedIn = { true },
            needsProfileSetup = { false },
            presentSignIn = {},
            refresh = { fresh },
            hasPlus = { plus },
        ).run(AISongFixtures.DRAFT_ID)
    }

    companion object {
        /** `free_remaining` value (null: the key is missing) → what it reads as. iOS parity table. */
        val FREE_REMAINING_CASES: List<Pair<JsonElement?, Int>> = listOf(
            null to 0,
            JsonNull to 0,
            JsonPrimitive(0) to 0,
            JsonPrimitive(1) to 1,
            JsonPrimitive(2) to 2,
            JsonPrimitive(-1) to 0,
            JsonPrimitive(1.5) to 0,
            JsonPrimitive("1") to 0,
            JsonPrimitive(true) to 0,
            JsonObject(emptyMap()) to 0,
            JsonArray(listOf(JsonPrimitive(1))) to 0,
        )

        /** `plus_active` value (null: the key is missing) → what it reads as. iOS parity table. */
        val PLUS_ACTIVE_CASES: List<Pair<JsonElement?, Boolean>> = listOf(
            null to false,
            JsonNull to false,
            JsonPrimitive(true) to true,
            JsonPrimitive(false) to false,
            JsonPrimitive("true") to false,
            JsonPrimitive(1) to false,
            JsonObject(emptyMap()) to false,
        )
    }
}
