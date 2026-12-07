package com.handstrudel.aisong

/**
 * One free AI song per account, then HandStrudel+ (docs/ai-songs.md 2.3, 2.5 step 8, 2.7, 2.15
 * and 15.13). Pure JVM: it only decides; the screens map each answer to text from resources.
 *
 * The device's purchase state ([hasPlus], the `plus_features` subscription entitlement; the
 * one-time Pro purchase does not count) only chooses what is shown. The server decides at
 * `create`. `status.plus_active` is display information and is never used here (2.7).
 */
object AISongPlusGate {
    /** What the HandStrudel+ rule means for the next AI song. */
    enum class Gate {
        /** `requires_plus` is off: nothing about HandStrudel+ is shown; the month's allowance line. */
        NOT_REQUIRED,

        /** HandStrudel+ is required and the device says the player has it: the allowance line. */
        MEMBER,

        /**
         * HandStrudel+ is required, the device says no, and a free AI song is left
         * (`free_remaining > 0`): no HandStrudel+ page, no PLUS capsule; the create page says
         * "1 free AI song" instead of the allowance line.
         */
        FREE,

        /**
         * HandStrudel+ is required, the device says no and the free AI song is used
         * (`free_remaining == 0`): the HandStrudel+ page before the create page.
         */
        PLUS_NEEDED,
    }

    fun gate(status: AISongStatus, hasPlus: Boolean): Gate = when {
        !status.requiresPlus -> Gate.NOT_REQUIRED
        hasPlus -> Gate.MEMBER
        status.freeRemaining > 0 -> Gate.FREE
        else -> Gate.PLUS_NEEDED
    }

    /** 2.5 step 8: the HandStrudel+ page is shown only once the free AI song is used. */
    fun showsPlusPage(status: AISongStatus, hasPlus: Boolean): Boolean = gate(status, hasPlus) == Gate.PLUS_NEEDED

    /**
     * 2.3: the small PLUS capsule on the draft button. Only for a signed-in account whose free AI
     * song is used: a signed-out answer carries no `free_remaining` (it reads as 0), and the
     * account the player signs in with may still have its free AI song.
     */
    fun showsCapsule(status: AISongStatus?, hasPlus: Boolean): Boolean =
        status != null && status.signedIn && gate(status, hasPlus) == Gate.PLUS_NEEDED

    /** What `create` answering `PLUS_REQUIRED` leads to (2.7, 2.15). */
    enum class PlusRequired {
        /**
         * The device says HandStrudel+ but the server found none: stay on the create page with
         * "isn't linked to this account yet" and a button to the store.
         */
        NOT_LINKED,

        /**
         * The device says no HandStrudel+ (the free AI song was used meanwhile, for example on
         * another device): refresh `status` and show the HandStrudel+ page.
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
