package com.handstrudel.social.invite

import com.handstrudel.social.data.RestJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

/** Every string of invites and the intro tracker (1.0.2 #113), ported from iOS `InviteRewards.swift`. */
class InviteTextTest {
    private fun summary(joined: Int, rewarded: Int = 0, limit: Int = 10): InviteSummary = RestJson.decodeFromString(
        """{"code":"ABCD2345","friends_joined":$joined,"friends_rewarded":$rewarded,"reward_limit":$limit,"extra":1}""",
    )

    private fun stats(intros: Int, milestone: Int? = null, badge: String? = null) = IntroStats(intros, milestone, badge)

    @Test fun summaryCountsFriends() {
        assertNull(summary(joined = 0).joinedText)
        assertEquals("1 friend joined", summary(joined = 1).joinedText)
        assertEquals("3 friends joined", summary(joined = 3).joinedText)
        assertFalse(summary(joined = 9, rewarded = 9).reachedLimit)
        assertTrue(summary(joined = 12, rewarded = 10).reachedLimit)
        assertTrue(summary(joined = 12, rewarded = 11).reachedLimit)
    }

    @Test fun shareTextAlwaysEndsWithTheLink() {
        val open = summary(joined = 0)
        assertEquals(
            "Play music with your hands on HandStrudel. Use my invite code ABCD2345 when you sign up and we both get a week of HandStrudel+. " +
                "https://handstrudel.com/invite?c=ABCD2345",
            open.shareText,
        )
        val capped = summary(joined = 12, rewarded = 10)
        assertEquals(
            "Play music with your hands on HandStrudel. Use my invite code ABCD2345 when you sign up to get a week of HandStrudel+. " +
                "https://handstrudel.com/invite?c=ABCD2345",
            capped.shareText,
        )
        for (text in listOf(open.shareText, capped.shareText)) {
            assertTrue(text.endsWith(" https://handstrudel.com/invite?c=ABCD2345"))
        }
        assertEquals("https://handstrudel.com/invite?c=ABCD2345", open.url)
    }

    @Test fun cardCopyChangesAtTheRewardLimit() {
        val open = summary(joined = 2, rewarded = 2)
        assertEquals("Invite friends: you both get a week of HandStrudel+", open.headline)
        assertEquals("Free when a new friend signs up with your link and posts their first take.", open.body)
        val capped = summary(joined = 12, rewarded = 10)
        assertEquals("Invite friends to HandStrudel", capped.headline)
        assertEquals(
            "You've earned the most invite rewards (10 weeks). New friends still get their own week and still count as your intros.",
            capped.body,
        )
        assertEquals("Your invite code, A B C D 2 3 4 5", open.spokenCode)
        assertEquals("Invite", InviteText.INVITE_BUTTON)
        assertEquals("Invite", InviteText.ALERT_TITLE)
    }

    @Test fun celebrationNamesTheFriend() {
        val id = UUID.randomUUID()
        assertEquals(
            "@maya posted their first take. You both get 7 days of HandStrudel+.",
            InviteCelebration(id, "inviter", "maya").message,
        )
        assertEquals(
            "Your friend posted their first take. You both get 7 days of HandStrudel+.",
            InviteCelebration(id, "inviter").message,
        )
        assertEquals(
            "Your first take is live. You and @sam each get 7 days of HandStrudel+.",
            InviteCelebration(id, "invitee", "sam").message,
        )
        assertEquals(
            "Your first take is live. You and the friend who invited you each get 7 days of HandStrudel+.",
            InviteCelebration(id, "invitee").message,
        )
        assertTrue(InviteCelebration(id, "inviter").isInviter)
        assertFalse(InviteCelebration(id, "invitee").isInviter)
        assertEquals("A week of HandStrudel+ is yours", InviteText.REWARD_TITLE)
        assertEquals("Start playing", InviteText.REWARD_DONE)
    }

    @Test fun celebrationDecodesAndFormatsTheExpiry() {
        val row: InviteCelebration = RestJson.decodeFromString(
            """{"id":"0f8fad5b-d9cb-469f-a165-70867728950e","role":"invitee","friend_username":"maya","expires_at":"2026-11-28T14:22:00+00:00"}""",
        )
        assertEquals("maya", row.friendUsername)
        assertEquals(
            "Free until Nov 28, 2026 at 2:22 PM. It won't renew, and there's nothing to cancel.".replace(' ', ' '),
            row.expiryText(ZoneOffset.UTC, Locale.US)?.replace(' ', ' '),
        )
        assertNull(InviteCelebration(UUID.randomUUID(), "inviter").expiryText(ZoneOffset.UTC, Locale.US))
        assertNull("an unreadable date shows no expiry line", InviteCelebration(UUID.randomUUID(), "inviter", null, "soon").expiryText())
    }

    @Test fun everyServerReasonHasAnActionableMessage() {
        assertEquals("We couldn't find that invite code or account. Check it and try again.", InviteRedeemOutcome.message("not_found"))
        assertEquals("That's your own invite code. Share it with a friend instead.", InviteRedeemOutcome.message("self_invite"))
        assertEquals("You've already used an invite code.", InviteRedeemOutcome.message("already_redeemed"))
        assertEquals("Invite codes need to be entered before your first post.", InviteRedeemOutcome.message("already_posted"))
        assertEquals("Couldn't check that invite code. Try again.", InviteRedeemOutcome.message(null))
        assertEquals("Couldn't check that invite code. Try again.", InviteRedeemOutcome.message("something_new"))
        for (reason in listOf("not_found", "self_invite", "already_redeemed", "already_posted")) {
            assertNotEquals(reason, InviteRedeemOutcome.message(null), InviteRedeemOutcome.message(reason))
        }
        assertEquals("Couldn't check that intro. Check your connection and try again.", InviteRedeemOutcome.REQUEST_FAILED)
    }

    @Test fun introTrackerText() {
        assertNull(stats(0).badgeText)
        assertNull("a badge needs an intro", stats(0, 1, "Spark").badgeText)
        assertNull("intros without a badge show no chip", stats(3).badgeText)
        assertEquals("Spark · 1 intro", stats(1, 1, "Spark").badgeText)
        assertEquals("Connector · 12 intros", stats(12, 10, "Connector").badgeText)
        assertEquals("You've introduced 1 person", stats(1, 1, "Spark").headline)
        assertEquals("You've introduced 7 people", stats(7, 5, "Bandleader").headline)
    }

    @Test fun nextMilestoneText() {
        assertEquals("1 more for the 1-intro badge", stats(0).nextMilestoneText)
        assertEquals("4 more for the 5-intro badge", stats(1, 1, "Spark").nextMilestoneText)
        assertEquals("1 more for the 5-intro badge", stats(4, 1, "Spark").nextMilestoneText)
        assertEquals("5 more for the 10-intro badge", stats(5, 5, "Bandleader").nextMilestoneText)
        assertEquals("3 more for the 10-intro badge", stats(7, 5, "Bandleader").nextMilestoneText)
        assertEquals("1 more for the 25-intro badge", stats(24, 10, "Connector").nextMilestoneText)
        assertNull("no badge past 25", stats(25, 25, "Headliner").nextMilestoneText)
        assertNull(stats(30, 25, "Headliner").nextMilestoneText)
    }

    @Test fun introStatsDecodeWithAndWithoutABadge() {
        val none: List<IntroStats> = RestJson.decodeFromString("""[{"intros":0,"milestone":null,"badge":null}]""")
        assertEquals(IntroStats(0), none.single())
        val some: List<IntroStats> = RestJson.decodeFromString("""[{"intros":12,"milestone":10,"badge":"Connector"}]""")
        assertEquals("Connector · 12 intros", some.single().badgeText)
    }

    @Test fun introPersonDecodesFromTheServer() {
        val person: IntroPerson = RestJson.decodeFromString(
            """
            {"user_id":"0f8fad5b-d9cb-469f-a165-70867728950e","username":"maya","display_name":null,
             "avatar_key":null,"joined_at":"2026-11-21T03:00:00Z","posted_first_take":true}
            """.trimIndent(),
        )
        assertEquals("maya", person.username)
        assertEquals("Posted their first take", person.status)
        assertEquals("@maya", person.handle)
        assertEquals("M", person.initial)

        val fresh = person.copy(username = null, postedFirstTake = false)
        assertEquals("Joined", fresh.status)
        assertEquals("New member", fresh.handle)
        assertEquals("?", fresh.initial)
    }

    @Test fun acceptedMessageStaysTruePastTheInvitersCap() {
        assertEquals(
            "You're in with @maya. Post your first take and you each get 7 days of HandStrudel+.",
            InviteText.acceptedMessage("maya", inviterRewarded = true),
        )
        assertEquals(
            "You're in. Post your first take and you each get 7 days of HandStrudel+.",
            InviteText.acceptedMessage(null, inviterRewarded = true),
        )
        val capped = InviteText.acceptedMessage("maya", inviterRewarded = false)
        assertEquals(
            "You're in with @maya. Post your first take to get 7 days of HandStrudel+. " +
                "Your friend has already earned the most invite rewards, but you still count as their intro.",
            capped,
        )
        assertFalse(capped.contains("you each"))
    }

    @Test fun noticesAndSignUpCopy() {
        assertEquals(
            "Invite code ABCD2345 saved. Create an account and post your first take: you and your friend each get 7 days of HandStrudel+.",
            InviteText.savedNotice("ABCD2345"),
        )
        assertEquals("Introduced by @maya", InviteText.introducedBy("maya"))
        assertEquals("Only you and @maya can see this.", InviteText.introducedByHint("maya"))
        assertEquals("Show all 12", InviteText.showAll(12))
        assertEquals("Only you can see who joined through you. Others see your intro count and badge.", InviteText.INTROS_FOOTNOTE)
        assertEquals("Did someone introduce you?", InviteText.ENTRY_TOGGLE)
        assertEquals("Who introduced you?", InviteText.ENTRY_HEADER)
        assertEquals(listOf("Invite code", "@username"), IntroducerMode.entries.map { it.title })
        assertEquals("Invite code", InviteText.CODE_PLACEHOLDER)
        assertEquals("Search @username", InviteText.SEARCH_PLACEHOLDER)
        assertEquals("Change", InviteText.CHANGE)
        assertEquals(
            "When you post your first take, you and your friend each get 7 days of HandStrudel+, free. Optional: leave it empty to skip.",
            InviteText.ENTRY_FOOTER,
        )
        assertEquals(" Clear it to continue without it.", InviteText.REJECTION_SUFFIX)
    }

    @Test fun theEntryStaysOpenWhileThereIsAnAnswer() {
        val picked = IntroducerCandidate(UUID.randomUUID(), "maya")
        assertFalse(IntroducerMode.isOpen(expanded = false, code = "", picked = null))
        assertTrue(IntroducerMode.isOpen(expanded = true, code = "", picked = null))
        assertTrue(IntroducerMode.isOpen(expanded = false, code = "AB", picked = null))
        assertTrue(IntroducerMode.isOpen(expanded = false, code = "", picked = picked))
    }

    @Test fun introducerSearchNeedsTwoUsableCharacters() {
        assertNull(InviteManager.introducerQuery(""))
        assertNull(InviteManager.introducerQuery("m"))
        assertNull("@ and spaces don't count", InviteManager.introducerQuery("@ m "))
        assertEquals("ma", InviteManager.introducerQuery("@Ma"))
        assertEquals("maya_b", InviteManager.introducerQuery(" Maya_B! "))
        assertNull("a wildcard can't be typed in", InviteManager.introducerQuery("%%_"))
    }
}
