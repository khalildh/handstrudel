package com.handstrudel.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * FCM entry point (1.0.2 #111). Owner: platform. The manifest names this class.
 *
 * `send-push` sends data-only messages, so this is called for every push, whether the app is
 * open, in the background or not running, and the notification is always built here (iOS shows
 * banner, list and sound in the foreground too).
 *
 * Without Firebase values no token is ever requested, so FCM never starts this service.
 */
class HandStrudelMessagingService : FirebaseMessagingService() {
    /**
     * FCM replaced this device's token: register the new one when signed in. When FCM starts the
     * process just for this, the app's services do not exist yet and nothing is lost: the next
     * launch registers the current token anyway.
     */
    override fun onNewToken(token: String) {
        PlatformServices.current?.push?.tokenRefreshed(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val content = PushNotificationContent.from(message.data) ?: return
        PushNotifications.show(this, content, message.messageId)
    }
}
