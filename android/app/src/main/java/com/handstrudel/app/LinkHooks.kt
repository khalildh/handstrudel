package com.handstrudel.app

/**
 * Hooks into link opening that live outside the navigator (1.0.2 seam S7; 1.0.3 seam F).
 * The navigator's `openLink` asks [instrumentFile], then [inviteCapture] (whose getter tries the
 * AI songs hook, [aiSongs], before growth's invite hook), then looks for a performance link: the
 * order of iOS `openSocialLink` (instrument file, `handstrudel://ai-songs`, invites, posts).
 * Each hook has one owner; the file is frozen.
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

    /**
     * 1.0.3 (#121). Owner: sharing, which installs it from `SharingLaunch.start`. Returns true
     * when [url] is an instrument file opened from another app (a `content://` or `file://`
     * URI of a `.handstrudel-instrument` file) and was handled: imported into My instruments,
     * or refused with a message. Default: not an instrument file.
     */
    @Volatile var instrumentFile: (url: String) -> Boolean = { false }
}
