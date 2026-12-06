package com.handstrudel.app

import com.handstrudel.aisong.AISongLink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The composed link hook (docs/ai-songs.md 2.3, 11.3 item 8): the navigator asks
 * `LinkHooks.inviteCapture`, whose getter tries the AI songs hook first and then growth's invite
 * hook; assigning it replaces only the invite hook.
 */
class LinkHooksTest {
    @After fun restore() {
        // Both defaults are "not ours". The getter composes, so restore through the setters.
        LinkHooks.aiSongs = { false }
        LinkHooks.inviteCapture = { false }
    }

    @Test fun theDefaultsCaptureNothing() {
        assertFalse(LinkHooks.inviteCapture(AISongLink.URL))
        assertFalse(LinkHooks.inviteCapture("https://handstrudel.com/invite?c=ABCD2345"))
        assertFalse(LinkHooks.aiSongs(AISongLink.URL))
    }

    @Test fun growthsAssignmentStillCapturesInviteLinks() {
        val seen = mutableListOf<String>()
        LinkHooks.inviteCapture = { url -> seen += url; url.contains("/invite") }
        assertTrue(LinkHooks.inviteCapture("https://handstrudel.com/invite?c=ABCD2345"))
        assertFalse(LinkHooks.inviteCapture("https://handstrudel.com/watch?v=1&invite=ABCD2345"))
        assertEquals(2, seen.size)
    }

    @Test fun theAISongsLinkIsTakenBeforeTheInviteHookAndOnlyThatLink() {
        var opened = 0
        val invites = mutableListOf<String>()
        LinkHooks.inviteCapture = { url -> invites += url; url.contains("/invite") }
        LinkHooks.aiSongs = AISongLink.hook { opened++ }

        assertTrue(LinkHooks.inviteCapture("handstrudel://ai-songs"))
        assertEquals(1, opened)
        assertTrue("the invite hook is not asked for our link", invites.isEmpty())

        // Near misses fall through to the invite hook and open nothing.
        val nearMisses = listOf(
            "handstrudel://ai-songs/", "handstrudel://ai-songs?x=1", "HANDSTRUDEL://AI-SONGS",
            "handstrudel://ai-song", "https://handstrudel.com/ai-songs", " handstrudel://ai-songs",
        )
        for (url in nearMisses) assertFalse(url, LinkHooks.inviteCapture(url))
        assertEquals(1, opened)
        assertEquals(nearMisses, invites)

        // Growth (re)installing its hook later keeps the AI songs hook in front.
        LinkHooks.inviteCapture = { true }
        assertTrue(LinkHooks.inviteCapture("handstrudel://ai-songs"))
        assertEquals(2, opened)
        assertTrue(LinkHooks.inviteCapture("https://handstrudel.com/invite?c=ABCD2345"))
        assertEquals(2, opened)
    }

    @Test fun withTheFeatureAbsentTheLinkIsIgnored() {
        LinkHooks.inviteCapture = { url -> url.contains("/invite") }
        assertFalse(LinkHooks.inviteCapture(AISongLink.URL))
    }
}
