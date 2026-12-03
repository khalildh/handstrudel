package com.handstrudel.push

import java.util.UUID

/**
 * Push registration seam (1.0.2 seam S6, iOS `PushManager` in `Social/PushNotifications.swift`).
 * Owner: platform. Everyone else only calls [Push.registrar] at the fixed call sites listed in
 * docs/android-1.0.2-parity.md 3.2 S6 (auth session changes, sign-out, a follow, a submitted post).
 *
 * Every member has a no-op default, so a build without Firebase values (the default) does
 * nothing: no token, no permission prompt, no network.
 */
interface PushRegistrar {
    /** The signed-in account changed (null = signed out). Called on every session change. */
    fun accountChanged(userId: UUID?) = Unit

    /** Called at the start of sign-out, while the session is still valid: remove this device's token. */
    suspend fun signingOut() = Unit

    /** A moment worth asking for notifications: the first submitted post, or a follow. */
    fun askAfterMilestone() = Unit

    object None : PushRegistrar
}

/** Platform installs the real registrar at launch, only when Firebase is configured. */
object Push {
    @Volatile var registrar: PushRegistrar = PushRegistrar.None

    /**
     * Intent extra on a notification tap: the push `kind` (`remix`, `like`, …). Platform's
     * notification intent sets it; `PlatformLaunch.onIntent` reads it for `notification_opened`.
     */
    const val EXTRA_KIND = "handstrudel.push.kind"
}
