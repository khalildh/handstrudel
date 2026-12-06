package com.handstrudel.aisong

import android.content.Context
import com.handstrudel.BuildConfig
import com.handstrudel.app.AppServices
import com.handstrudel.app.LinkHooks
import com.handstrudel.app.SharedPrefsStore
import com.handstrudel.social.AuthManager
import com.handstrudel.social.SocialServices
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * The AI songs holder for the process (iOS `AISongCenter.shared`). Built by `AISongLaunch`
 * only when social is configured; [current] is null otherwise, and then every AI songs entry
 * point renders nothing and nothing is ever called (docs/ai-songs.md 2.2, last rule).
 */
class AISongServices private constructor(
    val social: SocialServices,
    val center: AISongCenter,
    val services: AppServices,
) {
    val auth: AuthManager get() = social.auth

    companion object {
        @Volatile private var instance: AISongServices? = null

        val current: AISongServices? get() = instance

        /** The device's two-letter region in upper case, or null (4.2 `p_region`). */
        fun region(): String? = Locale.getDefault().country.takeIf { it.length == 2 }?.uppercase(Locale.ROOT)

        /** Called once from `AISongLaunch.start`, on the main thread. Cheap: no network here. */
        fun start(app: Context, services: AppServices): AISongServices? {
            instance?.let { return it }
            val social = SocialServices.getOrNull(app) ?: return null
            val service = LiveAISongService(
                rest = social.rest,
                functions = { id -> social.auth.functionsFor(id) },
                transfer = OkHttpAISongTransfer(),
                build = BuildConfig.VERSION_CODE,
                region = ::region,
            )
            val center = AISongCenter(service, SharedPrefsStore(app), social.scope)
            val holder = AISongServices(social, center, services)
            instance = holder
            LinkHooks.aiSongs = { url ->
                if (AISongLink.isLink(url)) {
                    center.openFromLink()
                    true
                } else {
                    false
                }
            }
            // The account is known once the saved session is back (2.2 "after sign-in state is
            // known at launch"); every change after that resets and refreshes.
            social.scope.launch {
                social.auth.awaitRestored()
                social.auth.userId.collect { center.accountChanged(it) }
            }
            return holder
        }
    }
}
