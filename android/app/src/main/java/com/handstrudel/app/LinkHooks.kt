package com.handstrudel.app

/**
 * Hooks into link opening that live outside the navigator (1.0.2 seam S7). Owner: growth.
 * The navigator's `openLink` asks [inviteCapture] first, exactly like iOS `openSocialLink`
 * asks `InviteManager.capture` before it looks for a performance link.
 */
object LinkHooks {
    /**
     * Growth installs it from `GrowthLaunch.start`. Stores or redeems an invite code found in
     * [url] and returns true when the URL was an invite-only link (nothing else to open).
     * Default: not an invite link. Until growth installs it, `handstrudel://invite/<CODE>` and
     * `https://handstrudel.com/invite?c=<CODE>` open the app and do nothing else.
     */
    @Volatile var inviteCapture: (url: String) -> Boolean = { false }
}
