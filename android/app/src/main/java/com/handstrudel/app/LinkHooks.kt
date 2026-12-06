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
    var inviteCapture: (url: String) -> Boolean
        get() = { url -> aiSongs(url) || invite(url) }
        set(value) { invite = value }

    @Volatile private var invite: (url: String) -> Boolean = { false }

    /**
     * 1.0.2 AI songs (docs/ai-songs.md 7.3): `AISongLaunch` installs it. Opens the AI songs
     * library for exactly `handstrudel://ai-songs` (the link of both AI song pushes) and returns
     * true; false for every other URL. Asked before [inviteCapture]'s own hook, through the same
     * call the navigator already makes, so the frozen navigator needs no change. Default: never
     * one of ours, so with the feature absent the link is ignored as before.
     */
    @Volatile var aiSongs: (url: String) -> Boolean = { false }
}
