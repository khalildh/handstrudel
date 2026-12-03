package com.handstrudel.store

/**
 * iOS `StreakThemeLoan` (`Social/DailySound.swift`): a HandStrudel+ hand theme lent for a week
 * by a 7-day daily-sound streak (1.0.2 #112, seam S4). Owner: store. Discovery builds it from
 * the server's grant and hands it over with `StoreGate.setStreakThemeLoan`.
 *
 * [expiresAtElapsedMs] is on `SystemClock.elapsedRealtime()` (iOS `systemUptime`), computed by
 * discovery from the server's `server_now`, so changing the device clock cannot extend a loan.
 */
data class StreakThemeLoan(val themeId: String, val expiresAtElapsedMs: Long) {
    fun isActive(themeId: String, nowElapsedMs: Long): Boolean =
        themeId == this.themeId && nowElapsedMs < expiresAtElapsedMs
}
