package com.handstrudel.listen

import com.handstrudel.remote.RemoteValues
import com.handstrudel.social.listen.ListenGates
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gates behind every Listen hook in `ListenSlots` (iOS `ListenUITests.testListenHiddenByDefault`
 * and `testCreatorControlsWithoutListen`): with the defaults, none of `listen-open`,
 * `listen-options-item`, `profile-play-tracks`, `listen-settings-row` or `listen-post-item` shows,
 * and Listen cannot be opened.
 */
class ListenGatesTest {
    private fun hooks(values: RemoteValues, forced: Boolean = false) = mapOf(
        "entry points (listen-open, listen-options-item, profile-play-tracks, open)" to
            ListenGates.entryPoints(values, forced),
        "listen-settings-row" to ListenGates.settingsRow(values, signedIn = true, forced = forced),
        "listen-post-item" to ListenGates.postItem(values, isMine = true, forced = forced),
    )

    @Test
    fun everythingHiddenByDefault() {
        val defaults = RemoteValues()
        assertFalse(defaults.listenEnabled)
        assertFalse(defaults.listenCreatorControls)
        for ((hook, shown) in hooks(defaults)) assertFalse("$hook must be hidden while both switches are off", shown)
    }

    @Test
    fun creatorControlsWithoutListen() {
        val values = RemoteValues(listenCreatorControls = true)
        assertFalse("creator controls alone don't open Listen", ListenGates.entryPoints(values))
        assertTrue(ListenGates.settingsRow(values, signedIn = true))
        assertTrue(ListenGates.postItem(values, isMine = true))
    }

    @Test
    fun listenOnShowsEverything() {
        // RemoteConfigKeys resolves creator controls as `creator_controls || enabled`.
        val values = RemoteValues(listenEnabled = true, listenCreatorControls = true)
        for ((hook, shown) in hooks(values)) assertTrue("$hook shows with Listen on", shown)
    }

    @Test
    fun ownershipAndSignInStillApply() {
        val values = RemoteValues(listenEnabled = true, listenCreatorControls = true)
        assertFalse(ListenGates.settingsRow(values, signedIn = false))
        assertFalse(ListenGates.postItem(values, isMine = false))
    }

    @Test
    fun debugForceShowsEverything() {
        for ((hook, shown) in hooks(RemoteValues(), forced = true)) assertTrue("$hook shows when forced", shown)
    }
}
