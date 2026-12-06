package com.handstrudel.ui.slots

import androidx.compose.runtime.Composable

/**
 * The place in the app root where remote config's update gate appears (1.0.3 #114, seam G of
 * docs/android-1.0.3-parity.md 3.8). Owner: remote, which fills the body by delegating to its
 * own files in `ui/remote/`. The signature is frozen: the caller (`ui/HandStrudelApp.kt`) is
 * already in place and must not move.
 */
object RemoteSlots {
    /**
     * Last child of the root box, so it draws over everything: refreshes remote config on first
     * composition and on every return to the foreground, shows the "update recommended" banner
     * (only while [showsBanner], which is false during a session) and the "update required"
     * blocker. Renders nothing and starts nothing at the seams commit.
     */
    @Composable
    @Suppress("UNUSED_PARAMETER")
    fun UpdateGate(showsBanner: Boolean) {
    }
}
