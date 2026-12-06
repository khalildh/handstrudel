package com.handstrudel.app

/**
 * Hooks into link opening that live outside the navigator (1.0.2 seam S7; 1.0.3 seam F).
 * The navigator's `openLink` asks [instrumentFile], then [inviteCapture], then looks for a
 * performance link: the order of iOS `openSocialLink`. Each hook has one owner; the file is frozen.
 */
object LinkHooks {
    /**
     * Growth installs it from `GrowthLaunch.start`. Stores or redeems an invite code found in
     * [url] and returns true when the URL was an invite-only link (nothing else to open).
     * Default: not an invite link. Until growth installs it, `handstrudel://invite/<CODE>` and
     * `https://handstrudel.com/invite?c=<CODE>` open the app and do nothing else.
     */
    @Volatile var inviteCapture: (url: String) -> Boolean = { false }

    /**
     * 1.0.3 (#121). Owner: sharing, which installs it from `SharingLaunch.start`. Returns true
     * when [url] is an instrument file opened from another app (a `content://` or `file://`
     * URI of a `.handstrudel-instrument` file) and was handled: imported into My instruments,
     * or refused with a message. Default: not an instrument file.
     */
    @Volatile var instrumentFile: (url: String) -> Boolean = { false }
}
