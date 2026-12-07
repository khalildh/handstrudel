package com.handstrudel.aisong

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One free AI song per account, then HandStrudel+ (docs/ai-songs.md 2.3, 2.5 step 8, 2.7, 4.2,
 * 15.12 and 15.14): decoding `free_remaining` and `plus_active` from the shared contract fixtures
 * and leniently, and the pure decisions of [AISongPlusGate] and [AISongFlow].
 *
 * The lenient decoding cases are the shared table `status-lenient-cases.json` next to
 * `contract-v1.json`, which iOS is to read too: the same inputs must give the same values there.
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
        assertEquals(listOf(true, 1, true, false), listOf(freeTrial.requiresPlus, freeTrial.freeRemaining, freeTrial.freeRemainingKnown, freeTrial.plusActive))
        assertEquals(listOf(true, 0, true, false), listOf(freeUsed.requiresPlus, freeUsed.freeRemaining, freeUsed.freeRemainingKnown, freeUsed.plusActive))
        assertEquals(listOf(true, 0, true, true), listOf(member.requiresPlus, member.freeRemaining, member.freeRemainingKnown, member.plusActive))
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
            assertFalse(name, status.freeRemainingKnown)
            assertFalse(name, status.plusActive)
        }
        // A signed-in answer from a server before 20261207000200 has neither key.
        val older = AISongStatus.decode(AISongFixtures["status_signed_in_free_trial"].with("free_remaining", null).with("plus_active", null))!!
        assertTrue(older.available)
        assertEquals(0, older.freeRemaining)
        assertFalse(older.freeRemainingKnown)
        assertFalse(older.plusActive)
    }

    @Test fun theSharedLenientTableCoversEveryShape() {
        // The union of both platforms' cases (15.14): a row is added once, in the JSON.
        assertEquals(12, cases("free_remaining").size)
        assertEquals(8, cases("plus_active").size)
    }

    @Test fun freeRemainingIsLenient() {
        forEachCase("free_remaining") { label, decoded, reads ->
            assertEquals(label, reads["free_remaining"]!!.jsonPrimitive.int, decoded.freeRemaining)
            assertEquals(label, reads["known"]!!.jsonPrimitive.boolean, decoded.freeRemainingKnown)
            assertTrue("$label never fails the answer", decoded.available)
            assertTrue(label, decoded.requiresPlus)
        }
    }

    @Test fun plusActiveIsLenient() {
        forEachCase("plus_active") { label, decoded, reads ->
            assertEquals(label, reads["plus_active"]!!.jsonPrimitive.boolean, decoded.plusActive)
            assertTrue("$label never fails the answer", decoded.available)
        }
    }

    private fun cases(key: String): List<JsonObject> = LENIENT[key]!!.jsonObject["cases"]!!.jsonArray.map { it.jsonObject }

    private fun forEachCase(key: String, check: (String, AISongStatus, JsonObject) -> Unit) {
        val base = AISongFixtures[LENIENT[key]!!.jsonObject["fixture"]!!.jsonPrimitive.content]
        for (case in cases(key)) {
            val missing = case["missing"]?.jsonPrimitive?.boolean == true
            val value: JsonElement? = if (missing) null else case["value"]!!
            val label = "$key ${if (missing) "missing" else value.toString()}"
            val decoded = AISongStatus.decode(base.with(key, value)) ?: error("$label did not decode")
            check(label, decoded, case["reads"]!!.jsonObject)
        }
    }

    // ---- The gate (2.7) ----

    @Test fun theGate() {
        val none = AISongPlusGate.Gate.NotRequired
        assertEquals(none, AISongPlusGate.gate(notRequired, hasPlus = false))
        assertEquals(none, AISongPlusGate.gate(notRequired, hasPlus = true))
        // requires_plus off: a stray free_remaining changes nothing.
        assertEquals(none, AISongPlusGate.gate(notRequired.copy(freeRemaining = 1), hasPlus = false))
        // Signed out: nothing about HandStrudel+; the account signed in with decides (as iOS).
        assertTrue(signedOut.requiresPlus)
        assertEquals(none, AISongPlusGate.gate(signedOut, hasPlus = false))

        assertEquals(AISongPlusGate.Gate.Free(1), AISongPlusGate.gate(freeTrial, hasPlus = false))
        assertEquals(AISongPlusGate.Gate.Free(2), AISongPlusGate.gate(freeTrial.copy(freeRemaining = 2), hasPlus = false))
        assertEquals("the device's membership wins over the free label", AISongPlusGate.Gate.Member, AISongPlusGate.gate(freeTrial, hasPlus = true))

        assertEquals(AISongPlusGate.Gate.PlusNeeded(usedFree = true), AISongPlusGate.gate(freeUsed, hasPlus = false))
        assertEquals(AISongPlusGate.Gate.Member, AISongPlusGate.gate(freeUsed, hasPlus = true))
        // plus_active is display only: never gated on (2.7).
        assertEquals(AISongPlusGate.Gate.PlusNeeded(usedFree = true), AISongPlusGate.gate(member, hasPlus = false))
        assertEquals(AISongPlusGate.Gate.Free(1), AISongPlusGate.gate(member.copy(freeRemaining = 1), hasPlus = false))
        assertEquals(AISongPlusGate.Gate.Member, AISongPlusGate.gate(member, hasPlus = true))
    }

    @Test fun withoutAKnownFreeRemainingThePlusPageDoesNotSayItWasUsed() {
        // An older server (no key) with requires_plus on.
        val older = AISongStatus.decode(AISongFixtures["status_signed_in_free_trial"].with("free_remaining", null))!!
        assertEquals(AISongPlusGate.Gate.PlusNeeded(usedFree = false), AISongPlusGate.gate(older, hasPlus = false))
        assertTrue(AISongPlusGate.showsPlusPage(older, hasPlus = false))
        assertEquals(AISongPlusGate.Badge.Plus, AISongPlusGate.badge(older, hasPlus = false))
        assertFalse(AISongPlusGate.saysFreeUsed(older))
        // A bad value reads the same as a missing key.
        val bad = AISongStatus.decode(AISongFixtures["status_signed_in_free_trial"].with("free_remaining", JsonPrimitive("0")))!!
        assertEquals(AISongPlusGate.Gate.PlusNeeded(usedFree = false), AISongPlusGate.gate(bad, hasPlus = false))
        assertFalse(AISongPlusGate.saysFreeUsed(bad))
        // free_creations 0 ("HandStrudel+ only", 5.3) answers free_remaining 0 like a used free
        // AI song; the answer cannot tell them apart, so it reads as used (as iOS).
        assertTrue(AISongPlusGate.saysFreeUsed(freeUsed))
        assertTrue(AISongPlusGate.saysFreeUsed(member))
        assertFalse(AISongPlusGate.saysFreeUsed(freeTrial))
        assertFalse(AISongPlusGate.saysFreeUsed(notRequired))
        assertFalse(AISongPlusGate.saysFreeUsed(signedOut))
        assertFalse(AISongPlusGate.saysFreeUsed(null))
    }

    @Test fun thePlusPageOnlyOnceTheFreeSongIsUsed() {
        assertFalse(AISongPlusGate.showsPlusPage(freeTrial, hasPlus = false))
        assertTrue(AISongPlusGate.showsPlusPage(freeUsed, hasPlus = false))
        assertFalse(AISongPlusGate.showsPlusPage(freeUsed, hasPlus = true))
        assertFalse(AISongPlusGate.showsPlusPage(notRequired, hasPlus = false))
    }

    @Test fun theBadge() {
        assertNull("no status, no badge", AISongPlusGate.badge(null, hasPlus = false))
        assertEquals(AISongPlusGate.Badge.Free(1), AISongPlusGate.badge(freeTrial, hasPlus = false))
        assertEquals(AISongPlusGate.Badge.Free(2), AISongPlusGate.badge(freeTrial.copy(freeRemaining = 2), hasPlus = false))
        assertNull("a member sees no badge", AISongPlusGate.badge(freeTrial, hasPlus = true))
        assertEquals(AISongPlusGate.Badge.Plus, AISongPlusGate.badge(freeUsed, hasPlus = false))
        assertNull(AISongPlusGate.badge(freeUsed, hasPlus = true))
        assertNull(AISongPlusGate.badge(notRequired, hasPlus = false))
        // Signed out, requires_plus defaults to true and free_remaining reads 0, but the account
        // the player signs in with may still have its free AI song: no badge at all.
        assertEquals(0, signedOut.freeRemaining)
        assertNull(AISongPlusGate.badge(signedOut, hasPlus = false))
        assertNull(AISongPlusGate.badge(AISongFixtures.status("status_signed_out_unavailable"), hasPlus = false))
    }

    @Test fun theAccountLine() {
        assertEquals(AISongPlusGate.AccountLine.Free(1), AISongPlusGate.accountLine(freeTrial, hasPlus = false))
        assertEquals(AISongPlusGate.AccountLine.Free(2), AISongPlusGate.accountLine(freeTrial.copy(freeRemaining = 2), hasPlus = false))
        assertEquals(AISongPlusGate.AccountLine.Allowance(freeTrial.allowance!!), AISongPlusGate.accountLine(freeTrial, hasPlus = true))
        // HandStrudel+ needed: no line (a month's count would mislead), as iOS.
        assertNull(AISongPlusGate.accountLine(freeUsed, hasPlus = false))
        assertEquals(AISongPlusGate.AccountLine.Allowance(freeUsed.allowance!!), AISongPlusGate.accountLine(freeUsed, hasPlus = true))
        assertEquals(AISongPlusGate.AccountLine.Allowance(notRequired.allowance!!), AISongPlusGate.accountLine(notRequired, hasPlus = false))
        assertNull(AISongPlusGate.accountLine(notRequired.copy(allowance = null), hasPlus = false))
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
        /** The shared lenient-decoding table (15.14), read from the repository like the fixtures. */
        val LENIENT: JsonObject by lazy {
            val path = "supabase/functions/_shared/ai-songs/status-lenient-cases.json"
            var dir: java.io.File? = java.io.File(System.getProperty("user.dir")).absoluteFile
            while (dir != null && !java.io.File(dir, path).isFile) dir = dir.parentFile
            val file = java.io.File(dir ?: error("$path not found"), path)
            AISongContract.json.parseToJsonElement(file.readText()).jsonObject
        }
    }
}
