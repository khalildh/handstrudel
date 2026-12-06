package com.handstrudel.social.moderation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/**
 * iOS `ModerationAccess`: whether the signed-in account may see Profile → Moderation
 * (1.0.2 #119). Owner: growth. Main-thread confined like the iOS class.
 *
 * [check] is `ModerationService.isModerator` (never throws, false on failure).
 */
class ModerationAccess(private val check: suspend () -> Boolean) {
    private val _isModerator = MutableStateFlow(false)
    val isModerator: StateFlow<Boolean> = _isModerator

    private var account: UUID? = null

    /**
     * iOS `refresh(signedIn:)`, run from the profile screen whenever the account changes.
     * The row disappears at once when the account changes or signs out, and an answer that
     * arrives for an account that is no longer signed in is dropped.
     */
    suspend fun refresh(userId: UUID?) {
        if (userId != account) {
            account = userId
            _isModerator.value = false
        }
        if (userId == null) return
        val result = check()
        if (account == userId) _isModerator.value = result
    }
}
