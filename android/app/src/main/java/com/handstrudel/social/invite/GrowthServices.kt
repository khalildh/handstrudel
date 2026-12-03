package com.handstrudel.social.invite

import android.content.Context
import com.handstrudel.app.AppServices
import com.handstrudel.app.Funnel
import com.handstrudel.app.LinkHooks
import com.handstrudel.app.SharedPrefsStore
import com.handstrudel.capture.PostEvents
import com.handstrudel.social.SocialServices
import com.handstrudel.social.moderation.ModerationAccess
import com.handstrudel.social.moderation.ModerationService
import com.handstrudel.social.replies.ReplyService
import kotlinx.coroutines.launch

/**
 * Growth's process-wide holder for 1.0.2 (#113 invites, #116 replies, #119 moderation; iOS
 * `InviteManager.shared`, `ModerationAccess.shared` and the static services). Owner: growth.
 * `AppServices` and `SocialServices` get no new fields, so growth keeps its own objects here
 * and its slots and screens read [current].
 *
 * Null when social is not configured (blank Supabase key): every growth entry point then
 * shows nothing, like the rest of the social UI.
 */
class GrowthServices private constructor(val social: SocialServices, val invites: InviteManager) {
    val replies = ReplyService(social.rest)
    val moderation = ModerationService(social.rest)
    val moderationAccess = ModerationAccess(check = { moderation.isModerator() })

    companion object {
        @Volatile private var instance: GrowthServices? = null

        val current: GrowthServices? get() = instance

        /**
         * Called once from `GrowthLaunch.start`, on the main thread, at the end of
         * `AppServices.create`. Cheap: no network, and the only disk read is the pending
         * invite code from the app's preferences file, which `AppServices` has already loaded.
         */
        fun start(app: Context, services: AppServices): GrowthServices? {
            instance?.let { return it }
            val social = SocialServices.getOrNull(app) ?: return null
            val invites = InviteManager(
                rest = social.rest,
                prefs = SharedPrefsStore(app),
                scope = social.scope,
                refreshStore = { services.store.refresh() },
            )
            val growth = GrowthServices(social, invites)
            instance = growth

            // An invite link is captured before anything else looks at the URL (iOS
            // `openSocialLink`): redeemed at once for a set-up account, kept for sign-up otherwise.
            LinkHooks.inviteCapture = { url ->
                invites.capture(url, signedInAndReady = social.auth.isSignedIn && !social.auth.needsProfileSetup)
            }

            // A confirmed post: count a reply, and look for the invite reward a first take earns.
            social.scope.launch {
                PostEvents.published.collect { event ->
                    if (event.wasReply) Funnel.replyPosted()
                    invites.postPublished()
                }
            }
            return growth
        }
    }
}
