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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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

            val auth = social.auth
            LinkHooks.inviteCapture = inviteCapture(
                invites,
                awaitRestored = { auth.awaitRestored() },
                isSignedIn = { auth.isSignedIn },
                needsProfileSetup = { auth.needsProfileSetup },
            )
            collectPublished(social.scope, invites)
            return growth
        }

        /** iOS `auth.isSignedIn && !auth.needsProfileSetup`: an account that can use a code now. */
        internal fun signedInAndReady(isSignedIn: Boolean, needsProfileSetup: Boolean): Boolean =
            isSignedIn && !needsProfileSetup

        /**
         * What `LinkHooks.inviteCapture` runs. An invite link is captured before anything else
         * looks at the URL (iOS `openSocialLink`): redeemed at once for a set-up account, kept
         * for sign-up otherwise.
         *
         * Which of the two it is, is asked only after [awaitRestored]. A link that starts the
         * app arrives before the saved session is back, when an account that is signed in still
         * reads as signed out and would be told "Invite code … saved. Create an account …".
         * (iOS asks at once.)
         */
        internal fun inviteCapture(
            invites: InviteManager,
            awaitRestored: suspend () -> Unit,
            isSignedIn: () -> Boolean,
            needsProfileSetup: () -> Boolean,
        ): (String) -> Boolean = { url ->
            invites.capture(url) {
                awaitRestored()
                signedInAndReady(isSignedIn(), needsProfileSetup())
            }
        }

        /**
         * A confirmed post: count a reply (`reply_posted`, only when it was sent as one), and
         * look for the invite reward a first take earns (iOS `InviteManager.postPublished()`
         * after `DraftPostUpdate.posted`).
         */
        internal fun onPublished(event: PostEvents.Published, invites: InviteManager) {
            if (event.wasReply) Funnel.replyPosted()
            invites.postPublished()
        }

        /** Runs [onPublished] for every post published from now on, for as long as [scope] lives. */
        internal fun collectPublished(scope: CoroutineScope, invites: InviteManager): Job = scope.launch {
            PostEvents.published.collect { event -> onPublished(event, invites) }
        }
    }
}
