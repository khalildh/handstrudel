package com.handstrudel.ui.remote

import com.handstrudel.remote.RemoteValues
import com.handstrudel.remote.UpdateRequirement

// Owner: remote (docs/android-1.0.3-parity.md 1.3 "Update gate"). The decisions and texts of iOS
// `RemoteUpdatesModifier`, `UpdateBanner` and `UpdateRequiredView` (`Views/RemoteUpdateGate.swift`),
// kept out of the composables so they are unit-tested.

object UpdateGateCopy {
    const val BANNER_TITLE = "Update available"
    const val BANNER_FALLBACK = "A new version of HandStrudel is ready."
    const val BANNER_BUTTON = "Update"
    const val BANNER_DISMISS = "Dismiss"
    const val BLOCKER_TITLE = "Update required"
    const val BLOCKER_FALLBACK = "This version of HandStrudel is no longer supported. Update to keep playing."

    /** iOS: "Update on the App Store" (docs/android-1.0.3-parity.md 0.2). */
    const val BLOCKER_BUTTON = "Update on Google Play"

    /** iOS `@AppStorage("remoteUpdateDismissedVersion")`. */
    const val DISMISSED_VERSION_KEY = "remoteUpdateDismissedVersion"

    fun bannerMessage(message: String?): String = message ?: BANNER_FALLBACK
    fun blockerMessage(message: String?): String = message ?: BLOCKER_FALLBACK
}

/**
 * The version the "Update available" banner is shown for, or null for no banner: only while
 * [showsBanner] (false during a session), only for a recommended update, and not for the
 * version the player dismissed (a newer one brings it back).
 */
fun bannerVersion(values: RemoteValues, dismissed: String?, showsBanner: Boolean): String? {
    if (!showsBanner) return null
    val requirement = values.updateRequirement as? UpdateRequirement.Recommended ?: return null
    return requirement.version.takeIf { it != (dismissed ?: "") }
}

/** The blocking "Update required" screen shows whenever the requirement is `Required`, session or not. */
fun showsBlocker(values: RemoteValues): Boolean = values.updateRequirement is UpdateRequirement.Required
