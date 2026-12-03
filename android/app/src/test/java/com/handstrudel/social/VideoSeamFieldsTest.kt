package com.handstrudel.social

import com.handstrudel.models.MusicKey
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.SoundSetup
import com.handstrudel.models.SoundSetupMode
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.model.LearnToPlayRequest
import com.handstrudel.social.model.ReplyTakeRequest
import com.handstrudel.social.model.ReplyTarget
import com.handstrudel.social.model.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * The 1.0.2 fields on [Video] and the two requests built from a post (seam S3; iOS
 * `Video.init(from:)`, `LearnToPlayRequest.init?(video:)`, `ReplyTakeRequest.init?(video:)`).
 * Owner: discovery.
 */
class VideoSeamFieldsTest {
    private val setup = SoundSetup(
        instrument = "grand_piano", waveform = "sawtooth", key = MusicKey.C, scale = ScaleSelection.PENTATONIC,
        progression = "free", mode = SoundSetupMode.SCALE_CHORD_MELODY, bpm = 120.0, useSoundFont = true,
        autoStrum = false, padVolume = 0.6, gridOctave = 3, gridRange = 2,
    )

    @Test fun olderRowsDecodeWithoutTheNewColumns() {
        val v = video()
        assertNull(v.hasNoteTrack)
        assertNull(v.noteTrackPresent)
        assertNull(v.replyToId)
        assertNull(v.replyToUsername)
        assertNull(v.replyCount)
        assertFalse(v.hasNotes)
    }

    @Test fun feedRowsCarryTheNotesFlagAndTheReplyColumns() {
        val parent = UUID.fromString("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b")
        val v = video(extra = ""","has_note_track":true,"reply_to_id":"$parent","reply_to_username":"maker","reply_count":3""")
        assertEquals(true, v.hasNoteTrack)
        assertTrue(v.hasNotes)
        assertEquals(parent, v.replyToId)
        assertEquals("maker", v.replyToUsername)
        assertEquals(3, v.replyCount)

        assertFalse(video(extra = ""","has_note_track":false""").hasNotes)
        val nulls = video(extra = ""","has_note_track":null,"reply_to_id":null,"reply_to_username":null,"reply_count":null""")
        assertNull(nulls.hasNoteTrack)
        assertNull(nulls.replyToId)
        assertFalse(nulls.hasNotes)
    }

    @Test fun rowsReadStraightFromVideosCarryTheTrackItself() {
        val withTrack = video(extra = ""","note_track":{"v":1,"notes":[{"t":0,"d":0.5,"m":60}]}""")
        assertEquals(true, withTrack.noteTrackPresent)
        assertTrue(withTrack.hasNotes)

        val withoutTrack = video(extra = ""","note_track":null""")
        assertEquals(false, withoutTrack.noteTrackPresent)
        assertFalse(withoutTrack.hasNotes)
    }

    @Test fun theFlagWinsOverTheTrackWhenARowHasBoth() {
        assertFalse(video(extra = ""","has_note_track":false,"note_track":{"v":1}""").hasNotes)
        assertTrue(video(extra = ""","has_note_track":true,"note_track":null""").hasNotes)
    }

    @Test fun notePresenceSurvivesAnEncodeDecodeRoundTrip() {
        val v = video(extra = ""","note_track":[1,2,3]""")
        val again = RestJson.decodeFromString(Video.serializer(), RestJson.encodeToString(Video.serializer(), v))
        assertTrue(again.hasNotes)
        assertEquals(v, again)
        val plain = video()
        assertEquals(plain, RestJson.decodeFromString(Video.serializer(), RestJson.encodeToString(Video.serializer(), plain)))
    }

    @Test fun learnToPlayNeedsNotesAndASound() {
        val post = video().copy(soundSetup = setup, hasNoteTrack = true, username = "maker")
        val request = LearnToPlayRequest.from(post)!!
        assertEquals(post.id, request.videoId)
        assertEquals(setup, request.setup)
        assertEquals("@maker's part", request.title)

        assertEquals("This performance", LearnToPlayRequest.from(post.copy(username = null))!!.title)
        assertNull(LearnToPlayRequest.from(post.copy(hasNoteTrack = false)))
        assertNull(LearnToPlayRequest.from(post.copy(hasNoteTrack = null)))
        assertNull(LearnToPlayRequest.from(post.copy(soundSetup = null)))
        assertNull(LearnToPlayRequest.from(post.copy(soundSetup = setup.copy(instrument = "no_such_instrument"))))
        // A `videos` row: no flag, but the track is there.
        assertEquals(post.id, LearnToPlayRequest.from(post.copy(hasNoteTrack = null, noteTrackPresent = true))?.videoId)
    }

    @Test fun replyWithATakeNeedsASoundAndAUsername() {
        val post = video().copy(soundSetup = setup, username = "maker")
        val request = ReplyTakeRequest.from(post)!!
        assertEquals(ReplyTarget(post.id, "maker"), request.target)
        assertEquals(setup, request.setup)

        assertNull(ReplyTakeRequest.from(post.copy(username = null)))
        assertNull(ReplyTakeRequest.from(post.copy(username = "")))
        assertNull(ReplyTakeRequest.from(post.copy(soundSetup = null)))
        assertNull(ReplyTakeRequest.from(post.copy(soundSetup = setup.copy(bpm = 5.0))))
    }
}
