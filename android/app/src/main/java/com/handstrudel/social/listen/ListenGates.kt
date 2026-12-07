package com.handstrudel.social.listen

import com.handstrudel.remote.RemoteValues

/**
 * The switches behind each Listen hook in `ui.slots.ListenSlots` (iOS `ListenHooks.shows…`),
 * kept free of Compose and Android so unit tests can check that everything stays hidden with
 * the defaults (docs/listen.md 3.6). [forced] is the debug-only `forceListen` preference.
 */
object ListenGates {
    /** `listen-open`, `listen-options-item`, `profile-play-tracks`, and opening Listen at all. */
    fun entryPoints(values: RemoteValues, forced: Boolean = false): Boolean = values.listenEnabled || forced

    /** The creator controls (`listen.creator_controls || listen.enabled`, resolved in RemoteConfigKeys). */
    fun creatorControls(values: RemoteValues, forced: Boolean = false): Boolean = values.listenCreatorControls || forced

    /** `listen-settings-row` in the account gear menu: signed in only on Android. */
    fun settingsRow(values: RemoteValues, signedIn: Boolean, forced: Boolean = false): Boolean =
        signedIn && creatorControls(values, forced)

    /** `listen-post-item` in the owner's post menu. */
    fun postItem(values: RemoteValues, isMine: Boolean, forced: Boolean = false): Boolean =
        isMine && creatorControls(values, forced)
}
