package com.handstrudel.social.invite

import com.handstrudel.social.model.PerformanceLink
import com.handstrudel.social.video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** Ports of iOS `InviteRewardsTests` for `InviteCode`, plus the link forms of 1.0.2 #113. */
class InviteCodeTest {
    private val post = "0f8fad5b-d9cb-469f-a165-70867728950e"

    @Test fun normalizesCodesTheWayTheServerDoes() {
        assertEquals("ABCD2345", InviteCode.normalize("abcd-2345"))
        assertEquals("ABCD2345", InviteCode.normalize("  ABCD 2345\n"))
        assertNull("too short", InviteCode.normalize("ABCD234"))
        assertNull("too long", InviteCode.normalize("ABCD23450"))
        assertNull("1 is never in a code", InviteCode.normalize("ABCD1234"))
        assertNull("0 is never in a code", InviteCode.normalize("ABCD0234"))
        assertNull(InviteCode.normalize(null))
        assertNull(InviteCode.normalize(""))
        assertNull("non-ASCII letters are dropped, leaving too few", InviteCode.normalize("ÀBCD2345"))
        assertEquals("separators of any kind are stripped", "ABCD2345", InviteCode.normalize("ab.cd_23/45"))
    }

    @Test fun sanitizeTypingKeepsEightAsciiLettersOrDigits() {
        assertEquals("ABCD2345", InviteCode.sanitizeTyping("ab-cd 23456"))
        assertEquals("", InviteCode.sanitizeTyping(""))
        assertEquals("AB", InviteCode.sanitizeTyping("a b"))
        // Typing is looser than a finished code: 0 and 1 stay until the code is checked.
        assertEquals("AB01", InviteCode.sanitizeTyping("ab01"))
        assertNull(InviteCode.normalize(InviteCode.sanitizeTyping("abcd0123")))
        assertEquals("BCD", InviteCode.sanitizeTyping("ébcd"))
    }

    @Test fun parsesTheThreeLinkForms() {
        val invite = InviteCode.parse("https://handstrudel.com/invite?c=abcd2345")!!
        assertEquals("ABCD2345", invite.code)
        assertTrue(invite.isInviteOnly)
        assertEquals(invite, InviteCode.parse("https://handstrudel.com/invite/?c=ABCD2345"))

        val watch = InviteCode.parse("https://handstrudel.com/watch?v=$post&invite=ABCD2345")!!
        assertEquals("ABCD2345", watch.code)
        assertFalse("the post still opens", watch.isInviteOnly)
        assertEquals(
            PerformanceLink.Watch(UUID.fromString(post)),
            PerformanceLink.parse("https://handstrudel.com/watch?v=$post&invite=ABCD2345"),
        )

        val scheme = InviteCode.parse("handstrudel://invite/ABCD2345")!!
        assertEquals("ABCD2345", scheme.code)
        assertTrue(scheme.isInviteOnly)
        assertEquals("ABCD2345", InviteCode.parse("handstrudel://invite/abcd-2345")?.code)
    }

    @Test fun rejectsEverythingElse() {
        assertNull(InviteCode.parse("handstrudel://watch/ABCD2345"))
        assertNull("more than one path segment", InviteCode.parse("handstrudel://invite/ABCD2345/extra"))
        assertNull(InviteCode.parse("handstrudel://invite"))
        assertNull(InviteCode.parse("handstrudel://invite/"))
        assertNull("a plain watch link has no invite", InviteCode.parse("https://handstrudel.com/watch?v=$post"))
        assertNull(InviteCode.parse("https://evil.example/invite?c=ABCD2345"))
        assertNull(InviteCode.parse("http://handstrudel.com/invite?c=ABCD2345"))
        assertNull(InviteCode.parse("https://handstrudel.com/invite?c=nope"))
        assertNull(InviteCode.parse("https://handstrudel.com/invite"))
        assertNull(InviteCode.parse("https://handstrudel.com:8443/invite?c=ABCD2345"))
        assertNull(InviteCode.parse("https://user@handstrudel.com/invite?c=ABCD2345"))
        assertNull(InviteCode.parse("https://handstrudel.com/creator?u=maya&c=ABCD2345"))
        assertNull("the watch link reads `invite`, not `c`", InviteCode.parse("https://handstrudel.com/watch?v=$post&c=ABCD2345"))
        assertNull("the invite link reads `c`, not `invite`", InviteCode.parse("https://handstrudel.com/invite?invite=ABCD2345"))
        assertNull(InviteCode.parse("not a url"))
        assertNull(InviteCode.parse(""))
    }

    @Test fun inviteUrlsRoundTrip() {
        val url = InviteCode.url("ABCD2345")
        assertEquals("https://handstrudel.com/invite?c=ABCD2345", url)
        assertEquals("ABCD2345", InviteCode.parse(url)?.code)
    }

    @Test fun watchUrlCarriesTheCodeOnlyWhenThereIsOne() {
        val clip = video(id = UUID.fromString(post))
        assertEquals("https://handstrudel.com/watch?v=$post", InviteCode.watchUrl(clip, null))
        val shared = InviteCode.watchUrl(clip, "ABCD2345")
        assertEquals("https://handstrudel.com/watch?v=$post&invite=ABCD2345", shared)
        assertEquals(InviteCode.Parsed("ABCD2345", isInviteOnly = false), InviteCode.parse(shared))
        assertNotNull(PerformanceLink.parse(shared))
    }
}
