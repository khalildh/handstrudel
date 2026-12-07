package com.handstrudel.aisong

import java.util.UUID

/**
 * The pure coordinator of a tap on the draft button (docs/ai-songs.md 2.5). No UI types and no
 * service calls of its own: [AISongTapRunner] drives it with injected functions, and it only
 * ever asks for `ai_song_status` until the player presses the agree button.
 */
object AISongFlow {
    /** Where one step of the tap ends. */
    sealed interface Step {
        /** An alert titled "AI song" with [message]; the tap ends. */
        data class Alert(val message: String) : Step
        /** Stop without a word (sign-in closed, feature not available). */
        data object Stop : Step
        /** Present the existing sign-in sheet. */
        data object SignIn : Step
        /** Refresh `status` and wait for it. */
        data object Refresh : Step
        /** The flow sheet, on [page]. */
        data class Sheet(val page: Page) : Step
    }

    /** The pages of the one flow sheet (2.5 steps 5 and 7 to 9, and the job screen). */
    sealed interface Page {
        data class ActiveElsewhere(val jobId: UUID) : Page
        data object Consent : Page
        data object Plus : Page
        data object Create : Page
        data class Job(val jobId: UUID) : Page
    }

    /**
     * Steps 1 and 2: eligibility, then today's capacity, both before sign-in. [eligibility] is
     * [AISongEligibility.evaluate]'s answer for this take.
     */
    fun beforeAccount(eligibility: AISongEligibility.Result, status: AISongStatus): Step? {
        if (eligibility is AISongEligibility.Result.Blocked) return Step.Alert(eligibility.message)
        if (status.dailyCapacityFull) return Step.Alert(AISongText.dailyFull(status.dailyResetsAt))
        return null
    }

    /** Step 3: signed out, or signed in without a finished profile → sign in. */
    fun account(signedIn: Boolean, needsProfileSetup: Boolean): Step? =
        if (!signedIn || needsProfileSetup) Step.SignIn else null

    /**
     * Steps 4 to 9, on the fresh answer ([fresh] null: the refresh failed). [hasPlus] is the
     * device's purchase state; it only chooses the page (2.7).
     */
    fun afterRefresh(fresh: AISongStatus?, draftId: UUID, hasPlus: Boolean): Step {
        val status = fresh ?: return Step.Alert(AISongText.STATUS_FAILED)
        if (!status.available || !status.signedIn) return Step.Stop
        status.activeJob?.let { active ->
            return if (active.sourceId == draftId) Step.Sheet(Page.Job(active.id)) else Step.Sheet(Page.ActiveElsewhere(active.id))
        }
        if (status.dailyCapacityFull) return Step.Alert(AISongText.dailyFull(status.dailyResetsAt))
        val allowance = status.allowance
        if (allowance != null && allowance.remaining <= 0) return Step.Alert(AISongText.allowanceLine(allowance))
        return Step.Sheet(afterConsent(status, hasPlus, consentAccepted = status.consent?.accepted == true))
    }

    /**
     * Steps 7 to 9: consent, then the HandStrudel+ page, then the create page. The HandStrudel+
     * page only once the free AI song is used (2.7, [AISongPlusGate]).
     */
    fun afterConsent(status: AISongStatus, hasPlus: Boolean, consentAccepted: Boolean): Page = when {
        !consentAccepted -> Page.Consent
        AISongPlusGate.showsPlusPage(status, hasPlus) -> Page.Plus
        else -> Page.Create
    }
}

/**
 * Runs one tap through [AISongFlow] (2.5). Every effect is injected, so the order and the
 * "no call but status before agreeing" rule are unit tested.
 */
class AISongTapRunner(
    private val status: () -> AISongStatus?,
    private val eligibility: (AISongSourceSpec?) -> AISongEligibility.Result,
    private val signedIn: () -> Boolean,
    private val needsProfileSetup: () -> Boolean,
    /** Presents sign-in and returns when it closes. */
    private val presentSignIn: suspend () -> Unit,
    /** One refresh of `ai_song_status`; null when it failed. */
    private val refresh: suspend () -> AISongStatus?,
    private val hasPlus: () -> Boolean,
) {
    suspend fun run(draftId: UUID): AISongFlow.Step {
        val current = status() ?: return AISongFlow.Step.Stop
        AISongFlow.beforeAccount(eligibility(current.source), current)?.let { return it }
        if (AISongFlow.account(signedIn(), needsProfileSetup()) != null) {
            presentSignIn()
            if (!signedIn() || needsProfileSetup()) return AISongFlow.Step.Stop
        }
        val fresh = refresh()
        // The take's length is checked again against the fresh limits.
        if (fresh != null) {
            val again = eligibility(fresh.source)
            if (again is AISongEligibility.Result.Blocked) return AISongFlow.Step.Alert(again.message)
        }
        return AISongFlow.afterRefresh(fresh, draftId, hasPlus())
    }
}
