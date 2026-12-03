package com.handstrudel.social.replies

import com.handstrudel.app.DeepLinkRouter
import com.handstrudel.social.model.PerformanceLink
import com.handstrudel.models.MusicKey
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.SoundSetup
import com.handstrudel.models.SoundSetupMode
import com.handstrudel.social.fakeRest
import com.handstrudel.social.video
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.UUID

/**
 * Replies and challenges (1.0.2 #116; iOS `Social/TakeReplies.swift`): the challenge link and
 * its messages, the copy, and the replies query. Owner: growth. The request built from a post
 * (`ReplyTakeRequest.from`) is covered by `VideoSeamFieldsTest`, the link parsing by
 * `DeepLinkRouterTest`, the session by `ReplyFlowTest`, the upload fields by
 * `ReplyPostPlumbingTest`.
 */
class ReplyTakeTest {
    private val setup = SoundSetup(
        instrument = "grand_piano", waveform = "sawtooth", key = MusicKey.C, scale = ScaleSelection.PENTATONIC,
        progression = "free", mode = SoundSetupMode.SCALE_CHORD_MELODY, bpm = 120.0, useSoundFont = true,
        autoStrum = false, padVolume = 0.6, gridOctave = 3, gridRange = 2,
    )

    // ---- ChallengeLink ----

    @Test fun theChallengeLinkIsTheWatchLinkWithTheReplyMarker() {
        val id = UUID.fromString("AB12CD34-0000-4000-8000-00000000BEEF")
        // iOS: `v=<uuidString.lowercased()>` then `reply=1`, on `SocialConfig.watchURL`.
        assertEquals("https://handstrudel.com/watch?v=ab12cd34-0000-4000-8000-00000000beef&reply=1", ChallengeLink.url(id))
    }

    @Test fun theSharedLinkOpensAsAChallenge() {
        val id = UUID.randomUUID()
        assertEquals(PerformanceLink.Challenge(id), DeepLinkRouter.linkFromUrl(ChallengeLink.url(id)))
    }

    @Test fun theMessageNamesTheSoundWhenThePostSharesOne() {
        assertEquals(
            "I challenge you to answer this on Grand Piano with your own take on HandStrudel",
            ChallengeLink.message(video().copy(soundSetup = setup)),
        )
        // A synth take names its waveform, like the sound card does.
        val synth = setup.copy(useSoundFont = false)
        assertEquals(
            "I challenge you to answer this on ${synth.instrumentName} with your own take on HandStrudel",
            ChallengeLink.message(video().copy(soundSetup = synth)),
        )
    }

    @Test fun theMessageHasNoSoundWithoutOne() {
        val plain = "I challenge you to answer this with your own take on HandStrudel"
        assertEquals(plain, ChallengeLink.message(video()))
        // An instrument this build doesn't know has no name to show.
        assertEquals(plain, ChallengeLink.message(video().copy(soundSetup = setup.copy(instrument = "not_an_instrument"))))
        // Private drafts share the same sentence (iOS `RecordingDraftsView`).
        assertEquals(plain, ChallengeLink.DRAFT_MESSAGE)
    }

    @Test fun theShareTextIsTheMessageThenTheLink() {
        val id = UUID.fromString("00000000-0000-4000-8000-000000000001")
        assertEquals(
            "I challenge you to answer this with your own take on HandStrudel " +
                "https://handstrudel.com/watch?v=00000000-0000-4000-8000-000000000001&reply=1",
            ChallengeLink.shareText(ChallengeLink.DRAFT_MESSAGE, id),
        )
    }

    // ---- Copy ----

    @Test fun fixedCopyMatchesIos() {
        assertEquals("Reply with a take", ReplyText.REPLY_WITH_TAKE)
        assertEquals("Challenge a friend", ReplyText.CHALLENGE_FRIEND)
        assertEquals("Share video", ReplyText.SHARE_VIDEO)
        assertEquals("You've been challenged", ReplyText.CHALLENGED_TITLE)
        assertEquals(
            "This post doesn't share a playable sound, so it can't be answered with a take.",
            ReplyText.CHALLENGE_NO_SOUND,
        )
        assertEquals("Opens the post this take answers", ReplyText.REPLY_CREDIT_HINT)
        assertEquals("Opens this post with its replies", ReplyText.REPLY_COUNT_HINT)
        assertEquals("Opens this sound and posts your next take as a reply", ReplyText.REPLY_SOUND_HINT)
        assertEquals("Stop replying", ReplyText.STOP_REPLYING)
        assertEquals("The original performance is unavailable.", ReplyText.PARENT_UNAVAILABLE)
        assertEquals("Couldn't open the original performance.", ReplyText.PARENT_FAILED)
    }

    @Test fun creditToggleAndPillNameTheParentAuthor() {
        assertEquals("Reply to @maker", ReplyText.replyTo("maker"))
        assertEquals("Replying to @maker", ReplyText.replyingTo("maker"))
    }

    @Test fun theChallengeCardNamesTheCreator() {
        assertEquals("Play @maker's sound and post your take as a reply.", ReplyText.challengeBody("maker"))
        assertEquals("Play @this creator's sound and post your take as a reply.", ReplyText.challengeBody(null))
    }

    @Test fun takesInReplyIsSingularOnlyAtOne() {
        assertEquals("1 take in reply", ReplyText.takesInReply(1, Locale.US))
        assertEquals("0 takes in reply", ReplyText.takesInReply(0, Locale.US))
        assertEquals("2 takes in reply", ReplyText.takesInReply(2, Locale.US))
        // iOS `count.formatted()` groups digits.
        assertEquals("1,234 takes in reply", ReplyText.takesInReply(1234, Locale.US))
        assertEquals("1.234 takes in reply", ReplyText.takesInReply(1234, Locale.GERMANY))
    }

    @Test fun theStripCountsTheLargerOfTheCounterAndTheLoadedReplies() {
        // iOS: `max(video.replyCount ?? 0, replies.count)`.
        assertEquals("3 takes in reply", ReplyText.stripTitle(3, 0, Locale.US))
        assertEquals("3 takes in reply", ReplyText.stripTitle(3, 2, Locale.US))
        assertEquals("4 takes in reply", ReplyText.stripTitle(3, 4, Locale.US))
        assertEquals("1 take in reply", ReplyText.stripTitle(null, 1, Locale.US))
        assertEquals("1 take in reply", ReplyText.stripTitle(1, 1, Locale.US))
        assertEquals("0 takes in reply", ReplyText.stripTitle(null, 0, Locale.US))
    }

    @Test fun theFeedLineIsHiddenWithoutReplies() {
        assertNull(ReplyText.feedReplyCount(null, Locale.US))
        assertNull(ReplyText.feedReplyCount(0, Locale.US))
        assertNull(ReplyText.feedReplyCount(-1, Locale.US))
        assertEquals("1 take in reply", ReplyText.feedReplyCount(1, Locale.US))
        assertEquals("12 takes in reply", ReplyText.feedReplyCount(12, Locale.US))
    }

    @Test fun aReplyTileFallsBackToCreator() {
        assertEquals("@maker", ReplyText.tileCaption("maker"))
        assertEquals("@creator", ReplyText.tileCaption(null))
        assertEquals("Take by @maker", ReplyText.tileLabel("maker"))
        assertEquals("Take by @creator", ReplyText.tileLabel(null))
    }

    // ---- ReplyService ----

    @Test fun repliesAreReadFromTheFeedViewNewestFirst() = runTest {
        val parent = UUID.fromString("00000000-0000-4000-8000-0000000000AA")
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val (rest, seen) = fakeRest {
            200 to """[
                {"id":"$first","user_id":"00000000-0000-0000-0000-00000000000a","video_key":"a.mp4","thumb_key":"a.jpg","caption":"One",
                 "like_count":0,"created_at":"2026-11-14T05:00:00Z","username":"maker","reply_to_id":"$parent","reply_to_username":"host"},
                {"id":"$second","user_id":"00000000-0000-0000-0000-00000000000b","video_key":"b.mp4","thumb_key":"b.jpg","caption":"Two",
                 "like_count":0,"created_at":"2026-11-13T05:00:00Z","reply_to_id":"$parent"}
            ]"""
        }
        val replies = ReplyService(rest).replies(parent)

        assertEquals(listOf(first, second), replies.map { it.id })
        assertEquals("maker", replies[0].username)
        assertEquals(parent, replies[0].replyToId)
        assertEquals("host", replies[0].replyToUsername)

        val request = seen.single()
        assertEquals("GET", request.method)
        assertEquals("/feed_videos", request.path)
        assertEquals("*", request.query("select"))
        assertEquals("eq.00000000-0000-4000-8000-0000000000aa", request.query("reply_to_id"))
        assertEquals("created_at.desc.nullslast,id.desc.nullslast", request.query("order"))
        assertEquals("30", request.query("limit"))
        assertEquals(30, ReplyService.LIMIT)
    }

    @Test fun aPostWithoutRepliesLoadsAnEmptyList() = runTest {
        val (rest, seen) = fakeRest { 200 to "[]" }
        assertTrue(ReplyService(rest).replies(UUID.randomUUID(), limit = 5).isEmpty())
        assertEquals("5", seen.single().query("limit"))
    }
}
