package com.handstrudel.aisong

/**
 * One free AI song per account, then HandStrudel+ (docs/ai-songs.md 2.3, 2.5 step 8, 2.7, 15.12
 * and 15.14). Pure JVM: it only decides; the screens map each answer to text from resources.
 * The same decision as iOS `AISongPlusOffer`.
 *
 * The device's purchase state (`hasPlus`, the `plus_features` subscription entitlement; the
 * one-time Pro purchase does not count) only chooses what is shown. The server decides at
 * `create`. `status.plus_active` is display information and is never used here (2.7).
 */
object AISongPlusGate {
    /** What the HandStrudel+ rule means for the next AI song. */
    sealed interface Gate {
        /**
         * `requires_plus` is off, or the player is signed out (the signed-out answer says nothing
         * about the account they will sign in with): nothing about HandStrudel+; the month's
         * allowance line.
         */
        data object NotRequired : Gate

        /** HandStrudel+ is required and the device says the player has it: the allowance line. */
        data object Member : Gate

        /**
         * HandStrudel+ is required, the device says no, and [remaining] free AI songs are left
         * (`free_remaining > 0`): the "1 free AI song" badge, the free note in place of the
         * allowance line, and no HandStrudel+ page.
         */
        data class Free(val remaining: Int) : Gate

        /**
         * HandStrudel+ is required, the device says no and no free AI song is left: the PLUS
         * capsule and the HandStrudel+ page. [usedFree] is true only when the answer carried a
         * valid `free_remaining` (it is 0); false for an older server without the key, so the app
         * never says "You've used your free AI song" when it cannot know that.
         */
        data class PlusNeeded(val usedFree: Boolean) : Gate
    }

    fun gate(status: AISongStatus, hasPlus: Boolean): Gate = when {
        !status.signedIn || !status.requiresPlus -> Gate.NotRequired
        hasPlus -> Gate.Member
        status.freeRemaining > 0 -> Gate.Free(status.freeRemaining)
        else -> Gate.PlusNeeded(usedFree = status.freeRemainingKnown)
    }

    /** 2.5 step 8: the HandStrudel+ page is shown only when no free AI song is left. */
    fun showsPlusPage(status: AISongStatus, hasPlus: Boolean): Boolean = gate(status, hasPlus) is Gate.PlusNeeded

    /** What the draft button carries next to its title (2.3). */
    sealed interface Badge {
        /** "PLUS", read by TalkBack as "Needs HandStrudel+". */
        data object Plus : Badge

        /** "1 free AI song" ("{n} free AI songs"), read as the same text. */
        data class Free(val remaining: Int) : Badge
    }

    /**
     * 2.3: the badge on the draft button. None without an answer, signed out (the account the
     * player signs in with decides), when HandStrudel+ is not required, or for a member.
     */
    fun badge(status: AISongStatus?, hasPlus: Boolean): Badge? = when (val g = status?.let { gate(it, hasPlus) }) {
        is Gate.Free -> Badge.Free(g.remaining)
        is Gate.PlusNeeded -> Badge.Plus
        else -> null
    }

    /** The account line of the create page, the library and a failed job (2.7, 2.8). */
    sealed interface AccountLine {
        /** The month's allowance line of 2.8 (`ai-song-allowance`). */
        data class Allowance(val allowance: AISongAllowance) : AccountLine

        /**
         * "Your first AI song is free. After that, AI songs come with HandStrudel+."
         * (`ai-song-free-note`).
         */
        data class Free(val remaining: Int) : AccountLine
    }

    /**
     * The free note while a free AI song is left, else the allowance line; null without an
     * allowance, and when HandStrudel+ is needed, where a month's count would mislead (as iOS).
     */
    fun accountLine(status: AISongStatus, hasPlus: Boolean): AccountLine? = when (val g = gate(status, hasPlus)) {
        is Gate.Free -> AccountLine.Free(g.remaining)
        is Gate.PlusNeeded -> null
        Gate.NotRequired, Gate.Member -> status.allowance?.let { AccountLine.Allowance(it) }
    }

    /**
     * The HandStrudel+ page's first line, "You've used your free AI song. HandStrudel+ includes
     * {limit} AI songs a month.", only when the server said the free AI song is used. Otherwise
     * (an older server, or `free_creations` 0) the page shows only `copy.plus_note`.
     */
    fun saysFreeUsed(status: AISongStatus?): Boolean =
        status != null && status.signedIn && status.requiresPlus && status.freeRemainingKnown && status.freeRemaining == 0

    /** What `create` answering `PLUS_REQUIRED` leads to (2.7, 2.15). */
    enum class PlusRequired {
        /**
         * The device says HandStrudel+ but the server found none: stay on the create page with
         * "isn't linked to this account yet" and a button to the store.
         */
        NOT_LINKED,

        /**
         * The device says no HandStrudel+ (the free AI song was used meanwhile, for example on
         * another device): refresh `status`, show the HandStrudel+ page and announce "You've used
         * your free AI song."
         */
        SHOW_PLUS_PAGE,
    }

    fun onPlusRequired(hasPlus: Boolean): PlusRequired = if (hasPlus) PlusRequired.NOT_LINKED else PlusRequired.SHOW_PLUS_PAGE

    /** The default number of AI songs a HandStrudel+ member makes a month, when `allowance` is unknown. */
    const val DEFAULT_MEMBER_LIMIT = 5

    /**
     * The monthly number named on the HandStrudel+ page: `allowance.limit` (the server's
     * `monthly_allowance`, 5 by default), else [DEFAULT_MEMBER_LIMIT].
     */
    fun memberLimit(status: AISongStatus?): Int = status?.allowance?.limit?.takeIf { it > 0 } ?: DEFAULT_MEMBER_LIMIT
}
