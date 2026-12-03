package com.handstrudel.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * FCM entry point (1.0.2 #111). Owner: platform. Stub from the seams commit so the manifest
 * entry resolves: platform implements [onNewToken] (register again when signed in) and
 * [onMessageReceived] (build the notification from the data payload), see
 * docs/android-1.0.2-parity.md 2.5.
 *
 * Without Firebase values no token is ever requested, so FCM never starts this service.
 */
class HandStrudelMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) = Unit

    override fun onMessageReceived(message: RemoteMessage) = Unit
}
