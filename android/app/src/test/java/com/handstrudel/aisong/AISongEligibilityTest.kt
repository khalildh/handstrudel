package com.handstrudel.aisong

import com.handstrudel.capture.drafts.RecordingDraft
import com.handstrudel.capture.upload.UploadJson
import com.handstrudel.social.model.BackingCredit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** Which takes can be used (docs/ai-songs.md 2.4), and the draft field it reads. */
class AISongEligibilityTest {
    private val source = AISongSourceSpec(AISongFormat.WAV, "audio/wav", 6.0, 60.0, 12_582_912)
    private val ok = RecordingDraft(id = UUID.fromString("5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10"), createdAt = 1, mode = "free", includesMicrophone = false)

    private fun blocked(message: String) = AISongEligibility.Result.Blocked(message)

    @Test fun rowsInOrder() {
        // 1. No audio track wins over everything else.
        assertEquals(blocked(AISongText.NO_AUDIO), AISongEligibility.evaluate(ok.copy(includesMicrophone = null, mode = "learn"), false, 30.0, source))
        // 2. Recorded before the microphone was tracked.
        assertEquals(blocked(AISongText.UNKNOWN_MIC), AISongEligibility.evaluate(ok.copy(includesMicrophone = null, mode = "learn"), true, 30.0, source))
        // 3. Learn mode.
        assertEquals(blocked(AISongText.LEARN), AISongEligibility.evaluate(ok.copy(mode = "learn", includesMicrophone = true), true, 30.0, source))
        // 4. Play-along.
        val credit = BackingCredit(UUID.randomUUID(), "ana")
        assertEquals(blocked(AISongText.PLAY_ALONG), AISongEligibility.evaluate(ok.copy(backingCredit = credit, includesMicrophone = true), true, 30.0, source))
        // 5. Microphone on.
        assertEquals(blocked(AISongText.MICROPHONE), AISongEligibility.evaluate(ok.copy(includesMicrophone = true), true, 30.0, source))
        // 7. Too short.
        assertEquals(blocked(AISongText.tooShort(6.0)), AISongEligibility.evaluate(ok, true, 5.99, source))
        // 8. Too long, with one second of slack.
        assertEquals(blocked(AISongText.tooLong(60.0)), AISongEligibility.evaluate(ok, true, 61.01, source))
        assertEquals(AISongEligibility.Result.Allowed, AISongEligibility.evaluate(ok, true, 61.0, source))
        assertEquals(AISongEligibility.Result.Allowed, AISongEligibility.evaluate(ok, true, 6.0, source))
        // Without limits yet, the length is checked later.
        assertEquals(AISongEligibility.Result.Allowed, AISongEligibility.evaluate(ok, true, 1.0, null))
    }

    @Test fun messagesAreTheSpecCopy() {
        assertEquals("AI songs need at least 6 seconds of music. Record a longer take or widen the trim.", AISongText.tooShort(6.0))
        assertEquals("AI songs can use up to 60 seconds. Trim this take first.", AISongText.tooLong(60.0))
    }

    @Test fun outputSecondsFollowTheSpeed() {
        assertEquals(20.0, AISongEligibility.outputSeconds(2.0, 42.0, 0.5), 1e-9)
        assertEquals(40.0, AISongEligibility.outputSeconds(2.0, 42.0, 1.0), 1e-9)
        assertEquals(0.5, ok.copy(recordedAtHalfSpeed = true).outputScale, 0.0)
    }

    @Test fun draftJsonKeepsTheMicrophoneSetting() {
        val off = UploadJson.encodeToString(RecordingDraft.serializer(), ok)
        assertTrue(off, off.contains("\"includesMicrophone\":false"))
        assertEquals(false, UploadJson.decodeFromString(RecordingDraft.serializer(), off).includesMicrophone)

        val on = UploadJson.encodeToString(RecordingDraft.serializer(), ok.copy(includesMicrophone = true))
        assertEquals(true, UploadJson.decodeFromString(RecordingDraft.serializer(), on).includesMicrophone)

        val unknown = UploadJson.encodeToString(RecordingDraft.serializer(), ok.copy(includesMicrophone = null))
        assertFalse("omitted when null", unknown.contains("includesMicrophone"))
        assertNull(UploadJson.decodeFromString(RecordingDraft.serializer(), unknown).includesMicrophone)

        // A draft.json written before the field existed.
        val old = """{"id":"5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10","createdAt":1,"mode":"free"}"""
        assertNull(UploadJson.decodeFromString(RecordingDraft.serializer(), old).includesMicrophone)
    }
}
