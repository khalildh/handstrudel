package com.handstrudel.models

import com.handstrudel.capture.upload.UploadJson
import com.handstrudel.social.data.RestJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The note track that travels with a post (iOS 1.0.2 #104, `NoteTrackTests`): limits, posted timing, wire shape. */
class NoteTrackTest {
    private fun note(t: Double, d: Double, m: Int, c: Boolean? = null) = NoteTrack.Note(t, d, m, c)

    // ---- Validity: the same limits the server checks (`_shared/note-track.ts`) ----

    @Test fun validityLimits() {
        assertTrue(NoteTrack(listOf(note(0.0, 1.0, 60))).isValid)
        assertFalse(NoteTrack(emptyList()).isValid)
        assertTrue(NoteTrack(List(600) { note(it * 0.05, 0.05, 60) }).isValid)
        assertFalse(NoteTrack(List(601) { note(it * 0.05, 0.05, 60) }).isValid)
        // Only version 1.
        assertFalse(NoteTrack(2, listOf(note(0.0, 1.0, 60))).isValid)
        assertFalse(NoteTrack(0, listOf(note(0.0, 1.0, 60))).isValid)
        // Start: finite, 0…60.
        assertTrue(NoteTrack(listOf(note(60.0, 1.0, 60))).isValid)
        assertFalse(NoteTrack(listOf(note(60.001, 1.0, 60))).isValid)
        assertFalse(NoteTrack(listOf(note(-0.001, 1.0, 60))).isValid)
        assertFalse(NoteTrack(listOf(note(Double.NaN, 1.0, 60))).isValid)
        assertFalse(NoteTrack(listOf(note(Double.POSITIVE_INFINITY, 1.0, 60))).isValid)
        // Duration: finite, above 0, at most 60.
        assertFalse(NoteTrack(listOf(note(0.0, 0.0, 60))).isValid)
        assertFalse(NoteTrack(listOf(note(0.0, -1.0, 60))).isValid)
        assertTrue(NoteTrack(listOf(note(0.0, 60.0, 60))).isValid)
        assertFalse(NoteTrack(listOf(note(0.0, 60.001, 60))).isValid)
        assertFalse(NoteTrack(listOf(note(0.0, Double.NaN, 60))).isValid)
        // MIDI pitch 0…127.
        assertTrue(NoteTrack(listOf(note(0.0, 1.0, 0), note(0.0, 1.0, 127))).isValid)
        assertFalse(NoteTrack(listOf(note(0.0, 1.0, 128))).isValid)
        assertFalse(NoteTrack(listOf(note(0.0, 1.0, -1))).isValid)
        // One bad note spoils the track.
        assertFalse(NoteTrack(listOf(note(0.0, 1.0, 60), note(1.0, 0.0, 62))).isValid)
    }

    @Test fun constantsMatchIos() {
        assertEquals(1, NoteTrack.CURRENT_VERSION)
        assertEquals(600, NoteTrack.MAX_NOTES)
        assertEquals(1, NoteTrack(listOf(note(0.0, 1.0, 60))).v)
        assertTrue(note(0.0, 1.0, 60, true).isChordTone)
        assertFalse(note(0.0, 1.0, 60, false).isChordTone)
        assertFalse(note(0.0, 1.0, 60).isChordTone)
    }

    // ---- Posted timing ----

    @Test fun postedTrackFollowsTrimAndHalfSpeed() {
        val captured = listOf(
            note(0.2, 0.5, 60), // ends before the trim: dropped
            note(0.8, 0.6, 62), // starts before the trim: clipped to it
            note(2.0, 1.0, 64),
            note(3.5, 1.0, 65), // runs past the trim end: clipped
            note(5.0, 1.0, 67), // after the trim: dropped
        )
        val track = NoteTrack.posted(captured, trimStart = 1.0, trimEnd = 4.0, outputScale = 0.5)!!
        assertEquals(listOf(note(0.0, 0.2, 62), note(0.5, 0.5, 64), note(1.25, 0.25, 65)), track.notes)
        assertTrue(track.isValid)
        assertNull(NoteTrack.posted(captured, trimStart = 6.0, trimEnd = 7.0, outputScale = 1.0))
        assertNull(NoteTrack.posted(emptyList(), null, null, 1.0))
    }

    @Test fun postedWithoutATrimKeepsEverythingFromZero() {
        val captured = listOf(note(1.5, 0.25, 64, true), note(0.0, 1.0, 60))
        val track = NoteTrack.posted(captured, null, null, 1.0)!!
        // Sorted by start; the chord flag travels.
        assertEquals(listOf(note(0.0, 1.0, 60), note(1.5, 0.25, 64, true)), track.notes)
        // A negative trim start counts as 0.
        assertEquals(track, NoteTrack.posted(captured, -3.0, null, 1.0))
    }

    @Test fun postedRoundsToMillisecondsAndKeepsAMinimumDuration() {
        val track = NoteTrack.posted(listOf(note(0.12345, 0.33333, 60), note(1.0006, 0.001, 62)), null, null, 1.0)!!
        assertEquals(listOf(note(0.123, 0.333, 60), note(1.001, 0.01, 62)), track.notes)
        // Halves round away from zero, like Swift's `rounded()`.
        assertEquals(0.002, NoteTrack.posted(listOf(note(0.0015, 1.0, 60)), null, null, 1.0)!!.notes[0].t, 0.0)
        // A note clipped to a sliver by the trim still lasts 10 ms.
        val sliver = NoteTrack.posted(listOf(note(0.0, 1.001, 60)), trimStart = 1.0, trimEnd = 2.0, outputScale = 1.0)!!
        assertEquals(listOf(note(0.0, 0.01, 60)), sliver.notes)
    }

    @Test fun postedOrdersByStartThenPitch() {
        val track = NoteTrack.posted(
            listOf(note(1.0, 0.5, 67), note(0.0, 0.5, 64), note(1.0, 0.5, 60), note(0.0, 0.5, 62)), null, null, 1.0,
        )!!
        assertEquals(listOf(62, 64, 60, 67), track.notes.map { it.m })
    }

    @Test fun postedRefusesBadScaleTrimOrNotes() {
        val captured = listOf(note(0.0, 1.0, 60))
        assertNull(NoteTrack.posted(captured, null, null, 0.0))
        assertNull(NoteTrack.posted(captured, null, null, -1.0))
        assertNull(NoteTrack.posted(captured, null, null, Double.NaN))
        assertNull(NoteTrack.posted(captured, null, null, Double.POSITIVE_INFINITY))
        assertNull(NoteTrack.posted(captured, 2.0, 2.0, 1.0)) // empty trim
        assertNull(NoteTrack.posted(captured, 3.0, 2.0, 1.0))
        assertNull(NoteTrack.posted(captured, null, Double.NaN, 1.0))
        // Notes with a bad time are dropped; a bad pitch makes the whole track invalid.
        assertNull(NoteTrack.posted(listOf(note(Double.NaN, 1.0, 60)), null, null, 1.0))
        assertNull(NoteTrack.posted(listOf(note(0.0, 1.0, 200)), null, null, 1.0))
        // A take longer than the 60 s the server accepts has no track.
        assertNull(NoteTrack.posted(listOf(note(61.0, 1.0, 60)), null, null, 1.0))
        assertNotNull(NoteTrack.posted(listOf(note(61.0, 1.0, 60)), null, null, 0.5))
    }

    @Test fun postedTrackIsCappedAndRoundTripsCompactly() {
        val many = List(700) { note(it * 0.05, 0.05, 60) }
        val track = NoteTrack.posted(many, null, null, 1.0)!!
        assertEquals(NoteTrack.MAX_NOTES, track.notes.size)
        // The cap keeps the earliest notes.
        assertEquals(0.0, track.notes.first().t, 0.0)
        assertEquals(29.95, track.notes.last().t, 1e-9)
        val json = UploadJson.encodeToString(NoteTrack.serializer(), track)
        assertTrue("Must fit the database's size check.", json.toByteArray().size < 32_768)
        assertEquals(track, UploadJson.decodeFromString(NoteTrack.serializer(), json))
    }

    // ---- Wire shape (shared with iOS and `_shared/note-track.ts`) ----

    @Test fun jsonMatchesTheIosShape() {
        val track = NoteTrack(listOf(note(1.0, 0.5, 60), note(1.25, 2.0, 48, true)))
        // Whole doubles print without a fraction, melody notes leave the chord flag out.
        val expected = """{"v":1,"notes":[{"t":1,"d":0.5,"m":60},{"t":1.25,"d":2,"m":48,"c":true}]}"""
        assertEquals(expected, UploadJson.encodeToString(NoteTrack.serializer(), track))
        assertEquals(expected, RestJson.encodeToString(NoteTrack.serializer(), track))
        // Also with a Json that would drop defaults: `v` is always written.
        assertEquals(expected, Json { explicitNulls = false }.encodeToString(NoteTrack.serializer(), track))
        val obj = UploadJson.parseToJsonElement(expected).jsonObject
        assertEquals(setOf("v", "notes"), obj.keys)
        assertEquals(setOf("t", "d", "m"), obj["notes"]!!.jsonArray[0].jsonObject.keys)
        assertEquals(setOf("t", "d", "m", "c"), obj["notes"]!!.jsonArray[1].jsonObject.keys)
    }

    @Test fun decodesWhatIosAndTheServerSend() {
        // As Swift's JSONEncoder writes it (key order is not fixed), with a future key.
        val ios = """{"notes":[{"m":60,"d":0.5,"t":0},{"c":true,"m":48,"d":2,"t":0.25,"x":1}],"v":1,"later":true}"""
        val track = RestJson.decodeFromString(NoteTrack.serializer(), ios)
        assertEquals(NoteTrack(listOf(note(0.0, 0.5, 60), note(0.25, 2.0, 48, true))), track)
        assertTrue(track.isValid)
        // An explicit false flag is kept as sent and still is a melody note.
        val flagged = RestJson.decodeFromString(NoteTrack.serializer(), """{"v":1,"notes":[{"t":0,"d":1,"m":60,"c":false}]}""")
        assertFalse(flagged.notes[0].isChordTone)
        assertTrue(flagged.isValid)
        // A newer version decodes but is not valid, so it is treated as "no notes".
        assertFalse(RestJson.decodeFromString(NoteTrack.serializer(), """{"v":2,"notes":[{"t":0,"d":1,"m":60}]}""").isValid)
    }

    @Test fun aPayloadWithoutItsVersionOrNotesDoesNotDecode() {
        for (bad in listOf("""{"notes":[{"t":0,"d":1,"m":60}]}""", """{"v":1}""", """{"v":1,"notes":[{"t":0,"d":1}]}""", "[]")) {
            try {
                RestJson.decodeFromString(NoteTrack.serializer(), bad)
                fail("decoded $bad")
            } catch (_: Exception) {
            }
        }
    }

    // ---- Lanes ----

    @Test fun laneFoldsOutOfRangePitchesToTheNearestScaleNote() {
        val lanes = listOf(60, 62, 64, 65, 67, 69, 71)
        assertEquals(2, NoteTrack.lane(64, lanes))
        assertEquals("Ties go to the lower lane.", 1, NoteTrack.lane(63, lanes))
        assertEquals(2, NoteTrack.lane(40, lanes))
        assertEquals("C7 folds to C5, nearest the top lane.", 6, NoteTrack.lane(96, lanes))
        assertEquals(0, NoteTrack.lane(60, emptyList()))
    }
}
